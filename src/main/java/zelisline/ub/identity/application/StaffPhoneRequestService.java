package zelisline.ub.identity.application;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.domain.StaffPhoneRequest;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.StaffPhoneRequestRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.notifications.NotificationTypes;
import zelisline.ub.notifications.application.NotificationService;
import zelisline.ub.notifications.application.NotificationTemplateRenderer;
import zelisline.ub.payments.application.StkPhoneNormalizer;
import zelisline.ub.tenancy.application.SignupBlacklistService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Staff phone numbers entered by the staff member themselves wait for an approver with
 * {@code users.update} before they become {@code users.phone} — the number the profile unlock
 * code is sent to. Nobody approves their own number unless nobody else can (ADR 0061).
 */
@Service
@RequiredArgsConstructor
public class StaffPhoneRequestService {

    public static final String APPROVE_PERMISSION = "users.update";
    /** One new request per person per window, so approvers are not paged repeatedly. */
    static final Duration REQUEST_COOLDOWN = Duration.ofMinutes(2);

    private static final Logger log = LoggerFactory.getLogger(StaffPhoneRequestService.class);

    private final StaffPhoneRequestRepository requestRepository;
    private final UserRepository userRepository;
    private final UserPhoneWriter userPhoneWriter;
    private final BusinessRepository businessRepository;
    private final NotificationService notificationService;
    private final NotificationTemplateRenderer templateRenderer;
    private final ObjectMapper objectMapper;
    private final SignupBlacklistService signupBlacklistService;

    public enum Outcome { PENDING, APPLIED, UNCHANGED }

    public record Result(Outcome outcome, StaffPhoneRequest request) {
    }

    public record PendingView(
            String id,
            String userId,
            String userName,
            String userEmail,
            String phone,
            String currentPhone,
            Instant requestedAt
    ) {
    }

    /**
     * Kenyan mobiles become 254… digits. A number written with another country code
     * ({@code +255…}) is kept as its digits, so an owner abroad can still finish onboarding.
     * Anything else is a 400.
     */
    public static String normalizeOrReject(String raw) {
        String normalized = normalizeLenient(raw);
        if (normalized == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Enter a mobile number, like 0712 345 678");
        }
        return normalized;
    }

    /** As {@link #normalizeOrReject}, but {@code null} instead of a 400. */
    public static String normalizeLenient(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        String digits = trimmed.replaceAll("\\D", "");
        if (trimmed.startsWith("+") && !digits.startsWith("254")) {
            return digits.length() >= 8 && digits.length() <= 15 ? digits : null;
        }
        String normalized = StkPhoneNormalizer.normalize(trimmed);
        return normalized != null && normalized.matches("254[17]\\d{8}") ? normalized : null;
    }

    @Transactional
    public Result request(String businessId, String userId, String rawPhone) {
        if (rawPhone == null || rawPhone.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Ask an admin to remove your phone number");
        }
        String phone = normalizeOrReject(rawPhone);
        signupBlacklistService.assertPhoneAllowed(phone);
        User user = requireUser(businessId, userId);
        if (phone.equals(normalizeLenient(user.getPhone()))) {
            // Asking for the number already on file withdraws any other pending one.
            userPhoneWriter.closePendingRequests(businessId, userId);
            return new Result(Outcome.UNCHANGED, null);
        }

        Instant now = Instant.now();
        Set<String> otherApprovers = otherApprovers(businessId, userId);
        Optional<StaffPhoneRequest> open = requestRepository
                .findFirstByBusinessIdAndUserIdAndStatusOrderByRequestedAtDesc(
                        businessId, userId, StaffPhoneRequest.STATUS_PENDING);
        boolean appliesNow = otherApprovers.isEmpty() && canApprove(businessId, userId);
        if (open.isPresent() && !appliesNow) {
            if (phone.equals(open.get().getPhone())) {
                return new Result(Outcome.PENDING, open.get());
            }
            if (open.get().getRequestedAt().plus(REQUEST_COOLDOWN).isAfter(now)) {
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS, "Wait a moment before changing the number again");
            }
        }
        userPhoneWriter.closePendingRequests(businessId, userId);

        StaffPhoneRequest row = new StaffPhoneRequest();
        row.setBusinessId(businessId);
        row.setUserId(userId);
        row.setPhone(phone);
        row.setRequestedAt(now);

