package zelisline.ub.posdraft.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.context.ApplicationEventPublisher;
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
import zelisline.ub.catalog.application.ProductDisplayName;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.platform.realtime.RealtimeBridge;
import zelisline.ub.platform.realtime.RealtimeBridge.PosDraftCancelledEvent;
import zelisline.ub.platform.realtime.RealtimeBridge.PosDraftCompletedEvent;
import zelisline.ub.platform.realtime.RealtimeBridge.PosDraftCreatedEvent;
import zelisline.ub.platform.realtime.RealtimeBridge.PosDraftUpdatedEvent;

import zelisline.ub.posdraft.PosDraftConstants;
import zelisline.ub.posdraft.api.dto.CancelPosDraftRequest;
import zelisline.ub.posdraft.api.dto.CompletePosDraftRequest;
import zelisline.ub.posdraft.api.dto.CompletePosDraftResponse;
import zelisline.ub.posdraft.api.dto.CreatePosDraftRequest;
import zelisline.ub.posdraft.api.dto.PatchPosDraftLinesRequest;
import zelisline.ub.posdraft.api.dto.PosDraftLineInput;
import zelisline.ub.posdraft.api.dto.PosDraftLineResponse;
import zelisline.ub.posdraft.api.dto.PosDraftListResponse;
import zelisline.ub.posdraft.api.dto.PosDraftResponse;
import zelisline.ub.posdraft.api.dto.PosDraftAuditEntryResponse;
import zelisline.ub.posdraft.api.dto.PosDraftSummaryResponse;
import zelisline.ub.posdraft.api.dto.PutPosDraftLineRequest;
import zelisline.ub.posdraft.domain.PosDraft;
import zelisline.ub.posdraft.domain.PosDraftAuditLog;
import zelisline.ub.posdraft.domain.PosDraftLine;
import zelisline.ub.posdraft.infrastructure.BranchPosSequenceAllocator;
import zelisline.ub.posdraft.repository.PosDraftAuditLogRepository;
import zelisline.ub.posdraft.repository.PosDraftLineRepository;
import zelisline.ub.posdraft.repository.PosDraftRepository;
import zelisline.ub.sales.api.dto.PostSaleLineRequest;
import zelisline.ub.sales.api.dto.PostSaleRequest;
import zelisline.ub.sales.api.dto.SaleResponse;
import zelisline.ub.sales.application.AutoShiftService;
import zelisline.ub.sales.application.OpenShiftResolver;
import zelisline.ub.sales.application.SaleCreationOutcome;
import zelisline.ub.sales.application.SaleActorNameService;
import zelisline.ub.sales.application.SaleService;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.tenancy.application.FeatureFlagService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

@Service
@RequiredArgsConstructor
public class PosDraftService {

    private final PosDraftRepository draftRepository;
    private final PosDraftLineRepository lineRepository;
    private final PosDraftAuditLogRepository auditLogRepository;
    private final BranchPosSequenceAllocator sequenceAllocator;
    private final ItemRepository itemRepository;
    private final BranchRepository branchRepository;
    private final BusinessRepository businessRepository;
    private final SaleActorNameService saleActorNameService;
    private final FeatureFlagService featureFlagService;
    private final SaleService saleService;
    private final OpenShiftResolver openShiftResolver;
    private final AutoShiftService autoShiftService;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;

