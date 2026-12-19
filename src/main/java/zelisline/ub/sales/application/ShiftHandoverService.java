package zelisline.ub.sales.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.notifications.NotificationTypes;
import zelisline.ub.notifications.application.NotificationService;
import zelisline.ub.posdraft.application.PosDraftService;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.api.dto.DenominationEntry;
import zelisline.ub.sales.api.dto.HandoverCandidateResponse;
import zelisline.ub.sales.api.dto.PostAcceptHandoverRequest;
import zelisline.ub.sales.api.dto.PostCloseShiftRequest;
import zelisline.ub.sales.api.dto.PostOpenShiftRequest;
import zelisline.ub.sales.api.dto.ShiftHandoverResponse;
import zelisline.ub.sales.api.dto.ShiftResponse;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.domain.ShiftHandover;
import zelisline.ub.sales.repository.ShiftHandoverRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.application.BranchResolutionService;

/**
 * One cashier hands their open till to another at the same counter (ADR 0064).
 *
 * <p>The outgoing cashier asks, from the till the shift is on. The incoming cashier signs in on
 * that till, counts the drawer blind and confirms with their PIN (checked by the caller before
 * {@link #accept}). The outgoing shift then closes on that count, so any shortage is the
 * outgoing cashier's, and the incoming shift opens on the same till with the same cash and
 * notes and coins as its float. Carts in progress move to the new shift; unpaid delivery bills
 * stay on the till.
 */
@Service
@RequiredArgsConstructor
public class ShiftHandoverService {

    private static final Logger log = LoggerFactory.getLogger(ShiftHandoverService.class);
    static final Duration HANDOVER_TTL = Duration.ofMinutes(30);
    private static final String PERMISSION_OPEN = "shifts.open";

    private final ShiftHandoverRepository handoverRepository;
    private final ShiftRepository shiftRepository;
    private final ShiftService shiftService;
    private final OpenShiftResolver openShiftResolver;
    private final UserRepository userRepository;
    private final PermissionRepository permissionRepository;
    private final BranchResolutionService branchResolutionService;
    private final PosDraftService posDraftService;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;
    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;

    /** Colleagues who could take a till at this branch: active, allowed to open shifts, with a PIN. */
    @Transactional(readOnly = true)
    public List<HandoverCandidateResponse> candidates(String businessId, String branchId, String userId) {
        Map<String, Boolean> roleCanOpen = new HashMap<>();
        return userRepository.findByBusinessIdAndDeletedAtIsNull(businessId).stream()
                .filter(u -> !u.getId().equals(userId))
                .filter(u -> isCandidate(u, branchId, roleCanOpen))
                .sorted(Comparator.comparing(u -> u.getName() == null ? "" : u.getName().toLowerCase()))
                .map(u -> new HandoverCandidateResponse(u.getId(), u.getName()))
                .toList();
    }

