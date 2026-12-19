package zelisline.ub.sales.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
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
import zelisline.ub.finance.LedgerAccountCodes;
import zelisline.ub.finance.application.CashDrawerSummaryService;
import zelisline.ub.finance.application.LedgerAccountResolver;
import zelisline.ub.finance.application.LedgerPostingPort;
import zelisline.ub.finance.domain.JournalEntry;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.api.dto.DenominationEntry;
import zelisline.ub.sales.api.dto.DenominationResponse;
import zelisline.ub.sales.api.dto.DrawerBalanceResponse;
import zelisline.ub.sales.api.dto.LastClosedShiftFloatResponse;
import zelisline.ub.sales.api.dto.PatchUpdateShiftOpeningRequest;
import zelisline.ub.sales.api.dto.PostCloseShiftRequest;
import zelisline.ub.sales.api.dto.PostOpenShiftRequest;
import zelisline.ub.sales.api.dto.ShiftAuditEntryResponse;
import zelisline.ub.sales.api.dto.ShiftDetailResponse;
import zelisline.ub.sales.api.dto.ShiftExpenseResponse;
import zelisline.ub.sales.api.dto.ShiftListResponse;
import zelisline.ub.sales.api.dto.ShiftListItemResponse;
import zelisline.ub.sales.api.dto.ShiftResponse;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.domain.ShiftTillTransfer;
import zelisline.ub.sales.domain.ShiftAuditLog;
import zelisline.ub.sales.domain.ShiftDenomination;
import zelisline.ub.sales.domain.ShiftExpense;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftAuditLogRepository;
import zelisline.ub.sales.repository.ShiftDenominationRepository;
import zelisline.ub.sales.repository.ShiftExpenseRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.sales.repository.ShiftTillTransferRepository;
import zelisline.ub.tenancy.application.BranchResolutionService;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.till.repository.TillDeviceRepository;
import zelisline.ub.grocery.GroceryConstants;
import zelisline.ub.grocery.repository.GroceryInvoiceRepository;
import zelisline.ub.posdraft.application.PosDraftService;

@Service
@RequiredArgsConstructor
public class ShiftService {

    private static final BigDecimal MONEY_TOLERANCE = new BigDecimal("0.01");

    private final ShiftRepository shiftRepository;
    private final ShiftDenominationRepository shiftDenominationRepository;
    private final ShiftAuditLogRepository shiftAuditLogRepository;
    private final ShiftExpenseRepository shiftExpenseRepository;
    private final BranchRepository branchRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final TillDeviceRepository tillDeviceRepository;
    private final OpenShiftResolver openShiftResolver;
    private final BranchResolutionService branchResolutionService;
    private final CashDrawerSummaryService cashDrawerSummaryService;
    private final CashDrawerLedgerService cashDrawerLedgerService;
    private final DrawoutService drawoutService;
    private final LedgerPostingPort ledgerPostingPort;
    private final LedgerAccountResolver ledgerAccountResolver;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;
    private final PosDraftService posDraftService;
    private final GroceryInvoiceRepository groceryInvoiceRepository;
    private final ShiftTillTransferRepository shiftTillTransferRepository;
    private final SaleRepository saleRepository;

    /** Delivery bills that still have to be paid or returned before a shift can close. */
    private static final List<String> OPEN_REMOTE_BILL_STATUSES = List.of(
            GroceryConstants.STATUS_PENDING_PAYMENT,
            GroceryConstants.STATUS_EXPIRED);

    // ========================================================================
    // OPEN SHIFT
    // ========================================================================

    @Transactional
    public ShiftResponse openShift(String businessId, PostOpenShiftRequest req, String userId) {
        return openShift(businessId, req, userId, null);
    }

    @Transactional
    public ShiftResponse openShift(
            String businessId,
            PostOpenShiftRequest req,
            String userId,
            String tillDeviceHeader
    ) {
        String branchId = req.branchId();
        Branch branch = requireBranch(businessId, branchId);
        String tillKey = openShiftResolver.resolveTillKeyForOpen(businessId, branchId, tillDeviceHeader);

        if (openShiftResolver.hasOpenConflict(businessId, branchId, tillKey)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, OpenShiftResolver.conflictMessage(tillKey));
        }

        BigDecimal opening = req.openingCash().setScale(2, RoundingMode.HALF_UP);

        Shift s = new Shift();
        s.setBusinessId(businessId);
        s.setBranchId(branchId);
        s.setOpenedBy(userId);
        s.setTillDeviceKey(tillKey);
        s.setStatus(SalesConstants.SHIFT_STATUS_OPEN);
        s.setOpeningCash(opening);
        s.setExpectedClosingCash(opening);
        s.setOpeningNotes(blankToNull(req.notes()));
        shiftRepository.save(s);

        eventPublisher.publishEvent(new zelisline.ub.platform.realtime.RealtimeBridge.ShiftOpenedEvent(
                businessId, branchId, s.getId(), userId, opening));

