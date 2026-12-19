package zelisline.ub.sales.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.data.domain.Pageable;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.finance.BusinessTimeZones;
import zelisline.ub.finance.ExpenseCategoryCodes;
import zelisline.ub.finance.application.ExpenseService;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.api.dto.ApproveDrawoutRequest;
import zelisline.ub.sales.api.dto.CreateDrawoutRequest;
import zelisline.ub.sales.api.dto.DrawoutResponse;
import zelisline.ub.sales.api.dto.RecurringDrawoutItemResponse;
import zelisline.ub.sales.api.dto.RejectDrawoutRequest;
import zelisline.ub.sales.api.dto.VoidDrawoutRequest;
import zelisline.ub.sales.domain.CashDrawout;
import zelisline.ub.sales.domain.RecurringDrawoutItem;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.domain.ShiftAuditLog;
import zelisline.ub.sales.domain.ShiftExpense;
import zelisline.ub.sales.repository.CashDrawoutRepository;
import zelisline.ub.sales.repository.RecurringDrawoutItemRepository;
import zelisline.ub.sales.repository.ShiftAuditLogRepository;
import zelisline.ub.sales.repository.ShiftExpenseRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.application.FeatureFlagService;

@Service
@RequiredArgsConstructor
public class DrawoutService {

    private static final BigDecimal DEFAULT_TIER_1_MAX = new BigDecimal("500.00");
    private static final BigDecimal DEFAULT_TIER_2_MAX = new BigDecimal("2000.00");
    private static final BigDecimal DEFAULT_TIER_3_MAX = new BigDecimal("10000.00");
    private static final int PENDING_EXPIRY_MINUTES = 30;
    private static final String CASHIER_ROLE = "cashier";
    private static final String BUTCHER_CASHIER_ROLE = "butcher_cashier";

    /**
     * Drawout categories that are real operating spend and post to the finance
     * ledger at approval. SUPPLIER_PAYMENT is deliberately excluded — it settles
     * stock or a supplier bill, not OpEx — and OTHER needs a human look.
     */
    private static final Set<String> OPERATING_DRAWOUT_CATEGORIES = Set.of(
            SalesConstants.DRAWOUT_CATEGORY_PETTY_CASH,
            SalesConstants.DRAWOUT_CATEGORY_CASUAL_LABOUR,
            SalesConstants.DRAWOUT_CATEGORY_RECURRING);

    private final CashDrawoutRepository cashDrawoutRepository;
    private final RecurringDrawoutItemRepository recurringDrawoutItemRepository;
    private final ShiftRepository shiftRepository;
    private final ShiftExpenseRepository shiftExpenseRepository;
    private final ShiftAuditLogRepository shiftAuditLogRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final FeatureFlagService featureFlagService;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;
    private final CashDrawerLedgerService cashDrawerLedgerService;
    private final DrawoutApprovalNotifier drawoutApprovalNotifier;
    private final DrawoutApprovalToken drawoutApprovalToken;
    private final zelisline.ub.tenancy.repository.BusinessRepository businessRepository;
    private final ExpenseService expenseService;

    // ========================================================================
    // INITIATE DRAWOUT
    // ========================================================================

    @Transactional
    public DrawoutResponse initiateDrawout(String businessId, String shiftId, CreateDrawoutRequest request, String userId) {
        Shift shift = shiftRepository.findByIdAndBusinessId(shiftId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));

        assertCashierMayInitiateDrawout(businessId, userId);
        TillShiftGuard.assertNotTillsShift(shift);

