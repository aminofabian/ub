package zelisline.ub.desktop.api;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.credits.application.CustomerMovementApplyService;
import zelisline.ub.credits.application.CustomerMovementApplyService.ReceivedMovement;
import zelisline.ub.credits.application.CustomerMovementCutoverService;
import zelisline.ub.credits.application.CustomerMovementExchangeService;
import zelisline.ub.credits.domain.CustomerMovementSync;
import zelisline.ub.desktop.api.dto.CustomerMovementSyncSnapshot;
import zelisline.ub.tenancy.api.TenantRequestIds;

/**
 * Cloud side of the customer-money movement sync with a Kiosk Desktop till (ADR 0078 §2, §3).
 * Each endpoint needs {@value #SYNC_PERMISSION} (owners and admins; V479): these change customer
 * money without journals. The business always comes from the session, never the body. Movements are
 * accepted only from the PC the cut-over was done with, once active.
 */
@RestController
@RequestMapping("/api/v1/desktop/sync/customer-movements")
@RequiredArgsConstructor
public class DesktopCustomerMovementController {

    private static final Logger log = LoggerFactory.getLogger(DesktopCustomerMovementController.class);
    private static final int PAGE_MAX = 500;
    static final String SYNC_PERMISSION = "desktop.sync.customer_money";
    private static final String REQUIRES_SYNC = "hasPermission(null, 'desktop.sync.customer_money')";

    private final CustomerMovementApplyService applyService;
    private final CustomerMovementCutoverService cutoverService;
    private final CustomerMovementExchangeService exchangeService;

    /**
     * Till -> cloud. One outcome per row: applied, already_had or refused (with the reason). A row whose
     * customer or sale has not arrived yet, or that hit a passing error, is left out: the till sends it
     * again on its next sync.
     */
    @PreAuthorize(REQUIRES_SYNC)
    @PostMapping
    public CustomerMovementSyncSnapshot.Ack ingest(
            @Valid @RequestBody CustomerMovementSyncSnapshot request,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        CustomerMovementSync sync = cutoverService.requireActive(businessId, request.tillId());
        List<CustomerMovementSyncSnapshot.Outcome> outcomes = new ArrayList<>();
        for (CustomerMovementSyncSnapshot.Movement m : request.movements() == null
                ? List.<CustomerMovementSyncSnapshot.Movement>of() : request.movements()) {
            if (m.createdAt() != null && m.createdAt().isBefore(sync.getTillFloorAt())) {
                outcomes.add(new CustomerMovementSyncSnapshot.Outcome(
                        m.id(), "refused", "made before the cut-over; it is in the compared totals"));
                continue;
            }
            try {
                CustomerMovementApplyService.Outcome o = applyService.apply(businessId, toReceived(m));
                switch (o.result()) {
                    case APPLIED -> outcomes.add(new CustomerMovementSyncSnapshot.Outcome(m.id(), "applied", null));
                    case ALREADY_HAD -> outcomes.add(new CustomerMovementSyncSnapshot.Outcome(m.id(), "already_had", null));
                    case REFUSED -> {
                        log.error("[customer-movements] refused {} {} from the till: {}", m.kind(), m.id(), o.detail());
                        outcomes.add(new CustomerMovementSyncSnapshot.Outcome(m.id(), "refused", o.detail()));
                    }
                    case WAIT -> log.debug("[customer-movements] {} waits: {}", m.id(), o.detail());
                }
            } catch (Exception e) {
                log.warn("[customer-movements] {} deferred: {}", m.id(), e.getMessage());
            }
        }
        return new CustomerMovementSyncSnapshot.Ack(outcomes);
    }

    /** Cloud -> till: rows made in the cloud since its cut, after a (created_at, id) cursor. */
    @PreAuthorize(REQUIRES_SYNC)
    @GetMapping
    public CustomerMovementSyncSnapshot list(
            @RequestParam String tillId,
            @RequestParam(required = false) String since,
            @RequestParam(required = false) String sinceId,
            @RequestParam(defaultValue = "200") int limit,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        CustomerMovementSync sync = cutoverService.requireActive(businessId, tillId);
        int size = Math.max(1, Math.min(limit, PAGE_MAX));
        Instant after = parse(since);
        List<ReceivedMovement> rows = exchangeService.localAfter(
                businessId, sync.getCloudFloorAt(), after, sinceId, size + 1);
        boolean more = rows.size() > size;
        List<ReceivedMovement> page = more ? rows.subList(0, size) : rows;
        ReceivedMovement last = page.isEmpty() ? null : page.get(page.size() - 1);
        return new CustomerMovementSyncSnapshot(
                tillId,
                page.stream().map(DesktopCustomerMovementController::toWire).toList(),
                last == null ? after : last.createdAt(),
                last == null ? sinceId : last.id(),
                more);
    }