        // Save opening denominations if provided
        List<DenominationResponse> openingDenoms = Collections.emptyList();
        if (req.denominations() != null && !req.denominations().isEmpty()) {
            openingDenoms = saveDenominations(s.getBusinessId(), s.getId(), SalesConstants.DENOM_COUNT_TYPE_OPENING, req.denominations());
            // Recompute opening cash from denominations if they were provided
            BigDecimal denomTotal = openingDenoms.stream()
                    .map(DenominationResponse::total)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP);
            s.setOpeningCash(denomTotal);
            s.setExpectedClosingCash(denomTotal);
        }

        // Seed the per-denomination ledger from the opening float.
        cashDrawerLedgerService.recordOpening(s.getId(), req.denominations(), s.getOpeningCash(), userId);

        // Record legacy audit log
        recordAudit(s.getBusinessId(), s.getId(), SalesConstants.AUDIT_SHIFT_OPENED, userId,
                "{\"openingCash\":\"" + s.getOpeningCash() + "\"}", null);

        // Record unified audit event
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.CASH_DRAWER, AuditEventTypes.SHIFT_OPENED, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(branchId)
                .actor(userId, AuditEventActorType.USER)
                .target("shift", s.getId())
                .targetLabel("Shift " + s.getId().substring(0, 8))
                .shiftId(s.getId())
                .newState(map("openingCash", s.getOpeningCash().toPlainString(), "status", s.getStatus()))
                .source("pos_terminal")
                .build());

        return toDto(s, branch.getName(), userId, openingDenoms, null);
    }

    private static Map<String, Object> map(Object... entries) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            map.put((String) entries[i], entries[i + 1]);
        }
        return map;
    }

    // ========================================================================
    // GET CURRENT OPEN SHIFT
    // ========================================================================

    @Transactional(readOnly = true)
    public ShiftResponse getCurrentOpenShift(String businessId, String branchId) {
        return getCurrentOpenShift(businessId, branchId, null);
    }

    @Transactional(readOnly = true)
    public ShiftResponse getCurrentOpenShift(String businessId, String branchId, String tillDeviceHeader) {
        Branch branch = requireBranch(businessId, branchId);
        Shift s = openShiftResolver
                .findOpen(businessId, branchId, tillDeviceHeader)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No open shift"));

        List<DenominationResponse> openingDenoms = shiftDenominationRepository
                .findByShiftIdAndCountTypeOrderByDenominationDesc(s.getId(), SalesConstants.DENOM_COUNT_TYPE_OPENING)
                .stream()
                .map(ShiftService::toDenomDto)
                .toList();
        List<DenominationResponse> closingDenoms = shiftDenominationRepository
                .findByShiftIdAndCountTypeOrderByDenominationDesc(s.getId(), SalesConstants.DENOM_COUNT_TYPE_CLOSING)
                .stream()
                .map(ShiftService::toDenomDto)
                .toList();

        return toDto(s, branch.getName(), s.getOpenedBy(), openingDenoms, closingDenoms.isEmpty() ? null : closingDenoms);
    }

    // ========================================================================
    // TRANSFER SHIFT TO ANOTHER DEVICE
    // ========================================================================

    /**
     * The caller's own open shifts at this branch that sit on a different till than this
     * device. A cashier whose till lost power signs in on another device and is offered these
     * instead of opening a second drawer.
     */
    @Transactional(readOnly = true)
    public List<ShiftResponse> listTransferableShifts(
            String businessId,
            String branchId,
            String userId,
            String tillDeviceHeader
    ) {
        Branch branch = requireBranch(businessId, branchId);
        String here = openShiftResolver.normalizeTillDeviceKey(tillDeviceHeader);
        if (here == null) {
            return List.of();
        }
        return shiftRepository
                .findByBusinessIdAndBranchIdAndOpenedByAndStatusOrderByOpenedAtDesc(
                        businessId, branchId, userId, SalesConstants.SHIFT_STATUS_OPEN)
                .stream()
                .filter(s -> isTransferable(s) && !here.equals(s.getTillDeviceKey()))
                .map(s -> toDto(s, branch.getName(), userId, List.of(), null))
                .toList();
    }

    /**
     * Moves the caller's open shift onto this device. The drawer, its sales and counts stay
     * on the same shift; only the till it is bound to changes. Unpaid delivery bills held by
     * the old till move with it so this device can clear them and closing still waits on them.
     */
    @Transactional
    public ShiftResponse transferShiftToThisTill(
            String businessId,
            String shiftId,
            String userId,
            String roleId,
            String assignedBranchId,
            String tillDeviceHeader
    ) {
        String targetKey = openShiftResolver.normalizeTillDeviceKey(tillDeviceHeader);
        if (targetKey == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "This device has no till id, so the shift cannot be moved to it.");
        }
        Shift s = shiftRepository.findByIdAndBusinessIdForUpdate(shiftId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        branchResolutionService.requireBranchForLockedRole(roleId, assignedBranchId, s.getBranchId());
        if (!userId.equals(s.getOpenedBy())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only the cashier who opened this shift can move it to another till.");
        }
        if (!SalesConstants.SHIFT_STATUS_OPEN.equals(s.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This shift is already closed.");
        }
        if (!isTransferable(s)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This shift cannot be moved to another till.");
        }
        String fromKey = s.getTillDeviceKey();
        Branch branch = requireBranch(businessId, s.getBranchId());
        if (targetKey.equals(fromKey)) {
            return toDto(s, branch.getName(), userId, List.of(), null);
        }
        // Same trust rule as opening a shift here.
        openShiftResolver.resolveTillKeyForOpen(businessId, s.getBranchId(), targetKey);
        if (openShiftResolver.hasOpenConflict(businessId, s.getBranchId(), targetKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This till already has an open shift. Close it before moving yours here.");
        }

        s.setTillDeviceKey(targetKey);
        shiftRepository.save(s);

        ShiftTillTransfer move = new ShiftTillTransfer();
        move.setBusinessId(businessId);
        move.setBranchId(s.getBranchId());
        move.setShiftId(s.getId());
        move.setFromTillKey(fromKey);
        move.setToTillKey(targetKey);
        move.setTransferredBy(userId);
        shiftTillTransferRepository.save(move);

        int billsMoved = 0;
        for (var bill : groceryInvoiceRepository.findOpenRemoteBillsForTill(
                businessId, s.getBranchId(), fromKey, OPEN_REMOTE_BILL_STATUSES)) {
            bill.setTillDeviceKey(targetKey);
            billsMoved++;
        }

        recordAudit(s.getBusinessId(), s.getId(), SalesConstants.AUDIT_SHIFT_TRANSFERRED, userId,
                "{\"fromTill\":\"" + escapeJson(fromKey) + "\",\"toTill\":\"" + escapeJson(targetKey)
                        + "\",\"billsMoved\":" + billsMoved + "}",
                null);
        auditEventPublisher.publish(auditEventBuilder.builder(
                        AuditEventCategory.CASH_DRAWER, AuditEventTypes.SHIFT_TRANSFERRED, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(s.getBranchId())
                .actor(userId, AuditEventActorType.USER)
                .target("shift", s.getId())
                .targetLabel("Shift " + s.getId().substring(0, 8))
                .shiftId(s.getId())
                .oldState(map("tillDeviceKey", fromKey))
                .newState(map("tillDeviceKey", targetKey, "billsMoved", billsMoved))
                .source("pos_terminal")
                .build());

        List<DenominationResponse> openingDenoms = shiftDenominationRepository
                .findByShiftIdAndCountTypeOrderByDenominationDesc(s.getId(), SalesConstants.DENOM_COUNT_TYPE_OPENING)
                .stream()
                .map(ShiftService::toDenomDto)
                .toList();
        return toDto(s, branch.getName(), userId, openingDenoms, null);
    }

    /**
     * Only a cashier's own till-bound drawer moves. The legacy shared branch drawer already
     * follows every device, and a hidden shift (shifts switched off) belongs to its till.
     */
    private static boolean isTransferable(Shift s) {
        return !s.isAutoManaged()
                && !s.isMirrored()
                && s.getTillDeviceKey() != null
                && !s.getTillDeviceKey().isBlank();
    }

    // ========================================================================
    // LAST CLOSED SHIFT FLOAT (for opening prefill)
    // ========================================================================

    @Transactional(readOnly = true)
    public LastClosedShiftFloatResponse getLastClosedShiftFloat(String businessId, String branchId) {
        return getLastClosedShiftFloat(businessId, branchId, null);
    }

    @Transactional(readOnly = true)
    public LastClosedShiftFloatResponse getLastClosedShiftFloat(
            String businessId,
            String branchId,
            String tillDeviceHeader
    ) {
        requireBranch(businessId, branchId);
        String tillKey = openShiftResolver.normalizeTillDeviceKey(tillDeviceHeader);
        List<Shift> closed = shiftRepository.findClosedByBusinessIdAndBranchIdAndTillDeviceKey(
                businessId,
                branchId,
                tillKey,
                SalesConstants.SHIFT_STATUS_CLOSED,
                PageRequest.of(0, 1)
        );
        if (closed.isEmpty() && tillKey != null) {
            // Prefill from shared branch float when this till has no prior close.
            closed = shiftRepository.findClosedByBusinessIdAndBranchIdAndTillDeviceKey(
                    businessId,
                    branchId,
                    null,
                    SalesConstants.SHIFT_STATUS_CLOSED,
                    PageRequest.of(0, 1)
            );
        }
        if (closed.isEmpty()) {
            return LastClosedShiftFloatResponse.empty(branchId);
        }
        Shift s = closed.get(0);
        List<DenominationResponse> closingDenoms = shiftDenominationRepository
                .findByShiftIdAndCountTypeOrderByDenominationDesc(
                        s.getId(),
                        SalesConstants.DENOM_COUNT_TYPE_CLOSING
                )
                .stream()
                .map(ShiftService::toDenomDto)
                .toList();
        return new LastClosedShiftFloatResponse(
                s.getId(),
                s.getBranchId(),
                s.getClosedAt(),
                s.getCountedClosingCash(),
                closingDenoms
        );
    }

    // ========================================================================
    // CLOSE SHIFT
    // ========================================================================

    @Transactional
    public ShiftResponse closeShift(
            String businessId,
            String shiftId,
            PostCloseShiftRequest req,
            String userId
    ) {
        return closeShift(businessId, shiftId, req, userId, null, null);
    }

    @Transactional
    public ShiftResponse closeShift(
            String businessId,
            String shiftId,
            PostCloseShiftRequest req,
            String userId,
            String roleId
    ) {
        return closeShift(businessId, shiftId, req, userId, roleId, null);
    }

    @Transactional
    public ShiftResponse closeShift(
            String businessId,
            String shiftId,
            PostCloseShiftRequest req,
            String userId,
            String roleId,
            String tillDeviceHeader
    ) {
        Shift s = shiftRepository.findByIdAndBusinessIdForUpdate(shiftId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        if (!SalesConstants.SHIFT_STATUS_OPEN.equals(s.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Shift is not open");
        }
        // A till's shift is read-only online, except an owner or admin may close or void it
        // from Shifts when the shop computer is not the place they can do it (ADR 0077 S4).
        if (!isOwnerOrAdmin(roleId)) {
            TillShiftGuard.assertNotTillsShift(s);
        }
        assertCanCloseShift(s, userId, roleId, tillDeviceHeader);
        assertRemoteBillsSettled(s, userId);
        return finishClose(s, req, userId, true);
    }

    /**
     * Closes a shift the caller has already locked and checked. A till handover passes
     * {@code voidCarts = false}: carts in progress and unpaid bills stay on the till for the
     * incoming cashier instead of being voided or blocking the close.
     */
    ShiftResponse finishClose(Shift s, PostCloseShiftRequest req, String userId, boolean voidCarts) {
        String businessId = s.getBusinessId();
        String shiftId = s.getId();
        drawoutService.applyUnappliedLiveDrawouts(s);

        String branchName = getBranchName(businessId, s.getBranchId());

        BigDecimal counted = req.countedClosingCash().setScale(2, RoundingMode.HALF_UP);
        BigDecimal expected = s.getExpectedClosingCash().setScale(2, RoundingMode.HALF_UP);

        // Save closing denominations if provided
        List<DenominationResponse> closingDenoms = Collections.emptyList();
        if (req.denominations() != null && !req.denominations().isEmpty()) {
            closingDenoms = saveDenominations(s.getBusinessId(), s.getId(), SalesConstants.DENOM_COUNT_TYPE_CLOSING, req.denominations());
            BigDecimal denomTotal = closingDenoms.stream()
                    .map(DenominationResponse::total)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP);
            counted = denomTotal;
            s.setCountedClosingCash(counted);
        }

        BigDecimal variance = counted.subtract(expected).setScale(2, RoundingMode.HALF_UP);
        BigDecimal takenOut = null;
        if (req.cashTakenOut() != null) {
            takenOut = req.cashTakenOut().setScale(2, RoundingMode.HALF_UP);
            if (takenOut.compareTo(counted) > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Amount taken out cannot exceed counted cash.");
            }
        }
        s.setCountedClosingCash(counted);
        s.setCashTakenOut(takenOut);
        s.setClosingVariance(variance);
        s.setClosingNotes(blankToNull(req.notes()));
        s.setVarianceReason(blankToNull(req.varianceReason()));
        s.setClosedBy(userId);
        s.setClosedAt(Instant.now());
        s.setStatus(SalesConstants.SHIFT_STATUS_CLOSED);

        if (variance.abs().compareTo(MONEY_TOLERANCE) > 0) {
            s.setCloseJournalEntryId(postVarianceJournal(businessId, s.getBranchId(), s.getId(), variance));
        }
        shiftRepository.save(s);

        // Unfinished till carts for this shift must not linger after close.
        if (voidCarts) {
            posDraftService.cancelPendingForClosedShift(businessId, s, userId);
        }

        // Backfill the ledger for in-flight pre-deploy shifts so the expected
        // denominations at close reconcile to expectedClosingCash.
        cashDrawerLedgerService.ensureLedgerInitialized(s.getId());

        eventPublisher.publishEvent(new zelisline.ub.platform.realtime.RealtimeBridge.ShiftClosedEvent(
                businessId, s.getBranchId(), shiftId, userId, expected, counted, variance));

        cashDrawerSummaryService.upsertForClosedShift(s);

        // Record legacy audit log
        String meta = String.format(
                "{\"counted\":\"%s\",\"expected\":\"%s\",\"variance\":\"%s\",\"cashTakenOut\":\"%s\"}",
                counted, expected, variance, takenOut == null ? "" : takenOut.toPlainString());
        recordAudit(s.getBusinessId(), s.getId(), SalesConstants.AUDIT_SHIFT_CLOSED, userId, meta, null);

        // Record unified audit event
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.CASH_DRAWER, AuditEventTypes.SHIFT_CLOSED, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(s.getBranchId())
                .actor(userId, AuditEventActorType.USER)
                .target("shift", s.getId())
                .targetLabel("Shift " + s.getId().substring(0, 8))
                .shiftId(s.getId())
                .oldState(map("expectedClosingCash", expected.toPlainString(), "status", SalesConstants.SHIFT_STATUS_OPEN))
                .newState(map(
                        "countedClosingCash", counted.toPlainString(),
                        "expectedClosingCash", expected.toPlainString(),
                        "variance", variance.toPlainString(),
                        "cashTakenOut", takenOut == null ? "" : takenOut.toPlainString(),
                        "status", s.getStatus()))
                .source("pos_terminal")
                .build());

        List<DenominationResponse> openingDenoms = shiftDenominationRepository
                .findByShiftIdAndCountTypeOrderByDenominationDesc(s.getId(), SalesConstants.DENOM_COUNT_TYPE_OPENING)
                .stream()
                .map(ShiftService::toDenomDto)
                .toList();

        return toDto(s, branchName, s.getOpenedBy(), openingDenoms, closingDenoms);
    }

    // ========================================================================
    // CLOSE HIDDEN SHIFTS (shifts switched back on)
    // ========================================================================

    static final String AUTO_CLOSE_NOTE = "Closed automatically when shifts were switched back on.";

    /**
     * Closes every hidden shift the system opened while the business had shifts turned off
     * ({@link Shift#isAutoManaged()}). Runs when the owner turns shifts back on, so cashiers
     * meet a clean "open a shift" prompt instead of inheriting a drawer nobody counted.
     *
     * <p>Nobody counted these drawers, so the count is taken to equal the expected cash: no
     * variance and no journal entry. Unfinished till carts on them are cancelled, as on any
     * shift close. Deliberately silent on the realtime / ops-alert bus: a "shift closed" ping
     * per till would be noise for a shift nobody opened.
     *
     * @return how many shifts were closed
     */
    @Transactional
    public int closeAutoManagedShifts(String businessId, String requestedBy) {
        int closed = 0;
        for (Shift candidate : shiftRepository.findByBusinessIdAndStatusAndAutoManagedTrue(
                businessId, SalesConstants.SHIFT_STATUS_OPEN)) {
            Shift s = shiftRepository.findByIdAndBusinessIdForUpdate(candidate.getId(), businessId)
                    .filter(found -> SalesConstants.SHIFT_STATUS_OPEN.equals(found.getStatus()))
                    // A till's hidden shift is closed by the till itself.
                    .filter(found -> !found.isMirrored())
                    .orElse(null);
            if (s == null) {
                continue;
            }
            // A platform-admin edit has no tenant user; the closer is recorded as a real user
            // (the foreign keys need one), so fall back to whoever the hidden shift ran under.
            String userId = requestedBy != null && !requestedBy.isBlank() ? requestedBy : s.getOpenedBy();
            drawoutService.applyUnappliedLiveDrawouts(s);
            BigDecimal expected = s.getExpectedClosingCash().setScale(2, RoundingMode.HALF_UP);
            BigDecimal noVariance = BigDecimal.ZERO.setScale(2);

            s.setCountedClosingCash(expected);
            s.setCashTakenOut(null);
            s.setClosingVariance(noVariance);
            s.setClosingNotes(AUTO_CLOSE_NOTE);
            s.setClosedBy(userId);
            s.setClosedAt(Instant.now());
            s.setStatus(SalesConstants.SHIFT_STATUS_CLOSED);
            shiftRepository.save(s);

            posDraftService.cancelPendingForClosedShift(businessId, s, userId);
            cashDrawerLedgerService.ensureLedgerInitialized(s.getId());
            cashDrawerSummaryService.upsertForClosedShift(s);

            recordAudit(s.getBusinessId(), s.getId(), SalesConstants.AUDIT_SHIFT_CLOSED, userId,
                    "{\"counted\":\"" + expected + "\",\"expected\":\"" + expected
                            + "\",\"variance\":\"" + noVariance + "\",\"autoManaged\":true}",
                    null);
            auditEventPublisher.publish(auditEventBuilder.builder(
                            AuditEventCategory.CASH_DRAWER, AuditEventTypes.SHIFT_CLOSED, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .branchId(s.getBranchId())
                    .actor(userId, AuditEventActorType.USER)
                    .target("shift", s.getId())
                    .targetLabel("Shift " + (s.getId().length() > 8 ? s.getId().substring(0, 8) : s.getId()))
                    .shiftId(s.getId())
                    .oldState(map(
                            "expectedClosingCash", expected.toPlainString(),
                            "status", SalesConstants.SHIFT_STATUS_OPEN))
                    .newState(map(
                            "countedClosingCash", expected.toPlainString(),
                            "expectedClosingCash", expected.toPlainString(),
                            "variance", noVariance.toPlainString(),
                            "autoManaged", true,
                            "status", s.getStatus()))
                    .source("shifts_switched_on")
                    .build());
            closed++;
        }
        return closed;
    }

    // ========================================================================
    // UPDATE OPENING FLOAT (admin / owner)
    // ========================================================================

    /**
     * Corrects opening cash (and optional denominations) on an open shift.
     * Adjusts {@code expectedClosingCash} by the same delta so in-shift sales/drawouts stay valid.
     */
    @Transactional
    public ShiftResponse updateOpening(
            String businessId,
            String shiftId,
            PatchUpdateShiftOpeningRequest req,
            String userId
    ) {
        Shift s = shiftRepository.findByIdAndBusinessIdForUpdate(shiftId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        if (!SalesConstants.SHIFT_STATUS_OPEN.equals(s.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Only open shifts can have their opening float edited.");
        }
        TillShiftGuard.assertNotTillsShift(s);

        BigDecimal oldOpening = s.getOpeningCash().setScale(2, RoundingMode.HALF_UP);
        BigDecimal oldExpected = s.getExpectedClosingCash().setScale(2, RoundingMode.HALF_UP);

        List<DenominationResponse> openingDenoms;
        BigDecimal newOpening;
        if (req.denominations() != null) {
            // Present (even empty) means replace opening denomination rows.
            openingDenoms = saveDenominations(
                    s.getBusinessId(), s.getId(), SalesConstants.DENOM_COUNT_TYPE_OPENING, req.denominations());
            newOpening = openingDenoms.stream()
                    .map(DenominationResponse::total)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP);
        } else if (req.openingCash() != null) {
            newOpening = req.openingCash().setScale(2, RoundingMode.HALF_UP);
            openingDenoms = shiftDenominationRepository
                    .findByShiftIdAndCountTypeOrderByDenominationDesc(
                            s.getId(), SalesConstants.DENOM_COUNT_TYPE_OPENING)
                    .stream()
                    .map(ShiftService::toDenomDto)
                    .toList();
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Provide denominations or openingCash.");
        }

        if (newOpening.compareTo(BigDecimal.ZERO) < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Opening cash cannot be negative.");
        }

        // Keep cash-sale / drawout movement intact: only shift expected by the opening delta.
        BigDecimal delta = newOpening.subtract(oldOpening);
        s.setOpeningCash(newOpening);
        if (delta.compareTo(BigDecimal.ZERO) != 0) {
            s.setExpectedClosingCash(oldExpected.add(delta).setScale(2, RoundingMode.HALF_UP));
        }
        if (req.notes() != null) {
            s.setOpeningNotes(blankToNull(req.notes()));
        }
        shiftRepository.save(s);

        // Keep the per-denomination ledger aligned with the corrected opening.
        cashDrawerLedgerService.recordOpeningAdjustment(
                s.getId(), req.denominations(), delta, userId,
                "{\"oldOpening\":\"" + oldOpening.toPlainString() + "\",\"newOpening\":\"" + newOpening.toPlainString() + "\"}");

        String meta = String.format(
                "{\"oldOpening\":\"%s\",\"newOpening\":\"%s\",\"delta\":\"%s\",\"reason\":\"%s\"}",
                oldOpening.toPlainString(),
                newOpening.toPlainString(),
                delta.toPlainString(),
                escapeJson(req.reason().trim()));
        recordAudit(s.getBusinessId(), s.getId(), SalesConstants.AUDIT_SHIFT_OPENING_UPDATED, userId, meta, null);

        auditEventPublisher.publish(auditEventBuilder.builder(
                        AuditEventCategory.CASH_DRAWER,
                        AuditEventTypes.SHIFT_OPENING_UPDATED,
                        AuditEventSeverity.WARN)
                .businessId(businessId)
                .branchId(s.getBranchId())
                .actor(userId, AuditEventActorType.USER)
                .target("shift", s.getId())
                .targetLabel("Shift " + s.getId().substring(0, 8))
                .shiftId(s.getId())
                .oldState(map(
                        "openingCash", oldOpening.toPlainString(),
                        "expectedClosingCash", oldExpected.toPlainString()))
                .newState(map(
                        "openingCash", newOpening.toPlainString(),
                        "expectedClosingCash", s.getExpectedClosingCash().toPlainString(),
                        "reason", req.reason().trim()))
                .source("dashboard")
                .build());

        String branchName = getBranchName(businessId, s.getBranchId());
        return toDto(s, branchName, userId, openingDenoms, null);
    }

    private static String escapeJson(String raw) {
        StringBuilder out = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    // ========================================================================
    // GET DRAWER BALANCES (per-denomination ledger projection)
    // ========================================================================

    /**
     * Projected per-denomination balances for a shift. Not read-only: the ledger
     * may lazily backfill movements for pre-deploy in-flight shifts.
     */
    @Transactional
    public DrawerBalanceResponse getDrawerBalances(String businessId, String shiftId) {
        Shift s = shiftRepository.findByIdAndBusinessId(shiftId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        return cashDrawerLedgerService.drawerBalances(s);
    }

    // ========================================================================
    // LIST SHIFTS
    // ========================================================================

    @Transactional(readOnly = true)
    public ShiftListResponse listShifts(
            String businessId,
            String branchId,
            String status,
            String openedBy,
            int page,
            int size
    ) {
        PageRequest pageRequest = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "openedAt"));
        Page<Shift> shiftPage;

        if (openedBy != null && !openedBy.isBlank()) {
            if (branchId != null && !branchId.isBlank()) {
                shiftPage = shiftRepository.findByBusinessIdAndOpenedByAndBranchIdOrderByOpenedAtDesc(
                        businessId, openedBy, branchId, pageRequest);
            } else {
                shiftPage = shiftRepository.findByBusinessIdAndOpenedByOrderByOpenedAtDesc(
                        businessId, openedBy, pageRequest);
            }
        } else if (branchId != null && !branchId.isBlank() || status != null && !status.isBlank()) {
            shiftPage = shiftRepository.findByBusinessIdFiltered(
                    businessId,
                    blankToNull(branchId),
                    blankToNull(status),
                    pageRequest);
        } else {
            shiftPage = shiftRepository.findByBusinessIdOrderByOpenedAtDesc(businessId, pageRequest);
        }

        // Cache branch and user names
        Map<String, String> branchNames = new HashMap<>();
        Map<String, String> userNames = new HashMap<>();

        Map<String, SaleRepository.ShiftTakings> takings = takingsByShift(
                businessId, shiftPage.getContent().stream().map(Shift::getId).toList());

        List<ShiftListItemResponse> items = shiftPage.getContent().stream()
                .map(s -> toListItem(s, branchNames, userNames, takings.get(s.getId())))
                .toList();

        return new ShiftListResponse(
                items,
                (int) shiftPage.getTotalElements(),
                page,
                size,
                shiftPage.hasNext()
        );
    }

    // ========================================================================
    // GET SHIFT DETAIL
    // ========================================================================

    @Transactional(readOnly = true)
    public ShiftDetailResponse getShiftDetail(String businessId, String shiftId) {
        Shift s = shiftRepository.findByIdAndBusinessId(shiftId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));

        String branchName = getBranchName(businessId, s.getBranchId());
        String openedByName = getUserName(businessId, s.getOpenedBy());
        String closedByName = s.getClosedBy() != null ? getUserName(businessId, s.getClosedBy()) : null;
        String reconciledByName = s.getReconciledBy() != null ? getUserName(businessId, s.getReconciledBy()) : null;
        SaleRepository.ShiftTakings takings = takingsByShift(businessId, List.of(s.getId())).get(s.getId());

        List<DenominationResponse> openingDenoms = shiftDenominationRepository
                .findByShiftIdAndCountTypeOrderByDenominationDesc(s.getId(), SalesConstants.DENOM_COUNT_TYPE_OPENING)
                .stream()
                .map(ShiftService::toDenomDto)
                .toList();

        List<DenominationResponse> closingDenoms = shiftDenominationRepository
                .findByShiftIdAndCountTypeOrderByDenominationDesc(s.getId(), SalesConstants.DENOM_COUNT_TYPE_CLOSING)
                .stream()
                .map(ShiftService::toDenomDto)
                .toList();

        List<ShiftExpenseResponse> expenses = shiftExpenseRepository
                .findByShiftIdOrderByCreatedAtDesc(s.getId())
                .stream()
                .map(e -> {
                    String authName = e.getAuthorisedBy() != null
                            ? getUserName(businessId, e.getAuthorisedBy()) : null;
                    return new ShiftExpenseResponse(
                            e.getId(), e.getType(), e.getAmount(),
                            e.getDescription(), e.getAuthorisedBy(), authName, e.getCreatedAt());
                })
                .toList();

        List<ShiftAuditEntryResponse> auditLog = shiftAuditLogRepository
                .findByShiftIdOrderByCreatedAtAsc(s.getId())
                .stream()
                .map(a -> {
                    String performerName = a.getPerformedBy() != null
                            ? getUserName(businessId, a.getPerformedBy()) : null;
                    return new ShiftAuditEntryResponse(
                            a.getId(), a.getEventType(), a.getPerformedBy(),
                            performerName, a.getMetadata(), a.getIpAddress(), a.getCreatedAt());
                })
                .toList();

        return new ShiftDetailResponse(
                s.getId(), s.getBranchId(), branchName, s.getStatus(),
                s.getOpeningCash(), s.getExpectedClosingCash(),
                s.getCountedClosingCash(), s.getClosingVariance(),
                s.getOpeningNotes(), s.getClosingNotes(), s.getVarianceReason(),
                s.getOpenedBy(), openedByName,
                s.getClosedBy(), closedByName,
                reconciledByName,
                s.getOpenedAt(), s.getClosedAt(), s.getReconciledAt(),
                s.isBlindClosing(),
                openingDenoms, closingDenoms,
                Collections.emptyList(), // sales summary - would be queried from transactions
                expenses, auditLog,
                s.getCashTakenOut(),
                saleCount(takings),
                takingsTotal(takings),
                s.isMirrored()
        );
    }

    // ========================================================================
    // DENOMINATION HELPERS
    // ========================================================================

    /**
     * Determines whether a denomination is a NOTE or COIN based on KES currency.
     */
    public static String determineDenominationType(int denomination) {
        return switch (denomination) {
            case 1000, 500, 200, 100, 50 -> SalesConstants.DENOM_TYPE_NOTE;
            case 40, 20, 10, 5, 1 -> SalesConstants.DENOM_TYPE_COIN;
            default -> SalesConstants.DENOM_TYPE_COIN;
        };
    }

    private List<DenominationResponse> saveDenominations(
            String businessId, String shiftId, String countType, List<DenominationEntry> entries) {
        // Delete any existing entries for this count type
        shiftDenominationRepository.deleteByShiftIdAndCountType(shiftId, countType);

        List<ShiftDenomination> entities = new ArrayList<>();
        for (DenominationEntry entry : entries) {
            if (entry.quantity() <= 0) {
                continue; // skip zero-quantity entries
            }
            BigDecimal denomValue = BigDecimal.valueOf(entry.denomination());
            BigDecimal total = denomValue.multiply(BigDecimal.valueOf(entry.quantity()))
                    .setScale(2, RoundingMode.HALF_UP);
            String denomType = entry.denominationType() != null
                    ? entry.denominationType()
                    : determineDenominationType(entry.denomination());

            ShiftDenomination sd = new ShiftDenomination();
            sd.setBusinessId(businessId);
            sd.setShiftId(shiftId);
            sd.setCountType(countType);
            sd.setDenomination(entry.denomination());
            sd.setDenominationType(denomType);
            sd.setQuantity(entry.quantity());
            sd.setTotal(total);
            entities.add(sd);
        }
        shiftDenominationRepository.saveAll(entities);

        return entities.stream()
                .map(ShiftService::toDenomDto)
                .toList();
    }

    // ========================================================================
    // AUDIT LOGGING
    // ========================================================================

    void recordAudit(String businessId, String shiftId, String eventType, String performedBy,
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

    // ========================================================================
    // LEDGER POSTING
    // ========================================================================

    private String postVarianceJournal(String businessId, String branchId, String shiftId, BigDecimal variance) {
        BigDecimal amt = variance.abs().setScale(2, RoundingMode.HALF_UP);
        JournalEntry entry = new JournalEntry();
        entry.setBusinessId(businessId);
        entry.setBranchId(branchId);
        entry.setEntryDate(LocalDate.now(ZoneOffset.UTC));
        entry.setSourceType(SalesConstants.JOURNAL_SOURCE_SHIFT_CLOSE);
        entry.setSourceId(shiftId);
        entry.setMemo("Shift close variance " + shiftId);
        if (variance.signum() < 0) {
            entry.debit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.CASH_OVER_SHORT), amt);
            entry.credit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.OPERATING_CASH), amt);
        } else {
            entry.debit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.OPERATING_CASH), amt);
            entry.credit(ledgerAccountResolver.resolveId(businessId, LedgerAccountCodes.CASH_OVER_SHORT), amt);
        }
        return ledgerPostingPort.post(entry);
    }

    // ========================================================================
    // LOOKUP HELPERS
    // ========================================================================

    private Branch requireBranch(String businessId, String branchId) {
        return branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));
    }

    private String getBranchName(String businessId, String branchId) {
        return branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(branchId, businessId)
                .map(Branch::getName)
                .orElse("Unknown Branch");
    }

    private String getUserName(String businessId, String userId) {
        return userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId)
                .map(User::getName)
                .orElse("Unknown User");
    }

    // ========================================================================
    // DTO CONVERSION
    // ========================================================================

    /**
     * Cashiers may close the drawer bound to this register — the same open shift
     * {@code GET /shifts/current} would return for their till header. That includes
     * a colleague's shift on this device, and the legacy shared-branch drawer.
     * They may not close a different till. Managers and admins may close any shift.
     */
    /**
     * A bill is an unpaid sale on the till that sent it. Closing that till would hide
     * goods that left without money. Another till's bills do not hold this drawer.
     * The owner may close anyway; the bills stay out.
     */
    private void assertRemoteBillsSettled(Shift s, String userId) {
        if (isOwner(s.getBusinessId(), userId)) {
            return;
        }
        String tillKey = s.getTillDeviceKey();
        if (tillKey != null && tillKey.isBlank()) {
            tillKey = null;
        }
        long open = groceryInvoiceRepository.countOpenRemoteBillsForTill(
                s.getBusinessId(), s.getBranchId(), tillKey, OPEN_REMOTE_BILL_STATUSES);
        if (open <= 0) {
            return;
        }
        String noun = open == 1 ? "1 bill on this till is" : open + " bills on this till are";
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                noun + " still out. Mark each one cash, M-Pesa, or returned before closing.");
    }

    private void assertCanCloseShift(
            Shift s,
            String userId,
            String roleId,
            String tillDeviceHeader
    ) {
        if (userId != null && userId.equals(s.getOpenedBy())) {
            return;
        }
        if (!branchResolutionService.isBranchLockedRole(roleId)) {
            return;
        }
        boolean thisRegister = openShiftResolver
                .findOpen(s.getBusinessId(), s.getBranchId(), tillDeviceHeader)
                .map(found -> found.getId().equals(s.getId()))
                .orElse(false);
        if (thisRegister) {
            return;
        }
        throw new ResponseStatusException(
                HttpStatus.FORBIDDEN,
                "Only the cashier on this register can close this shift. Ask a manager to close it.");
    }

    /** The caller's role, not the user who opened the shift. */
    private boolean isOwnerOrAdmin(String roleId) {
        if (roleId == null || roleId.isBlank()) {
            return false;
        }
        return roleRepository.findByIdAndDeletedAtIsNull(roleId)
                .map(Role::getRoleKey)
                .map(key -> {
                    String normalized = key.trim().toLowerCase();
                    return "owner".equals(normalized) || "admin".equals(normalized);
                })
                .orElse(false);
    }

    private boolean isOwner(String businessId, String userId) {
        if (userId == null || userId.isBlank()) {
            return false;
        }
        return userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId)
                .map(User::getRoleId)
                .flatMap(roleRepository::findByIdAndDeletedAtIsNull)
                .map(Role::getRoleKey)
                .map("owner"::equals)
                .orElse(false);
    }

    String resolveTillLabel(Shift s) {
        String key = s.getTillDeviceKey();
        if (key == null || key.isBlank()) {
            return null;
        }
        return tillDeviceRepository
                .findByBusinessIdAndBranchIdAndDeviceKey(s.getBusinessId(), s.getBranchId(), key)
                .map(t -> t.getLabel())
                .filter(lab -> lab != null && !lab.isBlank() && !isRawTillDeviceId(lab)
                        && !lab.equalsIgnoreCase(key))
                .orElseGet(() -> shortTillName(key));
    }

    /** Device UUIDs are not till names — they crowd cashier chrome. */
    static boolean isRawTillDeviceId(String value) {
        if (value == null) {
            return false;
        }
        String t = value.trim();
        return t.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || t.matches("(?i)[0-9a-f]{32}");
    }

    static String shortTillName(String deviceKey) {
        String compact = deviceKey.replace("-", "");
        String shortId = compact.length() > 8 ? compact.substring(0, 8) : compact;
        return "Till " + shortId;
    }

    private ShiftResponse toDto(Shift s, String branchName, String currentUserId,
                                 List<DenominationResponse> openingDenoms,
                                 List<DenominationResponse> closingDenoms) {
        String openedByName = s.getOpenedBy().equals(currentUserId)
                ? "You" : getUserName(s.getBusinessId(), s.getOpenedBy());
        String closedByName = s.getClosedBy() != null
                ? (s.getClosedBy().equals(currentUserId) ? "You" : getUserName(s.getBusinessId(), s.getClosedBy()))
                : null;

        return new ShiftResponse(
                s.getId(), s.getBranchId(), branchName, s.getStatus(),
                s.getOpeningCash(), s.getExpectedClosingCash(),
                s.getCountedClosingCash(), s.getClosingVariance(),
                s.getOpeningNotes(), s.getClosingNotes(), s.getVarianceReason(),
                s.getOpenedBy(), openedByName,
                s.getClosedBy(), closedByName,
                s.getOpenedAt(), s.getClosedAt(),
                s.getCloseJournalEntryId(),
                s.getTillDeviceKey(),
                resolveTillLabel(s),
                openingDenoms, closingDenoms,
                s.getCashTakenOut(),
                s.isMirrored()
        );
    }

    /** Sale statuses that took money in a shift; a fully refunded sale nets to zero. */
    private static final List<String> TAKINGS_SALE_STATUSES = List.of(
            SalesConstants.SALE_STATUS_COMPLETED, SalesConstants.SALE_STATUS_REFUNDED);

    /** Takings for the given shifts of one business, keyed by shift id. Shifts with no sales are absent. */
    private Map<String, SaleRepository.ShiftTakings> takingsByShift(String businessId, List<String> shiftIds) {
        if (shiftIds.isEmpty()) {
            return Map.of();
        }
        return saleRepository.sumTakingsByShift(businessId, shiftIds, TAKINGS_SALE_STATUSES).stream()
                .collect(Collectors.toMap(SaleRepository.ShiftTakings::getShiftId, row -> row));
    }

    private static int saleCount(SaleRepository.ShiftTakings takings) {
        return takings == null ? 0 : (int) Math.min(Integer.MAX_VALUE, takings.getSaleCount());
    }

    private static BigDecimal takingsTotal(SaleRepository.ShiftTakings takings) {
        BigDecimal total = takings == null ? null : takings.getTakings();
        return (total == null ? BigDecimal.ZERO : total).setScale(2, RoundingMode.HALF_UP);
    }

    private ShiftListItemResponse toListItem(Shift s, Map<String, String> branchNames,
                                              Map<String, String> userNames,
                                              SaleRepository.ShiftTakings takings) {
        String branchName = branchNames.computeIfAbsent(s.getBranchId(),
                k -> getBranchName(s.getBusinessId(), s.getBranchId()));
        String cashierName = userNames.computeIfAbsent(s.getOpenedBy(),
                k -> getUserName(s.getBusinessId(), s.getOpenedBy()));

        return new ShiftListItemResponse(
                s.getId(), s.getBranchId(), branchName, s.getStatus(),
                cashierName, s.getOpenedBy(),
                s.getOpenedAt(), s.getClosedAt(),
                s.getOpeningCash(), s.getCountedClosingCash(),
                s.getExpectedClosingCash(), s.getClosingVariance(),
                saleCount(takings), takingsTotal(takings),
                resolveTillLabel(s), null,
                s.getCashTakenOut(),
                s.isAutoManaged(),
                s.isMirrored()
        );
    }

    private static DenominationResponse toDenomDto(ShiftDenomination sd) {
        return new DenominationResponse(
                sd.getId(), sd.getCountType(), sd.getDenomination(),
                sd.getDenominationType(), sd.getQuantity(), sd.getTotal());
    }

    private static String blankToNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