    @Transactional
    public PosDraftResponse createDraft(
            String businessId,
            CreatePosDraftRequest request,
            String userId,
            String tillDeviceKey
    ) {
        requireFeatureEnabled(businessId);

        String clientDraftId = normalizeClientDraftId(request.clientDraftId());
        var existing = draftRepository.findByBusinessIdAndClientDraftId(businessId, clientDraftId);
        if (existing.isPresent() && !PosDraftConstants.isCart(existing.get().getDraftKind())) {
            // That id belongs to a service ticket or a restaurant order, which is not a held cart.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That draft id is already used");
        }
        if (existing.isPresent()) {
            PosDraft draft = existing.get();
            if (!draft.getBranchId().equals(request.branchId().trim())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Draft belongs to a different branch");
            }
            // Completed/cancelled drafts must not be reused — cashier may still
            // hold the old clientDraftId after a finished sale (local mirror).
            if (draft.isPending()) {
                attachOpenShiftIfMissing(draft, businessId, tillDeviceKey);
                return toResponse(draft, loadActiveLines(draft.getId()));
            }
            clientDraftId = java.util.UUID.randomUUID().toString();
        }

        branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(request.branchId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Branch not found"));

        String currency = resolveCurrency(businessId);
        long ticketNumber = sequenceAllocator.allocateTicketNumber(request.branchId().trim());

        PosDraft draft = new PosDraft();
        draft.setBusinessId(businessId);
        draft.setBranchId(request.branchId().trim());
        draft.setTicketNumber(ticketNumber);
        draft.setStatus(PosDraftConstants.STATUS_PENDING);
        draft.setCreatedBy(userId);
        draft.setClientDraftId(clientDraftId);
        draft.setCurrency(currency);
        String openShiftId = openShiftResolver
                .findOpen(businessId, draft.getBranchId(), tillDeviceKey)
                .map(zelisline.ub.sales.domain.Shift::getId)
                .orElse(null);
        draft.setShiftId(openShiftId);
        draft = draftRepository.save(draft);

        List<PosDraftLine> lines = applyLineInputs(draft, request.lines(), businessId);
        lineRepository.saveAll(lines);
        recomputeTotals(draft, lines);
        draft = draftRepository.save(draft);

        writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_CREATE_DRAFT, null, null, null);
        for (PosDraftLine line : lines) {
            if (!line.isDeleted()) {
                writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_ADD_LINE, line.getId(), null, lineSummary(line));
            }
        }