    /** The outgoing cashier asks to hand their shift on this till to a colleague. */
    @Transactional
    public ShiftHandoverResponse request(
            String businessId,
            String shiftId,
            String fromUserId,
            String roleId,
            String assignedBranchId,
            String tillDeviceHeader,
            String toUserId
    ) {
        Shift s = shiftRepository.findByIdAndBusinessIdForUpdate(shiftId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        branchResolutionService.requireBranchForLockedRole(roleId, assignedBranchId, s.getBranchId());
        if (!SalesConstants.SHIFT_STATUS_OPEN.equals(s.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This shift is already closed.");
        }
        if (s.isAutoManaged()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This shift cannot be handed over.");
        }
        if (!fromUserId.equals(s.getOpenedBy())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only the cashier who opened this shift can hand it over.");
        }
        boolean onThisTill = openShiftResolver.findOpen(businessId, s.getBranchId(), tillDeviceHeader)
                .map(found -> found.getId().equals(s.getId()))
                .orElse(false);
        if (!onThisTill) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Hand the shift over from the till it is open on.");
        }
        String to = toUserId.trim();
        if (to.equals(fromUserId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose someone else to take the till.");
        }
        User toUser = userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(to, businessId)
                .filter(u -> isCandidate(u, s.getBranchId(), new HashMap<>()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "That person cannot take this till. They need shift access at this branch and a PIN."));

        Instant now = Instant.now();
        for (ShiftHandover earlier : handoverRepository.findByBusinessIdAndShiftIdAndStatus(
                businessId, s.getId(), ShiftHandover.STATUS_PENDING)) {
            earlier.setStatus(ShiftHandover.STATUS_CANCELLED);
            earlier.setResolvedAt(now);
            earlier.setResolvedBy(fromUserId);
        }

        ShiftHandover h = new ShiftHandover();
        h.setBusinessId(businessId);
        h.setBranchId(s.getBranchId());
        h.setShiftId(s.getId());
        h.setTillDeviceKey(blankToNull(s.getTillDeviceKey()));
        h.setFromUserId(fromUserId);
        h.setToUserId(toUser.getId());
        h.setStatus(ShiftHandover.STATUS_PENDING);
        h.setRequestedAt(now);
        h.setExpiresAt(now.plus(HANDOVER_TTL));
        handoverRepository.save(h);
        ShiftHandoverResponse dto = toDto(h, s);
        notifyIncoming(h, dto);
        return dto;
    }

    /**
     * Tells the incoming cashier, on every device they are signed into, that a till is waiting
     * for them. In-app only; no template row is needed because the payload carries its words.
     * A failed alert never stops the handover: they also see it when they sign in on the till.
     */
    private void notifyIncoming(ShiftHandover h, ShiftHandoverResponse dto) {
        try {
            String till = dto.tillLabel() == null || dto.tillLabel().isBlank() ? "the till" : dto.tillLabel();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("title", dto.fromUserName() + " is handing you " + till);
            payload.put("body", "Sign in on " + till + ", count the drawer and confirm with your PIN. "
                    + "It waits " + HANDOVER_TTL.toMinutes() + " minutes.");
            payload.put("handoverId", h.getId());
            payload.put("shiftId", h.getShiftId());
            payload.put("branchId", h.getBranchId());
            payload.put("actionUrl", "/cashier");
            notificationService.tryInsertDedupeForUser(
                    h.getBusinessId(),
                    h.getToUserId(),
                    NotificationTypes.SHIFT_HANDOVER_REQUESTED,
                    NotificationTypes.SHIFT_HANDOVER_REQUESTED + ":" + h.getId(),
                    "operational",
                    "HIGH",
                    objectMapper.writeValueAsString(payload));
        } catch (JsonProcessingException | RuntimeException ex) {
            log.warn("Shift handover {} saved but the incoming cashier was not notified: {}", h.getId(), ex.toString());
        }
    }

    /** Handovers waiting for the caller on this till. Expected cash is not shown: the count is blind. */
    @Transactional(readOnly = true)
    public List<ShiftHandoverResponse> incoming(
            String businessId, String branchId, String userId, String tillDeviceHeader) {
        String here = openShiftResolver.normalizeTillDeviceKey(tillDeviceHeader);
        Instant now = Instant.now();
        List<ShiftHandoverResponse> out = new ArrayList<>();
        for (ShiftHandover h : handoverRepository.findByBusinessIdAndBranchIdAndToUserIdAndStatusOrderByRequestedAtDesc(
                businessId, branchId, userId, ShiftHandover.STATUS_PENDING)) {
            if (h.getExpiresAt().isBefore(now) || !Objects.equals(here, h.getTillDeviceKey())) {
                continue;
            }
            shiftRepository.findByIdAndBusinessId(h.getShiftId(), businessId)
                    .filter(s -> SalesConstants.SHIFT_STATUS_OPEN.equals(s.getStatus()))
                    .ifPresent(s -> out.add(toDto(h, s)));
        }
        return out;
    }

    /**
     * Cheap check before the PIN is asked for, so a PIN is never spent on a handover the caller
     * could not accept anyway.
     */
    @Transactional(readOnly = true)
    public void assertAddressedTo(String businessId, String handoverId, String userId) {
        ShiftHandover h = handoverRepository.findByIdAndBusinessId(handoverId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Handover not found"));
        if (!userId.equals(h.getToUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This handover is for someone else.");
        }
    }

    /**
     * The incoming cashier has counted and confirmed with their PIN (checked by the caller).
     * Closes the outgoing shift on the count and opens the incoming one with it. Repeating the
     * call after it succeeded returns the incoming shift.
     */
    @Transactional
    public ShiftResponse accept(
            String businessId,
            String handoverId,
            String userId,
            String roleId,
            String assignedBranchId,
            String tillDeviceHeader,
            PostAcceptHandoverRequest req
    ) {
        ShiftHandover h = handoverRepository.findByIdAndBusinessIdForUpdate(handoverId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Handover not found"));
        if (!userId.equals(h.getToUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This handover is for someone else.");
        }
        branchResolutionService.requireBranchForLockedRole(roleId, assignedBranchId, h.getBranchId());
        if (ShiftHandover.STATUS_ACCEPTED.equals(h.getStatus()) && h.getNewShiftId() != null) {
            return shiftService.getCurrentOpenShift(businessId, h.getBranchId(), h.getTillDeviceKey());
        }
        Instant now = Instant.now();
        // Expiry is decided by the clock on every read; the row is not rewritten (the failed call rolls back).
        if (h.isPending() && h.getExpiresAt().isBefore(now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This handover has expired. Ask for it to be sent again.");
        }
        if (!h.isPending()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This handover was " + h.getStatus() + ".");
        }
        String here = openShiftResolver.normalizeTillDeviceKey(tillDeviceHeader);
        if (!Objects.equals(here, h.getTillDeviceKey())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Accept the handover on the till it was started on.");
        }

        Shift outgoing = shiftRepository.findByIdAndBusinessIdForUpdate(h.getShiftId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Shift not found"));
        if (!SalesConstants.SHIFT_STATUS_OPEN.equals(outgoing.getStatus())
                || !Objects.equals(blankToNull(outgoing.getTillDeviceKey()), h.getTillDeviceKey())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "That shift is no longer open on this till.");
        }
        // A handover asked for before the shift was known to be a till's (ADR 0077 S4).
        TillShiftGuard.assertNotTillsShift(outgoing);

        String fromName = nameOf(businessId, h.getFromUserId());
        String toName = nameOf(businessId, userId);
        List<DenominationEntry> denoms = req.denominations() == null || req.denominations().isEmpty()
                ? null
                : req.denominations();
        BigDecimal counted = denoms == null
                ? req.countedCash().setScale(2, RoundingMode.HALF_UP)
                : denoms.stream()
                        .map(d -> BigDecimal.valueOf((long) d.denomination() * d.quantity()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                        .setScale(2, RoundingMode.HALF_UP);
        String extra = req.notes() == null || req.notes().isBlank() ? "" : " " + req.notes().trim();

        shiftService.finishClose(outgoing,
                new PostCloseShiftRequest(counted, "Handed over to " + toName + ", who counted the drawer." + extra,
                        null, denoms, null),
                userId,
                false);
        ShiftResponse incoming = shiftService.openShift(
                businessId,
                new PostOpenShiftRequest(h.getBranchId(), counted, "Taken over from " + fromName + "." + extra, denoms),
                userId,
                h.getTillDeviceKey());
        int cartsMoved = posDraftService.moveCartsToShift(businessId, outgoing.getId(), incoming.id());

        h.setStatus(ShiftHandover.STATUS_ACCEPTED);
        h.setResolvedAt(now);
        h.setResolvedBy(userId);
        h.setCountedCash(counted);
        h.setNewShiftId(incoming.id());
        // Saved explicitly: the close path may clear the persistence context, detaching h.
        handoverRepository.save(h);

        String meta = "{\"handoverId\":\"" + h.getId() + "\",\"fromUserId\":\"" + h.getFromUserId()
                + "\",\"toUserId\":\"" + userId + "\",\"counted\":\"" + counted.toPlainString()
                + "\",\"fromShiftId\":\"" + outgoing.getId() + "\",\"toShiftId\":\"" + incoming.id()
                + "\",\"cartsMoved\":" + cartsMoved + "}";
        shiftService.recordAudit(businessId, outgoing.getId(), SalesConstants.AUDIT_SHIFT_HANDED_OVER, userId, meta, null);
        shiftService.recordAudit(businessId, incoming.id(), SalesConstants.AUDIT_SHIFT_HANDED_OVER, userId, meta, null);
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("fromUserId", h.getFromUserId());
        state.put("toUserId", userId);
        state.put("countedCash", counted.toPlainString());
        state.put("expectedCash", outgoing.getExpectedClosingCash().toPlainString());
        state.put("variance", outgoing.getClosingVariance() == null ? "0" : outgoing.getClosingVariance().toPlainString());
        state.put("newShiftId", incoming.id());
        auditEventPublisher.publish(auditEventBuilder.builder(
                        AuditEventCategory.CASH_DRAWER, AuditEventTypes.SHIFT_HANDED_OVER, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(h.getBranchId())
                .actor(userId, AuditEventActorType.USER)
                .target("shift", outgoing.getId())
                .targetLabel("Shift " + outgoing.getId().substring(0, 8))
                .shiftId(outgoing.getId())
                .newState(state)
                .source("pos_terminal")
                .build());
        return incoming;
    }

    /** Calls off a pending handover: the outgoing cashier cancels, the incoming one declines. */
    @Transactional
    public ShiftHandoverResponse cancel(String businessId, String handoverId, String userId) {
        ShiftHandover h = handoverRepository.findByIdAndBusinessIdForUpdate(handoverId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Handover not found"));
        boolean from = userId.equals(h.getFromUserId());
        boolean to = userId.equals(h.getToUserId());
        if (!from && !to) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This handover is not yours to call off.");
        }
        if (h.isPending()) {
            h.setStatus(from ? ShiftHandover.STATUS_CANCELLED : ShiftHandover.STATUS_DECLINED);
            h.setResolvedAt(Instant.now());
            h.setResolvedBy(userId);
        } else if (!Set.of(ShiftHandover.STATUS_CANCELLED, ShiftHandover.STATUS_DECLINED).contains(h.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This handover was " + h.getStatus() + ".");
        }
        Shift s = shiftRepository.findByIdAndBusinessId(h.getShiftId(), businessId).orElse(null);
        return toDto(h, s);
    }

    private boolean isCandidate(User u, String branchId, Map<String, Boolean> roleCanOpen) {
        if (u.statusAsEnum() != UserStatus.ACTIVE || u.getPinHash() == null || u.getPinHash().isBlank()) {
            return false;
        }
        String userBranch = blankToNull(u.getBranchId());
        if (userBranch != null && !userBranch.equals(branchId)) {
            return false;
        }
        String role = u.getRoleId();
        if (role == null || role.isBlank()) {
            return false;
        }
        return roleCanOpen.computeIfAbsent(role,
                r -> permissionRepository.findPermissionKeysByRoleId(r).stream()
                        .anyMatch(k -> PERMISSION_OPEN.equalsIgnoreCase(k)));
    }

    private ShiftHandoverResponse toDto(ShiftHandover h, Shift s) {
        return new ShiftHandoverResponse(
                h.getId(),
                h.getShiftId(),
                h.getBranchId(),
                s == null ? null : shiftService.resolveTillLabel(s),
                h.getFromUserId(),
                nameOf(h.getBusinessId(), h.getFromUserId()),
                h.getToUserId(),
                nameOf(h.getBusinessId(), h.getToUserId()),
                h.getStatus(),
                h.getRequestedAt(),
                h.getExpiresAt(),
                h.getCountedCash(),
                h.getNewShiftId());
    }

    private String nameOf(String businessId, String userId) {
        return userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId)
                .map(User::getName)
                .filter(n -> n != null && !n.isBlank())
                .orElse("a colleague");
    }

    private static String blankToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }
}