        if (!SalesConstants.SHIFT_STATUS_OPEN.equals(shift.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Drawouts can only be created on an open shift");
        }

        // Validate category
        if (!isValidCategory(request.category())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid drawout category: " + request.category());
        }

        // Validate recurring item if category is RECURRING
        if (SalesConstants.DRAWOUT_CATEGORY_RECURRING.equals(request.category())) {
            if (request.recurringItemId() == null || request.recurringItemId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "recurringItemId is required when category is RECURRING");
            }
            RecurringDrawoutItem recurringItem = recurringDrawoutItemRepository
                    .findByIdAndBusinessId(request.recurringItemId(), businessId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recurring item not found"));
            if (!recurringItem.isActive()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recurring item is not active");
            }
            // Check max per shift
            if (recurringItem.getMaxPerShift() != null) {
                long count = cashDrawoutRepository.countByShiftIdAndRecurringItemIdAndStatus(
                        shiftId, recurringItem.getId(), SalesConstants.DRAWOUT_STATUS_APPROVED);
                if (count >= recurringItem.getMaxPerShift()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Maximum uses per shift reached for this recurring item");
                }
            }
        }

        // Determine approval tier
        int tier = determineApprovalTier(request.amount(), request.category(), request.recurringItemId());

        // Create drawout
        CashDrawout drawout = new CashDrawout();
        drawout.setBusinessId(businessId);
        drawout.setShiftId(shiftId);
        drawout.setCategory(request.category());
        drawout.setRecurringItemId(request.recurringItemId());
        drawout.setAmount(request.amount().setScale(2, RoundingMode.HALF_UP));
        drawout.setDescription(request.description());
        drawout.setRecipientName(request.recipientName());
        drawout.setRecipientContact(request.recipientContact());
        drawout.setReference(request.reference());
        drawout.setApprovalTier(tier);
        drawout.setInitiatedBy(userId);

        if (tier == SalesConstants.APPROVAL_TIER_1) {
            // Self-approved — immediately approve
            drawout.setStatus(SalesConstants.DRAWOUT_STATUS_APPROVED);
            drawout.setApprovedBy(userId);
            drawout.setApprovedAt(Instant.now());
            recordDrawoutExpense(businessId, shiftId, request.amount(), request.description(), userId);
        } else {
            drawout.setStatus(SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL);
            drawout.setExpiresAt(Instant.now().plusSeconds(PENDING_EXPIRY_MINUTES * 60));
        }

        cashDrawoutRepository.save(drawout);

        // Cash left the drawer when the cashier recorded the drawout — pending
        // or approved. Reject / expire restores it.
        applyDrawerOut(shift, drawout, userId);
        cashDrawoutRepository.save(drawout);
        shiftRepository.save(shift);

        // Tier-1 drawouts self-approve, so their OpEx posts straight away.
        if (SalesConstants.DRAWOUT_STATUS_APPROVED.equals(drawout.getStatus())) {
            postOperatingDrawoutExpense(businessId, shift, drawout, userId);
        }

        // Record audit log
        String auditMeta = String.format(
                "{\"category\":\"%s\",\"amount\":\"%s\",\"recipient\":\"%s\",\"tier\":%d,\"status\":\"%s\"}",
                drawout.getCategory(), drawout.getAmount(), drawout.getRecipientName(),
                drawout.getApprovalTier(), drawout.getStatus());
        recordAudit(businessId, shiftId, SalesConstants.AUDIT_DRAWOUT_INITIATED, userId, auditMeta, null);
        publishDrawoutEvent(businessId, shift, drawout, userId, AuditEventTypes.DRAWOUT_INITIATED, null);
        drawoutApprovalNotifier.notifyInitiated(
                businessId, shift, drawout, getUserName(businessId, userId));

        return toDrawoutResponse(drawout, businessId);
    }

    // ========================================================================
    // APPROVE DRAWOUT
    // ========================================================================

    @Transactional
    public DrawoutResponse approveDrawout(String businessId, String drawoutId, ApproveDrawoutRequest request, String userId) {
        CashDrawout drawout = requireOwnDrawout(businessId, drawoutId);
        refuseCopy(drawout);

        if (!SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL.equals(drawout.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Drawout is not pending approval");
        }

        // Check expiry — put the cash back; the cashier should return it to the till.
        if (drawout.getExpiresAt() != null && Instant.now().isAfter(drawout.getExpiresAt())) {
            expirePendingDrawout(businessId, drawout, userId);
            throw new ResponseStatusException(HttpStatus.GONE, "Drawout has expired");
        }

        Shift shift = shiftRepository.findByIdAndBusinessId(drawout.getShiftId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));

        // Update drawout — expected cash was already reduced at initiate.
        drawout.setStatus(SalesConstants.DRAWOUT_STATUS_APPROVED);
        drawout.setApprovedBy(userId);
        drawout.setApprovedAt(Instant.now());
        cashDrawoutRepository.save(drawout);

        // Idempotent ledger write (covers pre-fix pending rows that never posted).
        cashDrawerLedgerService.recordAmount(
                drawout.getShiftId(), CashDrawerLedgerService.EVENT_DRAWOUT,
                CashDrawerLedgerService.REF_DRAWOUT, drawout.getId(),
                drawout.getAmount().negate(), CashDrawerLedgerService.CONFIDENCE_INFERRED, userId, null);

        recordDrawoutExpense(businessId, drawout.getShiftId(), drawout.getAmount(), drawout.getDescription(), userId);
        postOperatingDrawoutExpense(businessId, shift, drawout, userId);

        // Record audit log
        String auditMeta = String.format(
                "{\"approvalMethod\":\"%s\",\"amount\":\"%s\",\"tier\":%d}",
                request.approvalMethod(), drawout.getAmount(), drawout.getApprovalTier());
        recordAudit(businessId, drawout.getShiftId(), SalesConstants.AUDIT_DRAWOUT_APPROVED, userId, auditMeta, null);
        publishDrawoutEvent(businessId, shift, drawout, userId, AuditEventTypes.DRAWOUT_APPROVED, null);

        return toDrawoutResponse(drawout, businessId);
    }