    /** Till: where the cut-over stands; once settled, the adjustments this till must write. */
    @PreAuthorize(REQUIRES_SYNC)
    @GetMapping("/cutover")
    public CustomerMovementSyncSnapshot.CutoverStatus cutover(
            @RequestParam String tillId, HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        CustomerMovementSync s = cutoverService.state(businessId).orElse(null);
        if (s == null) {
            return new CustomerMovementSyncSnapshot.CutoverStatus("none", null, null, null, List.of());
        }
        boolean mine = tillId.equals(s.getTillId());
        List<CustomerMovementSyncSnapshot.TillAdjustment> adjustments =
                mine && CustomerMovementSync.RESOLVED.equals(s.getStatus())
                        ? cutoverService.tillAdjustments(businessId).stream()
                                .map(a -> new CustomerMovementSyncSnapshot.TillAdjustment(
                                        a.lineId(), a.customerId(), a.owedDelta(), a.walletDelta(), a.pointsDelta(),
                                        a.creditRowId(), a.walletRowId(), a.loyaltyRowId()))
                                .toList()
                        : List.of();
        return new CustomerMovementSyncSnapshot.CutoverStatus(
                s.getStatus(), s.getTillId(), mine ? s.getTillFloorAt() : null, mine ? s.getCloudFloorAt() : null, adjustments);
    }

    /** Till: its totals at its cut, after the owner asked for a comparison. */
    @PreAuthorize(REQUIRES_SYNC)
    @PostMapping("/cutover/snapshot")
    public CustomerMovementSyncSnapshot.CutoverStatus snapshot(
            @Valid @RequestBody CustomerMovementSyncSnapshot.CutoverSnapshot request,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        List<CustomerMovementCutoverService.TillTotals> totals = request.customers() == null
                ? List.of()
                : request.customers().stream()
                        .map(c -> new CustomerMovementCutoverService.TillTotals(
                                c.customerId(), c.owed(), c.wallet(), c.points() == null ? 0 : c.points(), c.changedAt()))
                        .toList();
        CustomerMovementSync s = cutoverService.receiveSnapshot(businessId, request.tillId(), request.takenAt(), totals);
        return new CustomerMovementSyncSnapshot.CutoverStatus(s.getStatus(), s.getTillId(), s.getTillFloorAt(), s.getCloudFloorAt(), List.of());
    }

    /** Till: it has written its adjustments; movement sync starts. */
    @PreAuthorize(REQUIRES_SYNC)
    @PostMapping("/cutover/applied")
    public CustomerMovementSyncSnapshot.CutoverStatus applied(
            @Valid @RequestBody CustomerMovementSyncSnapshot.TillRef request,
            HttpServletRequest http) {
        String businessId = TenantRequestIds.resolveBusinessId(http);
        CustomerMovementSync s = cutoverService.tillApplied(businessId, request.tillId());
        return new CustomerMovementSyncSnapshot.CutoverStatus(s.getStatus(), s.getTillId(), s.getTillFloorAt(), s.getCloudFloorAt(), List.of());
    }

    static ReceivedMovement toReceived(CustomerMovementSyncSnapshot.Movement m) {
        return new ReceivedMovement(m.id(), m.kind(), m.customerId(), m.saleId(), m.txnType(),
                m.amount(), m.delta(), m.createdAt());
    }

    static CustomerMovementSyncSnapshot.Movement toWire(ReceivedMovement m) {
        return new CustomerMovementSyncSnapshot.Movement(m.id(), m.kind(), m.customerId(), m.saleId(),
                m.txnType(), m.amount(), m.delta(), m.createdAt());
    }

    private static Instant parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "since must be an ISO-8601 instant");
        }
    }
}