        if (appliesNow) {
            // A shop's only owner/admin: nobody else can approve, so it applies now. Someone who
            // cannot approve numbers waits even when no approver is active.
            row.setStatus(StaffPhoneRequest.STATUS_APPROVED);
            row.setResolvedBy(userId);
            row.setResolvedAt(now);
            requestRepository.save(row);
            userPhoneWriter.apply(businessId, user, phone);
            userRepository.save(user);
            return new Result(Outcome.APPLIED, row);
        }
        row.setStatus(StaffPhoneRequest.STATUS_PENDING);
        requestRepository.save(row);
        notifyApprovers(row, user, otherApprovers);
        return new Result(Outcome.PENDING, row);
    }

    @Transactional(readOnly = true)
    public Optional<StaffPhoneRequest> pendingFor(String businessId, String userId) {
        return requestRepository.findFirstByBusinessIdAndUserIdAndStatusOrderByRequestedAtDesc(
                businessId, userId, StaffPhoneRequest.STATUS_PENDING);
    }

    @Transactional(readOnly = true)
    public List<PendingView> listPending(String businessId) {
        List<StaffPhoneRequest> rows = requestRepository.findTop200ByBusinessIdAndStatusOrderByRequestedAtAsc(
                businessId, StaffPhoneRequest.STATUS_PENDING);
        Map<String, User> users = userRepository.findAllById(
                        rows.stream().map(StaffPhoneRequest::getUserId).collect(Collectors.toSet()))
                .stream()
                .filter(u -> businessId.equals(u.getBusinessId()))
                .collect(Collectors.toMap(User::getId, u -> u));
        return rows.stream()
                .filter(r -> users.containsKey(r.getUserId()))
                .map(r -> {
                    User u = users.get(r.getUserId());
                    return new PendingView(
                            r.getId(), u.getId(), u.getName(), u.getEmail(),
                            r.getPhone(), u.getPhone(), r.getRequestedAt());
                })
                .toList();
    }

    @Transactional
    public void approve(String businessId, String requestId, String approverId) {
        StaffPhoneRequest row = requirePending(businessId, requestId);
        if (approverId.equals(row.getUserId())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Someone else has to approve your own number");
        }
        User user = requireUser(businessId, row.getUserId());
        Instant now = Instant.now();
        // The writer closes every pending request for this user; this one is marked approved first.
        row.setStatus(StaffPhoneRequest.STATUS_APPROVED);
        row.setResolvedBy(approverId);
        row.setResolvedAt(now);
        requestRepository.save(row);
        userPhoneWriter.apply(businessId, user, row.getPhone());
        userRepository.save(user);
    }

    @Transactional
    public void decline(String businessId, String requestId, String approverId) {
        StaffPhoneRequest row = requirePending(businessId, requestId);
        row.setStatus(StaffPhoneRequest.STATUS_DECLINED);
        row.setResolvedBy(approverId);
        row.setResolvedAt(Instant.now());
        requestRepository.save(row);
    }

    private StaffPhoneRequest requirePending(String businessId, String requestId) {
        StaffPhoneRequest row = requestRepository.findByIdAndBusinessId(requestId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Request not found"));
        if (!StaffPhoneRequest.STATUS_PENDING.equals(row.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This request was already handled");
        }
        return row;
    }

    private User requireUser(String businessId, String userId) {
        return userRepository.findById(userId)
                .filter(u -> businessId.equals(u.getBusinessId()) && u.getDeletedAt() == null)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
    }

    private boolean canApprove(String businessId, String userId) {
        return userRepository.findIdsWithPermission(businessId, APPROVE_PERMISSION).contains(userId);
    }

    private Set<String> otherApprovers(String businessId, String userId) {
        LinkedHashSet<String> ids = new LinkedHashSet<>(
                userRepository.findIdsWithPermission(businessId, APPROVE_PERMISSION));
        ids.remove(userId);
        return ids;
    }

    private void notifyApprovers(StaffPhoneRequest row, User requester, Set<String> approverIds) {
        try {
            String shopName = businessRepository.findById(row.getBusinessId())
                    .map(Business::getName)
                    .filter(n -> n != null && !n.isBlank())
                    .orElse("the shop");
            Map<String, String> vars = new LinkedHashMap<>();
            vars.put("staffName", requester.getName() == null || requester.getName().isBlank()
                    ? "A staff member" : requester.getName().trim());
            vars.put("phoneHint", maskPhone(row.getPhone()));
            vars.put("shopName", shopName);
            NotificationTemplateRenderer.RenderedNotification rendered = templateRenderer.render(
                    row.getBusinessId(), NotificationTypes.STAFF_PHONE_REQUESTED, vars);
            Map<String, Object> payload = new LinkedHashMap<>(vars);
            payload.put("title", rendered.title());
            payload.put("body", rendered.body());
            payload.put("requestId", row.getId());
            payload.put("actionUrl", "/users?phoneRequests=1");
            String payloadJson = objectMapper.writeValueAsString(payload);
            for (String approverId : approverIds) {
                notificationService.tryInsertDedupeForUser(
                        row.getBusinessId(),
                        approverId,
                        NotificationTypes.STAFF_PHONE_REQUESTED,
                        NotificationTypes.STAFF_PHONE_REQUESTED + ":" + row.getId() + ":" + approverId,
                        rendered.category(),
                        rendered.priority(),
                        payloadJson);
            }
        } catch (JsonProcessingException ex) {
            // The request stands even if the alert fails; approvers also see it under Users.
            log.warn("Staff phone request {} saved but approvers were not notified: {}",
                    row.getId(), ex.toString());
        }
    }

    /** Last four digits only — the full number stays out of notifications and logs. */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() < 4) {
            return "****";
        }
        return "••• ••• " + digits.substring(digits.length() - 4);
    }
}