    // ========================================================================
    // REJECT DRAWOUT
    // ========================================================================

    @Transactional
    public DrawoutResponse rejectDrawout(String businessId, String drawoutId, RejectDrawoutRequest request, String userId) {
        CashDrawout drawout = requireOwnDrawout(businessId, drawoutId);
        refuseCopy(drawout);

        if (!SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL.equals(drawout.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Drawout is not pending approval");
        }

        if (drawout.getExpiresAt() != null && Instant.now().isAfter(drawout.getExpiresAt())) {
            expirePendingDrawout(businessId, drawout, userId);
            throw new ResponseStatusException(HttpStatus.GONE, "Drawout has expired");
        }

        drawout.setStatus(SalesConstants.DRAWOUT_STATUS_REJECTED);
        drawout.setRejectedBy(userId);
        drawout.setRejectionReason(request.rejectionReason());
        cashDrawoutRepository.save(drawout);

        Shift shift = shiftRepository.findByIdAndBusinessId(drawout.getShiftId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        restoreDrawer(shift, drawout, userId);
        cashDrawoutRepository.save(drawout);
        shiftRepository.save(shift);

        // Record audit log
        String auditMeta = String.format(
                "{\"rejectionReason\":\"%s\",\"amount\":\"%s\"}",
                request.rejectionReason(), drawout.getAmount());
        recordAudit(businessId, drawout.getShiftId(), SalesConstants.AUDIT_DRAWOUT_REJECTED, userId, auditMeta, null);
        publishDrawoutEvent(businessId, shift, drawout, userId, AuditEventTypes.DRAWOUT_REJECTED, request.rejectionReason());
        // Pending drawouts never posted an expense; harmless no-op if none exists.
        expenseService.reverseDrawoutExpense(businessId, drawout.getId());

        return toDrawoutResponse(drawout, businessId);
    }

    // ========================================================================
    // VOID DRAWOUT
    // ========================================================================

    @Transactional
    public DrawoutResponse voidDrawout(String businessId, String drawoutId, VoidDrawoutRequest request, String userId) {
        CashDrawout drawout = requireOwnDrawout(businessId, drawoutId);
        refuseCopy(drawout);

        if (!SalesConstants.DRAWOUT_STATUS_APPROVED.equals(drawout.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only approved drawouts can be voided");
        }

        Shift shift = shiftRepository.findByIdAndBusinessId(drawout.getShiftId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));

        if (SalesConstants.SHIFT_STATUS_RECONCILED.equals(shift.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot void a drawout on a reconciled shift");
        }

        drawout.setStatus(SalesConstants.DRAWOUT_STATUS_VOIDED);
        drawout.setVoidedBy(userId);
        drawout.setVoidReason(request.voidReason());
        drawout.setVoidedAt(Instant.now());
        cashDrawoutRepository.save(drawout);

        restoreDrawer(shift, drawout, userId);
        cashDrawoutRepository.save(drawout);
        shiftRepository.save(shift);

        // Record audit log
        String auditMeta = String.format(
                "{\"voidReason\":\"%s\",\"amountReversed\":\"%s\"}",
                request.voidReason(), drawout.getAmount());
        recordAudit(businessId, drawout.getShiftId(), SalesConstants.AUDIT_DRAWOUT_VOIDED, userId, auditMeta, null);
        publishDrawoutEvent(businessId, shift, drawout, userId, AuditEventTypes.DRAWOUT_VOIDED, request.voidReason());
        expenseService.reverseDrawoutExpense(businessId, drawout.getId());

        return toDrawoutResponse(drawout, businessId);
    }

    // ========================================================================
    // GET SHIFT DRAWOUTS
    // ========================================================================

    @Transactional(readOnly = true)
    public List<DrawoutResponse> getShiftDrawouts(String businessId, String shiftId) {
        // Verify shift exists and belongs to business
        shiftRepository.findByIdAndBusinessId(shiftId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));

        return cashDrawoutRepository.findByShiftIdOrderByCreatedAtDesc(shiftId)
                .stream()
                .map(d -> toDrawoutResponse(d, businessId))
                .toList();
    }

    @Transactional(readOnly = true)
    public DrawoutResponse getDrawout(String businessId, String drawoutId) {
        CashDrawout drawout = requireOwnDrawout(businessId, drawoutId);
        return toDrawoutResponse(drawout, businessId);
    }

    @Transactional(readOnly = true)
    public zelisline.ub.sales.api.dto.PublicDrawoutReviewResponse reviewByToken(String token) {
        CashDrawout drawout = requireDrawoutFromToken(token);
        Shift shift = shiftRepository.findById(drawout.getShiftId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        String shopName = businessRepository.findById(shift.getBusinessId())
                .map(zelisline.ub.tenancy.domain.Business::getName)
                .orElse("Shop");
        String currency = businessRepository.findById(shift.getBusinessId())
                .map(zelisline.ub.tenancy.domain.Business::getCurrency)
                .filter(c -> c != null && !c.isBlank())
                .orElse("KES");
        boolean canApprove = SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL.equals(drawout.getStatus())
                && (drawout.getExpiresAt() == null || Instant.now().isBefore(drawout.getExpiresAt()));
        return new zelisline.ub.sales.api.dto.PublicDrawoutReviewResponse(
                drawout.getId(),
                drawout.getShiftId(),
                drawout.getStatus(),
                drawout.getCategory(),
                drawout.getAmount(),
                currency,
                drawout.getDescription(),
                drawout.getRecipientName(),
                getUserName(shift.getBusinessId(), drawout.getInitiatedBy()),
                shopName,
                drawout.getCreatedAt(),
                drawout.getExpiresAt(),
                canApprove);
    }

    @Transactional
    public DrawoutResponse approveByToken(String token) {
        CashDrawout drawout = requireDrawoutFromToken(token);
        refuseCopy(drawout);
        Shift shift = shiftRepository.findById(drawout.getShiftId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        String actorId = drawoutApprovalNotifier.resolveLinkActorUserId(shift.getBusinessId());
        if (actorId == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No owner is available to approve this drawout");
        }
        return approveDrawout(
                shift.getBusinessId(),
                drawout.getId(),
                new zelisline.ub.sales.api.dto.ApproveDrawoutRequest("LINK"),
                actorId);
    }

    @Transactional
    public DrawoutResponse rejectByToken(String token, String reason) {
        CashDrawout drawout = requireDrawoutFromToken(token);
        refuseCopy(drawout);
        Shift shift = shiftRepository.findById(drawout.getShiftId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        String actorId = drawoutApprovalNotifier.resolveLinkActorUserId(shift.getBusinessId());
        if (actorId == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No owner is available to reject this drawout");
        }
        String rejection = reason != null && !reason.isBlank() ? reason.trim() : "Rejected from approval link";
        return rejectDrawout(
                shift.getBusinessId(),
                drawout.getId(),
                new zelisline.ub.sales.api.dto.RejectDrawoutRequest(rejection),
                actorId);
    }

    /**
     * The drawout, only when it belongs to this business. Drawouts carry no business id of their
     * own; their shift does. Checked before anything else, so a drawout of another business answers
     * the same "not found" whatever its state, and nothing about it is touched or revealed.
     */
    /**
     * Copies of drawouts from the other side of desktop sync are read-only:
     * acting on one here would move cash or post an expense on the side that
     * does not own the shift (ADR 0072).
     */
    private static void refuseCopy(CashDrawout drawout) {
        if (drawout.isMirrored()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This drawout belongs to another till or the online shop. Approve, reject or void it there.");
        }
    }

    private CashDrawout requireOwnDrawout(String businessId, String drawoutId) {
        CashDrawout drawout = cashDrawoutRepository.findById(drawoutId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Drawout not found"));
        if (shiftRepository.findByIdAndBusinessId(drawout.getShiftId(), businessId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Drawout not found");
        }
        return drawout;
    }

    private CashDrawout requireDrawoutFromToken(String token) {
        String drawoutId = drawoutApprovalToken.verifyDrawoutId(token);
        if (drawoutId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This approval link is invalid or expired");
        }
        return cashDrawoutRepository.findById(drawoutId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Drawout not found"));
    }

    // ========================================================================
    // GET PENDING DRAWOUTS
    // ========================================================================

    @Transactional(readOnly = true)
    public List<DrawoutResponse> getPendingDrawouts(String businessId) {
        // Get open shift IDs for this business
        List<Shift> openShifts = shiftRepository.findByBusinessIdFiltered(
                businessId, null, SalesConstants.SHIFT_STATUS_OPEN, Pageable.unpaged()).getContent();

        List<CashDrawout> allPending = new ArrayList<>();
        for (Shift shift : openShifts) {
            allPending.addAll(cashDrawoutRepository.findByShiftIdAndStatusOrderByCreatedAtDesc(
                    shift.getId(), SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL));
        }

        return allPending.stream()
                .filter(d -> !d.isMirrored())
                .map(d -> toDrawoutResponse(d, businessId))
                .toList();
    }

    // ========================================================================
    // RECURRING ITEMS
    // ========================================================================

    @Transactional(readOnly = true)
    public List<RecurringDrawoutItemResponse> listRecurringItems(String businessId) {
        return recurringDrawoutItemRepository.findByBusinessIdAndIsActiveOrderByNameAsc(businessId, true)
                .stream()
                .map(item -> toRecurringItemResponse(item, businessId))
                .toList();
    }

    @Transactional
    public RecurringDrawoutItemResponse createRecurringItem(
            String businessId,
            String name,
            String category,
            BigDecimal defaultAmount,
            BigDecimal amountTolerance,
            String defaultDescription,
            String defaultRecipient,
            String frequency,
            Integer maxPerShift,
            boolean requiresApproval,
            String userId
    ) {
        RecurringDrawoutItem item = new RecurringDrawoutItem();
        item.setBusinessId(businessId);
        item.setName(name);
        item.setCategory(category);
        item.setDefaultAmount(defaultAmount.setScale(2, RoundingMode.HALF_UP));
        item.setAmountTolerance(amountTolerance != null
                ? amountTolerance.setScale(2, RoundingMode.HALF_UP)
                : new BigDecimal("20.00"));
        item.setDefaultDescription(defaultDescription);
        item.setDefaultRecipient(defaultRecipient);
        item.setFrequency(frequency != null ? frequency : SalesConstants.RECURRING_FREQ_DAILY);
        item.setMaxPerShift(maxPerShift);
        item.setRequiresApproval(requiresApproval);
        item.setActive(true);
        item.setCreatedBy(userId);
        recurringDrawoutItemRepository.save(item);

        return toRecurringItemResponse(item, businessId);
    }

    // ========================================================================
    // APPROVAL TIER DETERMINATION
    // ========================================================================

    /**
     * Determines the approval tier for a drawout amount.
     * Tier 1: ≤ 500 (self-approved)
     * Tier 2: 501 - 2,000 (supervisor PIN)
     * Tier 3: 2,001 - 10,000 (supervisor presence)
     * Tier 4: > 10,000 (manager only)
     *
     * If the drawout is recurring and the item requires approval, forces Tier 2 minimum.
     */
    public int determineApprovalTier(BigDecimal amount, String category, String recurringItemId) {
        // Check if recurring item forces approval
        if (recurringItemId != null && !recurringItemId.isBlank()) {
            RecurringDrawoutItem item = recurringDrawoutItemRepository.findById(recurringItemId).orElse(null);
            if (item != null && item.isRequiresApproval()) {
                return Math.max(SalesConstants.APPROVAL_TIER_2, tierByAmount(amount));
            }
        }

        return tierByAmount(amount);
    }

    private int tierByAmount(BigDecimal amount) {
        if (amount.compareTo(DEFAULT_TIER_1_MAX) <= 0) {
            return SalesConstants.APPROVAL_TIER_1;
        } else if (amount.compareTo(DEFAULT_TIER_2_MAX) <= 0) {
            return SalesConstants.APPROVAL_TIER_2;
        } else if (amount.compareTo(DEFAULT_TIER_3_MAX) <= 0) {
            return SalesConstants.APPROVAL_TIER_3;
        } else {
            return SalesConstants.APPROVAL_TIER_4;
        }
    }

    // ========================================================================
    // HELPERS
    // ========================================================================

    private boolean isValidCategory(String category) {
        return SalesConstants.DRAWOUT_CATEGORY_PETTY_CASH.equals(category)
                || SalesConstants.DRAWOUT_CATEGORY_CASUAL_LABOUR.equals(category)
                || SalesConstants.DRAWOUT_CATEGORY_SUPPLIER_PAYMENT.equals(category)
                || SalesConstants.DRAWOUT_CATEGORY_RECURRING.equals(category)
                || SalesConstants.DRAWOUT_CATEGORY_OTHER.equals(category);
    }

    /**
     * Pending and approved drawouts that never reduced expected cash (legacy
     * pending rows, or a close that raced initiate). Idempotent via
     * {@code appliedToTill}.
     */
    public void applyUnappliedLiveDrawouts(Shift shift) {
        if (shift == null || shift.getId() == null) {
            return;
        }
        List<CashDrawout> live = new ArrayList<>();
        live.addAll(cashDrawoutRepository.findByShiftIdAndStatusOrderByCreatedAtDesc(
                shift.getId(), SalesConstants.DRAWOUT_STATUS_PENDING_APPROVAL));
        live.addAll(cashDrawoutRepository.findByShiftIdAndStatusOrderByCreatedAtDesc(
                shift.getId(), SalesConstants.DRAWOUT_STATUS_APPROVED));
        boolean changed = false;
        for (CashDrawout drawout : live) {
            if (drawout.isAppliedToTill()) {
                continue;
            }
            applyDrawerOut(shift, drawout, drawout.getInitiatedBy());
            cashDrawoutRepository.save(drawout);
            changed = true;
        }
        if (changed) {
            syncClosedVariance(shift);
        }
    }

    private void applyDrawerOut(Shift shift, CashDrawout drawout, String userId) {
        if (drawout.isAppliedToTill()) {
            return;
        }
        // A till's shift: its drawer is counted on the till (ADR 0077 S4).
        TillShiftGuard.assertNotTillsShift(shift);
        shift.setExpectedClosingCash(shift.getExpectedClosingCash()
                .subtract(drawout.getAmount())
                .setScale(2, RoundingMode.HALF_UP));
        cashDrawerLedgerService.recordAmount(
                shift.getId(), CashDrawerLedgerService.EVENT_DRAWOUT,
                CashDrawerLedgerService.REF_DRAWOUT, drawout.getId(),
                drawout.getAmount().negate(), CashDrawerLedgerService.CONFIDENCE_INFERRED, userId, null);
        drawout.setAppliedToTill(true);
        syncClosedVariance(shift);
    }

    private void restoreDrawer(Shift shift, CashDrawout drawout, String userId) {
        if (!drawout.isAppliedToTill()) {
            return;
        }
        TillShiftGuard.assertNotTillsShift(shift);
        shift.setExpectedClosingCash(shift.getExpectedClosingCash()
                .add(drawout.getAmount())
                .setScale(2, RoundingMode.HALF_UP));
        cashDrawerLedgerService.recordAmount(
                drawout.getShiftId(), CashDrawerLedgerService.EVENT_DRAWOUT_REVERSAL,
                CashDrawerLedgerService.REF_DRAWOUT, drawout.getId(),
                drawout.getAmount(), CashDrawerLedgerService.CONFIDENCE_INFERRED, userId, null);
        drawout.setAppliedToTill(false);
        syncClosedVariance(shift);
    }

    private void syncClosedVariance(Shift shift) {
        if (shift == null || !SalesConstants.SHIFT_STATUS_CLOSED.equals(shift.getStatus())) {
            return;
        }
        if (shift.getCountedClosingCash() == null || shift.getExpectedClosingCash() == null) {
            return;
        }
        shift.setClosingVariance(shift.getCountedClosingCash()
                .subtract(shift.getExpectedClosingCash())
                .setScale(2, RoundingMode.HALF_UP));
    }

    private void expirePendingDrawout(String businessId, CashDrawout drawout, String userId) {
        drawout.setStatus(SalesConstants.DRAWOUT_STATUS_EXPIRED);
        Shift shift = shiftRepository.findByIdAndBusinessId(drawout.getShiftId(), businessId).orElse(null);
        if (shift != null) {
            restoreDrawer(shift, drawout, userId);
            shiftRepository.save(shift);
        }
        cashDrawoutRepository.save(drawout);
        expenseService.reverseDrawoutExpense(businessId, drawout.getId());
        recordAudit(businessId, drawout.getShiftId(), SalesConstants.AUDIT_DRAWOUT_EXPIRED, userId,
                "{\"reason\":\"Auto-expired\",\"originalAmount\":\"" + drawout.getAmount() + "\"}", null);
    }

    private void recordDrawoutExpense(String businessId, String shiftId, BigDecimal amount, String description, String userId) {
        ShiftExpense expense = new ShiftExpense();
        expense.setBusinessId(businessId);
        expense.setShiftId(shiftId);
        expense.setType(SalesConstants.EXPENSE_TYPE_DRAWOUT);
        expense.setAmount(amount);
        expense.setDescription(description);
        expense.setAuthorisedBy(userId);
        shiftExpenseRepository.save(expense);
    }

    /**
     * Post a drawout to finance as operating expense when its category is real
     * operating spend. Supplier payments and uncategorised drawouts stay
     * till-only. Idempotent — re-approval or replayed events do not double-post.
     */
    private void postOperatingDrawoutExpense(
            String businessId, Shift shift, CashDrawout drawout, String userId) {
        if (!OPERATING_DRAWOUT_CATEGORIES.contains(drawout.getCategory())) {
            return;
        }
        expenseService.postDrawoutExpense(
                businessId,
                drawout.getId(),
                shift.getBranchId(),
                drawout.getAmount(),
                drawoutExpenseCategoryCode(drawout.getCategory()),
                drawoutExpenseName(drawout),
                businessDateOf(businessId, drawout.getCreatedAt()),
                userId);
    }

    /**
     * Manager action for a drawout the automatic rule leaves till-only (today:
     * categories flagged "Review"): post it as operating expense under a chosen
     * category code. Idempotent per drawout through the shared posting path.
     *
     * @return true when a new expense was posted, false when one already existed
     */
    @Transactional
    public boolean classifyDrawoutAsExpense(
            String businessId, String drawoutId, String categoryCode, String userId) {
        CashDrawout drawout = requireOwnDrawout(businessId, drawoutId);
        refuseCopy(drawout);
        Shift shift = shiftRepository.findByIdAndBusinessId(drawout.getShiftId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        if (!SalesConstants.DRAWOUT_STATUS_APPROVED.equals(drawout.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only an approved drawout can be posted to expenses");
        }
        String code;
        try {
            code = ExpenseCategoryCodes.normalize(categoryCode);
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        }
        if (code == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "categoryCode is required");
        }
        return expenseService.postDrawoutExpense(
                businessId,
                drawout.getId(),
                shift.getBranchId(),
                drawout.getAmount(),
                code,
                drawoutExpenseName(drawout),
                businessDateOf(businessId, drawout.getCreatedAt()),
                userId);
    }

    /** The business-day of an instant — expenses land on the day they happened, not the day they were approved. */
    private LocalDate businessDateOf(String businessId, Instant instant) {
        ZoneId zone = BusinessTimeZones.of(businessRepository.findById(businessId).orElse(null));
        return LocalDate.ofInstant(instant == null ? Instant.now() : instant, zone);
    }

    private static String drawoutExpenseName(CashDrawout drawout) {
        String description = drawout.getDescription();
        if (description != null && !description.isBlank()) {
            return description.trim();
        }
        return drawoutCategoryName(drawout.getCategory());
    }

    /** Maps a drawout category onto the soft expense taxonomy. */
    private static String drawoutExpenseCategoryCode(String category) {
        if (SalesConstants.DRAWOUT_CATEGORY_CASUAL_LABOUR.equals(category)) {
            return ExpenseCategoryCodes.SALARIES;
        }
        return ExpenseCategoryCodes.OTHER;
    }

    private static String drawoutCategoryName(String category) {
        if (SalesConstants.DRAWOUT_CATEGORY_PETTY_CASH.equals(category)) {
            return "Petty cash";
        }
        if (SalesConstants.DRAWOUT_CATEGORY_CASUAL_LABOUR.equals(category)) {
            return "Casual labour";
        }
        if (SalesConstants.DRAWOUT_CATEGORY_RECURRING.equals(category)) {
            return "Recurring bill";
        }
        return "Till drawout";
    }

    private void recordAudit(String businessId, String shiftId, String eventType, String performedBy,
                              String metadata, String ipAddress) {
        ShiftAuditLog log = new ShiftAuditLog();
        log.setBusinessId(businessId);
        log.setShiftId(shiftId);
        log.setEventType(eventType);
        log.setPerformedBy(performedBy);
        log.setMetadata(metadata);
        log.setIpAddress(ipAddress);
        shiftAuditLogRepository.save(log);
    }

    private void publishDrawoutEvent(String businessId, Shift shift, CashDrawout drawout, String userId, String eventType, String reason) {
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.CASH_DRAWER, eventType, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(shift == null ? null : shift.getBranchId())
                .actor(userId, AuditEventActorType.USER)
                .target("drawout", drawout.getId())
                .targetLabel(drawout.getCategory() + " drawout " + drawout.getAmount().toPlainString())
                .shiftId(drawout.getShiftId())
                .newState(map(
                        "category", drawout.getCategory(),
                        "amount", drawout.getAmount().toPlainString(),
                        "status", drawout.getStatus(),
                        "approvalTier", drawout.getApprovalTier()))
                .source("pos_terminal")
                .reason(reason)
                .build());
    }

    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            map.put((String) entries[i], entries[i + 1]);
        }
        return map;
    }

    private String getUserName(String businessId, String userId) {
        if (userId == null) return null;
        return userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId)
                .map(User::getName)
                .orElse("Unknown User");
    }

    /**
     * Cashiers and butcher cashiers may only record drawouts when till settings
     * enable {@code pos.cashier_drawout}. Owners, admins, and managers are unchanged.
     */
    private void assertCashierMayInitiateDrawout(String businessId, String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        String roleId = userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId)
                .map(User::getRoleId)
                .orElse(null);
        if (roleId == null || roleId.isBlank()) {
            return;
        }
        String roleKey = roleRepository.findById(roleId.trim())
                .map(role -> role.getRoleKey() == null ? "" : role.getRoleKey().trim().toLowerCase())
                .orElse("");
        if (!CASHIER_ROLE.equals(roleKey) && !BUTCHER_CASHIER_ROLE.equals(roleKey)) {
            return;
        }
        if (!featureFlagService.cashierMayRecordDrawout(businessId, userId, roleKey)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Drawouts from cashier are not enabled");
        }
    }

    // ========================================================================
    // DTO CONVERSION
    // ========================================================================

    private DrawoutResponse toDrawoutResponse(CashDrawout d, String businessId) {
        return new DrawoutResponse(
                d.getId(), d.getShiftId(), d.getRegisterId(),
                d.getCategory(), d.getRecurringItemId(),
                d.getAmount(), d.getDescription(),
                d.getRecipientName(), d.getRecipientContact(),
                d.getReference(), d.getStatus(), d.getApprovalTier(),
                d.getInitiatedBy(), getUserName(businessId, d.getInitiatedBy()),
                d.getApprovedBy(), getUserName(businessId, d.getApprovedBy()),
                d.getApprovedAt(),
                d.getRejectedBy(), getUserName(businessId, d.getRejectedBy()),
                d.getRejectionReason(),
                d.getVoidedBy(), getUserName(businessId, d.getVoidedBy()),
                d.getVoidReason(), d.getVoidedAt(),
                d.getExpiresAt(), d.getCreatedAt(), d.getUpdatedAt()
        );
    }

    private RecurringDrawoutItemResponse toRecurringItemResponse(RecurringDrawoutItem item, String businessId) {
        return new RecurringDrawoutItemResponse(
                item.getId(), item.getBusinessId(), item.getName(),
                item.getCategory(), item.getDefaultAmount(), item.getAmountTolerance(),
                item.getDefaultDescription(), item.getDefaultRecipient(),
                item.getFrequency(), item.getMaxPerShift(),
                item.isRequiresApproval(), item.isActive(),
                item.getCreatedBy(), getUserName(businessId, item.getCreatedBy()),
                item.getCreatedAt(), item.getUpdatedAt()
        );
    }
}