        publishDraftCreated(draft);
        return toResponse(draft, activeLines(lines));
    }

    /** Back-compat overload when the till header is unavailable. */
    @Transactional
    public PosDraftResponse createDraft(String businessId, CreatePosDraftRequest request, String userId) {
        return createDraft(businessId, request, userId, null);
    }

    private void publishDraftCreated(PosDraft draft) {
        String cashierName = saleActorNameService.resolveSoldByName(
                draft.getBusinessId(), draft.getCreatedBy());
        int lineCount = lineRepository.countByDraftIdAndDeletedFalse(draft.getId());
        eventPublisher.publishEvent(new PosDraftCreatedEvent(
                draft.getBusinessId(), draft.getBranchId(), draft.getId(),
                draft.getTicketNumber(), draft.getCreatedBy(), cashierName,
                lineCount, draft.getGrandTotal(), draft.getUpdatedAt(),
                draft.getVersion()));
    }

    private void publishDraftUpdated(PosDraft draft) {
        String cashierName = saleActorNameService.resolveSoldByName(
                draft.getBusinessId(), draft.getCreatedBy());
        int lineCount = lineRepository.countByDraftIdAndDeletedFalse(draft.getId());
        eventPublisher.publishEvent(new PosDraftUpdatedEvent(
                draft.getBusinessId(), draft.getBranchId(), draft.getId(),
                draft.getTicketNumber(), draft.getCreatedBy(), cashierName,
                lineCount, draft.getGrandTotal(), draft.getUpdatedAt(),
                draft.getVersion()));
    }

    private void publishDraftCompleted(PosDraft draft) {
        eventPublisher.publishEvent(new PosDraftCompletedEvent(
                draft.getBusinessId(), draft.getBranchId(), draft.getId(),
                draft.getTicketNumber(),
                draft.getSaleId() != null ? draft.getSaleId() : ""));
    }

    private void publishDraftCancelled(PosDraft draft) {
        eventPublisher.publishEvent(new PosDraftCancelledEvent(
                draft.getBusinessId(), draft.getBranchId(), draft.getId(),
                draft.getTicketNumber()));
    }

    @Transactional(readOnly = true)
    public PosDraftResponse getDraft(String businessId, String draftId, boolean includeDeleted) {
        // Ungated — admins/cashiers must still see existing drafts when feature is OFF.
        PosDraft draft = loadDraftOrThrow(businessId, draftId);
        List<PosDraftLine> lines = includeDeleted
                ? lineRepository.findByDraftIdOrderByLineIndexAsc(draftId)
                : loadActiveLines(draftId);
        return toResponse(draft, lines);
    }

    @Transactional(readOnly = true)
    public PosDraftListResponse listDrafts(
            String businessId,
            String branchId,
            String status,
            String createdBy,
            Integer hoursBack
    ) {
        // Ungated — admins must still see existing drafts when feature is OFF.
        String resolvedStatus = status == null || status.isBlank()
                ? PosDraftConstants.STATUS_PENDING
                : status.trim();
        int hours = hoursBack == null || hoursBack <= 0
                ? PosDraftConstants.DEFAULT_LIST_HOURS
                : hoursBack;
        Instant since = Instant.now().minus(hours, ChronoUnit.HOURS);

        List<PosDraft> drafts;
        if (createdBy != null && !createdBy.isBlank()) {
            drafts = draftRepository.findRecentByBranchStatusAndCreator(
                    businessId, branchId, resolvedStatus, createdBy.trim(), since);
        } else {
            drafts = draftRepository.findRecentByBranchAndStatus(
                    businessId, branchId, resolvedStatus, since);
        }

        List<PosDraftSummaryResponse> summaries = drafts.stream()
                .map(d -> toSummary(d, lineRepository.countByDraftIdAndDeletedFalse(d.getId())))
                .toList();
        return new PosDraftListResponse(summaries);
    }

    @Transactional
    public PosDraftResponse patchLines(
            String businessId,
            String draftId,
            PatchPosDraftLinesRequest request,
            String userId,
            String tillDeviceKey
    ) {
        // Ungated — allow editing existing drafts even when feature is OFF.
        PosDraft draft = loadPendingDraftForUpdate(businessId, draftId, request.expectedVersion());
        attachOpenShiftIfMissing(draft, businessId, tillDeviceKey);
        List<PosDraftLine> existing = new ArrayList<>(lineRepository.findByDraftIdOrderByLineIndexAsc(draftId));

        for (PosDraftLineInput input : request.lines()) {
            upsertLineInput(draft, existing, input, businessId, userId);
        }

        lineRepository.saveAll(existing);
        recomputeTotals(draft, existing);
        draft = draftRepository.save(draft);
        publishDraftUpdated(draft);
        return toResponse(draft, activeLines(existing));
    }

    @Transactional
    public PosDraftResponse patchLines(
            String businessId,
            String draftId,
            PatchPosDraftLinesRequest request,
            String userId
    ) {
        return patchLines(businessId, draftId, request, userId, null);
    }

    @Transactional
    public PosDraftResponse putLine(
            String businessId,
            String draftId,
            String lineId,
            PutPosDraftLineRequest request,
            String userId
    ) {
        // Ungated — allow editing existing drafts even when feature is OFF.
        PosDraft draft = loadPendingDraftForUpdate(businessId, draftId, request.expectedVersion());
        List<PosDraftLine> existing = new ArrayList<>(lineRepository.findByDraftIdOrderByLineIndexAsc(draftId));

        PosDraftLine line = existing.stream()
                .filter(l -> l.getId().equals(lineId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Line not found"));

        String oldSummary = lineSummary(line);
        applyQuantityAndPrice(line, request.quantity(), request.unitPrice(), request.discountAmount());
        if (shouldDeleteLine(line)) {
            line.setDeleted(true);
            writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_REMOVE_LINE, line.getId(), oldSummary, null);
        } else {
            writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_UPDATE_LINE, line.getId(), oldSummary, lineSummary(line));
        }

        lineRepository.saveAll(existing);
        recomputeTotals(draft, existing);
        draft = draftRepository.save(draft);
        publishDraftUpdated(draft);
        return toResponse(draft, activeLines(existing));
    }

    @Transactional
    public PosDraftResponse deleteLine(
            String businessId,
            String draftId,
            String lineId,
            Long expectedVersion,
            String userId
    ) {
        // Ungated — allow editing existing drafts even when feature is OFF.
        PosDraft draft = loadPendingDraftForUpdate(businessId, draftId, expectedVersion);
        List<PosDraftLine> existing = new ArrayList<>(lineRepository.findByDraftIdOrderByLineIndexAsc(draftId));

        PosDraftLine line = existing.stream()
                .filter(l -> l.getId().equals(lineId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Line not found"));

        String oldSummary = lineSummary(line);
        line.setDeleted(true);
        writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_REMOVE_LINE, line.getId(), oldSummary, null);

        lineRepository.saveAll(existing);
        recomputeTotals(draft, existing);
        draft = draftRepository.save(draft);
        publishDraftUpdated(draft);
        return toResponse(draft, activeLines(existing));
    }

    @Transactional
    public CompletePosDraftResponse completeDraft(
            String businessId,
            String draftId,
            CompletePosDraftRequest request,
            String idempotencyKey,
            String userId,
            String roleId
    ) {
        return completeDraft(businessId, draftId, request, idempotencyKey, userId, roleId, null);
    }

    @Transactional
    public CompletePosDraftResponse completeDraft(
            String businessId,
            String draftId,
            CompletePosDraftRequest request,
            String idempotencyKey,
            String userId,
            String roleId,
            String tillDeviceKey
    ) {
        // Ungated — allow completing existing drafts even when feature is OFF.
        PosDraft draft = loadDraftOrThrow(businessId, draftId);

        if (PosDraftConstants.STATUS_COMPLETED.equals(draft.getStatus())) {
            if (draft.getSaleId() == null || draft.getSaleId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Draft completed without sale link");
            }
            SaleResponse sale = saleService.requireSale(businessId, draft.getSaleId());
            return new CompletePosDraftResponse(
                    draft.getId(),
                    draft.getTicketNumber(),
                    draft.getStatus(),
                    draft.getSaleId(),
                    sale,
                    false
            );
        }

        if (PosDraftConstants.STATUS_CANCELLED.equals(draft.getStatus())) {
            throw new ResponseStatusException(HttpStatus.LOCKED, "Draft is cancelled");
        }

        assertVersion(draft, request.expectedVersion());

        List<PosDraftLine> activeLines = loadActiveLines(draftId);
        List<PostSaleLineRequest> extraLines = request.additionalLines() == null
                ? List.of()
                : request.additionalLines();
        for (PostSaleLineRequest extra : extraLines) {
            if (!extra.isAirtime()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Only airtime can be added when completing a sale");
            }
        }
        if (activeLines.isEmpty() && extraLines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Draft has no lines");
        }
        if (draft.getGrandTotal().signum() <= 0 && extraLines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Draft total must be positive");
        }

        // Shifts turned off: open (or reuse) the hidden shift instead of asking for one.
        // (`draft` is reassigned further down, so the lambdas capture the branch id instead.)
        String shiftBranchId = draft.getBranchId();
        Shift shift = openShiftResolver
                .findOpen(businessId, shiftBranchId, tillDeviceKey)
                .or(() -> autoShiftService.openIfShiftsDisabled(
                        businessId, shiftBranchId, tillDeviceKey, userId))
                .orElseThrow(() -> openShiftResolver.noOpenShift(
                        businessId, shiftBranchId, tillDeviceKey, "No open shift"));

        List<PostSaleLineRequest> saleLines = new ArrayList<>();
        for (PosDraftLine line : activeLines) {
            saleLines.add(PostSaleLineRequest.catalogItem(
                    line.getItemId(),
                    line.getQuantity(),
                    line.getUnitPrice()
            ));
        }
        saleLines.addAll(extraLines);

        String customerId = blankToNull(request.customerId());
        if (customerId == null) {
            customerId = blankToNull(draft.getCustomerId());
        }
        PostSaleRequest saleRequest = new PostSaleRequest(
                draft.getBranchId(),
                saleLines,
                request.payments(),
                request.clientSoldAt(),
                customerId,
                null,
                null,
                null,
                request.dispensing()
        );

        SaleCreationOutcome outcome = saleService.createSale(
                businessId,
                idempotencyKey,
                saleRequest,
                userId,
                roleId,
                tillDeviceKey
        );

        draft.setStatus(PosDraftConstants.STATUS_COMPLETED);
        draft.setSaleId(outcome.response().id());
        draft.setShiftId(shift.getId());
        draft.setCompletedAt(Instant.now());
        if (customerId != null) {
            draft.setCustomerId(customerId);
        }
        draft = draftRepository.save(draft);

        writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_COMPLETE, null, null,
                "{\"saleId\":\"" + outcome.response().id() + "\"}");
        publishDraftCompleted(draft);

        return new CompletePosDraftResponse(
                draft.getId(),
                draft.getTicketNumber(),
                draft.getStatus(),
                outcome.response().id(),
                outcome.response(),
                outcome.createdNew()
        );
    }

    @Transactional
    public PosDraftResponse cancelDraft(
            String businessId,
            String draftId,
            CancelPosDraftRequest request,
            String userId
    ) {
        // Ungated — allow cancelling existing drafts even when feature is OFF.
        PosDraft draft = loadDraftOrThrow(businessId, draftId);
        if (!draft.isPending()) {
            throw new ResponseStatusException(HttpStatus.LOCKED, "Draft is not pending");
        }
        draft.setStatus(PosDraftConstants.STATUS_CANCELLED);
        draft.setCancelledBy(userId);
        draft.setCancelledAt(Instant.now());
        if (request != null && request.reason() != null && !request.reason().isBlank()) {
            draft.setCancelledReason(request.reason().trim());
        }
        draft = draftRepository.save(draft);
        writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_CANCEL, null, null, null);
        List<PosDraftLine> lines = loadActiveLines(draftId);
        publishClearedToDiary(draft, lines, userId, request != null && Boolean.TRUE.equals(request.clearAll()));
        publishDraftCancelled(draft);
        return toResponse(draft, lines);
    }

    /**
     * A cashier abandoning an unpaid cart is a classic till leak, so it goes to
     * the tenant diary (unified audit log) as well as the per-draft audit trail.
     * An empty cart is not worth a row. The draft-level trail stays authoritative
     * for line-by-line edits; the diary row carries only the shape of what was
     * dropped: line count, units and value.
     */
    private void publishClearedToDiary(PosDraft draft, List<PosDraftLine> lines, String userId, boolean clearAll) {
        if (lines.isEmpty()) {
            return;
        }
        BigDecimal units = BigDecimal.ZERO;
        BigDecimal value = BigDecimal.ZERO;
        for (PosDraftLine line : lines) {
            if (line.getQuantity() != null) {
                units = units.add(line.getQuantity());
            }
            if (line.getLineTotal() != null) {
                value = value.add(line.getLineTotal());
            }
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("lineCount", lines.size());
        metadata.put("units", units.stripTrailingZeros().toPlainString());
        metadata.put("value", value.setScale(2, RoundingMode.HALF_UP).toPlainString());
        metadata.put("currency", draft.getCurrency());
        metadata.put("ticketNumber", draft.getTicketNumber());
        metadata.put("clearAll", clearAll);
        auditEventPublisher.publish(auditEventBuilder.builder(
                        AuditEventCategory.SALES,
                        clearAll ? AuditEventTypes.POS_SALES_CLEARED_ALL : AuditEventTypes.POS_SALE_CLEARED,
                        AuditEventSeverity.INFO)
                .businessId(draft.getBusinessId())
                .branchId(draft.getBranchId())
                .actor(userId, AuditEventActorType.USER)
                .actorName(saleActorNameService.resolveSoldByName(draft.getBusinessId(), userId))
                .target("pos_draft", draft.getId())
                .targetLabel("Ticket " + draft.getTicketNumber())
                .shiftId(draft.getShiftId())
                .source("pos_terminal")
                .reason(draft.getCancelledReason())
                .metadata(metadata)
                .build());
    }

    /**
     * Voids every unfinished POS draft tied to a shift when that shift closes.
     * Tagged drafts ({@code shift_id}) are always cancelled. Untagged legacy
     * drafts at the same branch updated during the shift are cancelled too —
     * scoped to the opener when the shift is till-specific so another till's
     * carts are left alone.
     *
     * @return number of drafts cancelled
     */
    /**
     * A till handed from one cashier to another: carts still being rung up on the outgoing shift
     * move to the incoming one instead of being voided at its close. Only shift-tagged carts.
     *
     * @return number of carts moved
     */
    @Transactional
    public int moveCartsToShift(String businessId, String fromShiftId, String toShiftId) {
        int moved = 0;
        for (PosDraft draft : draftRepository.findByBusinessIdAndShiftIdAndStatus(
                businessId, fromShiftId, PosDraftConstants.STATUS_PENDING)) {
            if (!PosDraftConstants.isCart(draft.getDraftKind())) {
                continue;
            }
            draft.setShiftId(toShiftId);
            moved++;
        }
        return moved;
    }

    @Transactional
    public int cancelPendingForClosedShift(String businessId, Shift shift, String closedByUserId) {
        if (shift == null || shift.getId() == null || shift.getId().isBlank()) {
            return 0;
        }
        Instant openedAt = shift.getOpenedAt() != null ? shift.getOpenedAt() : Instant.EPOCH;
        String reason = "Voided automatically when shift closed";

        java.util.LinkedHashMap<String, PosDraft> byId = new java.util.LinkedHashMap<>();
        for (PosDraft draft : draftRepository.findByBusinessIdAndShiftIdAndStatus(
                businessId, shift.getId(), PosDraftConstants.STATUS_PENDING)) {
            byId.put(draft.getId(), draft);
        }
        // Walk-in service tickets share this table. A customer in the chair or waiting to pay
        // must not have their ticket voided because a cashier handed over the till.
        // The same holds for a restaurant order with a table still eating (ADR 0020): only carts go.
        byId.values().removeIf(d -> !PosDraftConstants.isCart(d.getDraftKind()));

        // Till-scoped shifts: only the opener's untagged drafts.
        // Shared branch shifts: every untagged pending draft at the branch.
        String createdByFilter = shift.getTillDeviceKey() != null && !shift.getTillDeviceKey().isBlank()
                ? shift.getOpenedBy()
                : null;
        for (PosDraft draft : draftRepository.findUntaggedPendingForShiftClose(
                businessId,
                shift.getBranchId(),
                PosDraftConstants.STATUS_PENDING,
                openedAt,
                createdByFilter)) {
            if (!PosDraftConstants.isCart(draft.getDraftKind())) {
                continue;
            }
            byId.putIfAbsent(draft.getId(), draft);
        }

        Instant now = Instant.now();
        int cancelled = 0;
        for (PosDraft draft : byId.values()) {
            if (!draft.isPending()) {
                continue;
            }
            draft.setStatus(PosDraftConstants.STATUS_CANCELLED);
            draft.setCancelledBy(closedByUserId);
            draft.setCancelledAt(now);
            draft.setCancelledReason(reason);
            if (draft.getShiftId() == null || draft.getShiftId().isBlank()) {
                draft.setShiftId(shift.getId());
            }
            draftRepository.save(draft);
            writeAudit(
                    businessId,
                    draft.getId(),
                    closedByUserId,
                    PosDraftConstants.AUDIT_CANCEL_SHIFT_CLOSE,
                    null,
                    null,
                    "{\"shiftId\":\"" + shift.getId() + "\"}");
            publishDraftCancelled(draft);
            cancelled++;
        }
        return cancelled;
    }

    private void attachOpenShiftIfMissing(PosDraft draft, String businessId, String tillDeviceKey) {
        if (draft.getShiftId() != null && !draft.getShiftId().isBlank()) {
            return;
        }
        openShiftResolver
                .findOpen(businessId, draft.getBranchId(), tillDeviceKey)
                .ifPresent(shift -> {
                    draft.setShiftId(shift.getId());
                    draftRepository.save(draft);
                });
    }

    @Transactional(readOnly = true)
    public List<PosDraftAuditEntryResponse> getAuditLog(String businessId, String draftId) {
        // Ungated — admins must still view audit log when feature is OFF.
        loadDraftOrThrow(businessId, draftId); // 404 if not found or wrong business
        return auditLogRepository.findByDraftIdOrderByCreatedAtAsc(draftId).stream()
                .map(entry -> new PosDraftAuditEntryResponse(
                        entry.getId(),
                        entry.getDraftId(),
                        entry.getUserId(),
                        saleActorNameService.resolveSoldByName(businessId, entry.getUserId()),
                        entry.getAction(),
                        entry.getLineId(),
                        entry.getOldValue(),
                        entry.getNewValue(),
                        entry.getCreatedAt()))
                .toList();
    }

    private void upsertLineInput(
            PosDraft draft,
            List<PosDraftLine> existing,
            PosDraftLineInput input,
            String businessId,
            String userId
    ) {
        String lineId = blankToNull(input.lineId());
        PosDraftLine line = null;
        if (lineId != null) {
            line = existing.stream()
                    .filter(l -> l.getId().equals(lineId))
                    .findFirst()
                    .orElse(null);
        }

        if (line == null) {
            line = new PosDraftLine();
            line.setDraftId(draft.getId());
            line.setBusinessId(businessId);
            line.setLineIndex(nextLineIndex(existing));
            existing.add(line);
            populateLineFromItem(line, requireItem(businessId, input.itemId()));
            applyQuantityAndPrice(line, input.quantity(), input.unitPrice(), input.discountAmount());
            writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_ADD_LINE, line.getId(), null, lineSummary(line));
            return;
        }

        String oldSummary = lineSummary(line);
        applyQuantityAndPrice(line, input.quantity(), input.unitPrice(), input.discountAmount());
        if (shouldDeleteLine(line)) {
            line.setDeleted(true);
            writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_REMOVE_LINE, line.getId(), oldSummary, null);
        } else {
            writeAudit(businessId, draft.getId(), userId, PosDraftConstants.AUDIT_UPDATE_LINE, line.getId(), oldSummary, lineSummary(line));
        }
    }

    private List<PosDraftLine> applyLineInputs(
            PosDraft draft,
            List<PosDraftLineInput> inputs,
            String businessId
    ) {
        List<PosDraftLine> lines = new ArrayList<>();
        int index = 0;
        for (PosDraftLineInput input : inputs) {
            PosDraftLine line = new PosDraftLine();
            line.setDraftId(draft.getId());
            line.setBusinessId(businessId);
            line.setLineIndex(index++);
            populateLineFromItem(line, requireItem(businessId, input.itemId()));
            applyQuantityAndPrice(line, input.quantity(), input.unitPrice(), input.discountAmount());
            lines.add(line);
        }
        return lines;
    }

    private PosDraft loadPendingDraftForUpdate(String businessId, String draftId, Long expectedVersion) {
        PosDraft draft = loadDraftOrThrow(businessId, draftId);
        if (!draft.isPending()) {
            throw new ResponseStatusException(HttpStatus.LOCKED, "Draft is not pending");
        }
        assertVersion(draft, expectedVersion);
        return draft;
    }

    private void assertVersion(PosDraft draft, Long expectedVersion) {
        if (expectedVersion == null) {
            return;
        }
        if (draft.getVersion() != expectedVersion) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Draft was modified elsewhere");
        }
    }

    private PosDraft loadDraftOrThrow(String businessId, String draftId) {
        return draftRepository.findByIdAndBusinessId(draftId, businessId)
                // Service tickets and restaurant orders share this table but are not held carts.
                .filter(d -> PosDraftConstants.isCart(d.getDraftKind()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Draft not found"));
    }

    private Item requireItem(String businessId, String itemId) {
        return itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(itemId.trim(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Item not found: " + itemId));
    }

    private void populateLineFromItem(PosDraftLine line, Item item) {
        line.setItemId(item.getId());
        String parentName = null;
        String parentId = item.getVariantOfItemId();
        if (parentId != null && !parentId.isBlank()) {
            parentName = itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull(parentId, item.getBusinessId())
                    .map(Item::getName)
                    .orElse(null);
        }
        String composed = ProductDisplayName.forVariant(item, parentName);
        line.setItemName(composed.isBlank()
                ? (item.getName() != null ? item.getName() : "Item")
                : composed);
        line.setItemBarcode(blankToNull(item.getBarcode()));
    }

    private void applyQuantityAndPrice(
            PosDraftLine line,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal discountAmount
    ) {
        BigDecimal qty = quantity.setScale(PosDraftConstants.QTY_SCALE, RoundingMode.HALF_UP);
        if (qty.signum() <= 0) {
            line.setQuantity(qty);
            line.setLineTotal(BigDecimal.ZERO.setScale(PosDraftConstants.MONEY_SCALE, RoundingMode.HALF_UP));
            return;
        }
        BigDecimal price = unitPrice.setScale(PosDraftConstants.PRICE_SCALE, RoundingMode.HALF_UP);
        BigDecimal discount = discountAmount == null
                ? BigDecimal.ZERO
                : discountAmount.max(BigDecimal.ZERO).setScale(PosDraftConstants.PRICE_SCALE, RoundingMode.HALF_UP);
        line.setQuantity(qty);
        line.setUnitPrice(price);
        line.setDiscountAmount(discount);
        line.setDeleted(false);
        BigDecimal subtotal = qty.multiply(price);
        BigDecimal lineTotal = subtotal.subtract(discount)
                .setScale(PosDraftConstants.MONEY_SCALE, RoundingMode.HALF_UP);
        line.setLineTotal(lineTotal.max(BigDecimal.ZERO));
    }

    private boolean shouldDeleteLine(PosDraftLine line) {
        return line.getQuantity().signum() <= 0;
    }

    private void recomputeTotals(PosDraft draft, List<PosDraftLine> lines) {
        BigDecimal subTotal = BigDecimal.ZERO;
        BigDecimal discountTotal = BigDecimal.ZERO;
        BigDecimal grandTotal = BigDecimal.ZERO;
        for (PosDraftLine line : lines) {
            if (line.isDeleted()) {
                continue;
            }
            BigDecimal lineSub = line.getQuantity().multiply(line.getUnitPrice())
                    .setScale(PosDraftConstants.MONEY_SCALE, RoundingMode.HALF_UP);
            subTotal = subTotal.add(lineSub);
            discountTotal = discountTotal.add(line.getDiscountAmount()
                    .setScale(PosDraftConstants.MONEY_SCALE, RoundingMode.HALF_UP));
            grandTotal = grandTotal.add(line.getLineTotal());
        }
        draft.setSubTotal(subTotal.setScale(PosDraftConstants.MONEY_SCALE, RoundingMode.HALF_UP));
        draft.setDiscountTotal(discountTotal.setScale(PosDraftConstants.MONEY_SCALE, RoundingMode.HALF_UP));
        draft.setTaxTotal(BigDecimal.ZERO.setScale(PosDraftConstants.MONEY_SCALE, RoundingMode.HALF_UP));
        draft.setGrandTotal(grandTotal.setScale(PosDraftConstants.MONEY_SCALE, RoundingMode.HALF_UP));
    }

    private int nextLineIndex(List<PosDraftLine> existing) {
        return existing.stream()
                .map(PosDraftLine::getLineIndex)
                .max(Comparator.naturalOrder())
                .orElse(-1) + 1;
    }

    private List<PosDraftLine> loadActiveLines(String draftId) {
        return lineRepository.findByDraftIdOrderByLineIndexAsc(draftId).stream()
                .filter(l -> !l.isDeleted())
                .toList();
    }

    private List<PosDraftLine> activeLines(List<PosDraftLine> lines) {
        return lines.stream().filter(l -> !l.isDeleted()).toList();
    }

    private String resolveCurrency(String businessId) {
        return businessRepository.findById(businessId)
                .map(Business::getCurrency)
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .orElse("KES");
    }

    private void requireFeatureEnabled(String businessId) {
        if (!featureFlagService.isEnabled(businessId, FeatureFlagService.FLAG_POS_DRAFTS_ENABLED)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
        }
    }

    private void writeAudit(
            String businessId,
            String draftId,
            String userId,
            String action,
            String lineId,
            String oldValue,
            String newValue
    ) {
        PosDraftAuditLog log = new PosDraftAuditLog();
        log.setBusinessId(businessId);
        log.setDraftId(draftId);
        log.setUserId(userId);
        log.setAction(action);
        log.setLineId(lineId);
        log.setOldValue(oldValue);
        log.setNewValue(newValue);
        auditLogRepository.save(log);
    }

    private String lineSummary(PosDraftLine line) {
        return "{\"itemId\":\"" + escapeJson(line.getItemId())
                + "\",\"itemName\":\"" + escapeJson(line.getItemName())
                + "\",\"qty\":" + line.getQuantity().stripTrailingZeros().toPlainString()
                + ",\"unitPrice\":" + line.getUnitPrice().stripTrailingZeros().toPlainString() + "}";
    }

    private static String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private PosDraftResponse toResponse(PosDraft draft, List<PosDraftLine> lines) {
        String createdByName = saleActorNameService.resolveSoldByName(draft.getBusinessId(), draft.getCreatedBy());
        List<PosDraftLineResponse> lineResponses = lines.stream()
                .sorted(Comparator.comparingInt(PosDraftLine::getLineIndex))
                .map(this::toLineResponse)
                .toList();
        return new PosDraftResponse(
                draft.getId(),
                draft.getTicketNumber(),
                draft.getStatus(),
                draft.getBranchId(),
                draft.getClientDraftId(),
                draft.getCurrency(),
                draft.getSubTotal(),
                draft.getDiscountTotal(),
                draft.getTaxTotal(),
                draft.getGrandTotal(),
                draft.getVersion(),
                draft.getCreatedBy(),
                createdByName,
                draft.getSaleId(),
                draft.getCancelledBy(),
                draft.getCancelledAt(),
                draft.getCancelledReason(),
                draft.getCompletedAt(),
                draft.getCreatedAt(),
                draft.getUpdatedAt(),
                lineResponses
        );
    }

    private PosDraftLineResponse toLineResponse(PosDraftLine line) {
        return new PosDraftLineResponse(
                line.getId(),
                line.getLineIndex(),
                line.getItemId(),
                line.getItemName(),
                line.getItemBarcode(),
                line.getQuantity(),
                line.getUnitPrice(),
                line.getDiscountAmount(),
                line.getLineTotal()
        );
    }

    private PosDraftSummaryResponse toSummary(PosDraft draft, int lineCount) {
        return new PosDraftSummaryResponse(
                draft.getId(),
                draft.getTicketNumber(),
                draft.getStatus(),
                draft.getBranchId(),
                lineCount,
                draft.getGrandTotal(),
                draft.getCurrency(),
                draft.getCreatedBy(),
                saleActorNameService.resolveSoldByName(draft.getBusinessId(), draft.getCreatedBy()),
                draft.getCreatedAt(),
                draft.getUpdatedAt()
        );
    }

    private static String normalizeClientDraftId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "clientDraftId is required");
        }
        return raw.trim();
    }

    private static String blankToNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
