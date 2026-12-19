package zelisline.ub.identity.application;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import jakarta.persistence.EntityManager;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import zelisline.ub.audit.AuditEventTypes;
import zelisline.ub.audit.application.AuditEventBuilder;
import zelisline.ub.audit.application.AuditEventPublisher;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.identity.api.dto.AuthBillingGateResponse;
import zelisline.ub.identity.api.dto.AuthUserResponse;
import zelisline.ub.identity.api.dto.LoginPinRequest;
import zelisline.ub.identity.api.dto.LoginRequest;
import zelisline.ub.identity.api.dto.LoginResponse;
import zelisline.ub.identity.api.dto.PasswordChangeRequest;
import zelisline.ub.identity.api.dto.PasswordForgotRequest;
import zelisline.ub.identity.api.dto.PasswordResetRequest;
import zelisline.ub.identity.api.dto.RefreshRequest;
import zelisline.ub.identity.domain.PasswordResetToken;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserSession;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PasswordResetTokenRepository;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.UserSessionRepository;
import zelisline.ub.platform.application.PlatformAuthSettingsService;
import zelisline.ub.platform.security.JwtTokenService;
import zelisline.ub.platform.security.TenantPrincipal;
import zelisline.ub.tenancy.api.TenantRequestIds;
import zelisline.ub.till.application.TillAccessRequestService;
import zelisline.ub.till.application.TillDeviceService;

/**
 * Slice 3 auth use-cases (PHASE_1_PLAN.md §3.3–3.4): login, PIN, refresh
 * (in-place access slide), password flows, logout, time-window lockout.
 */
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private static final int FAILED_ATTEMPTS_SOFT_LOCK = 5;
    private static final int SOFT_LOCK_MINUTES = 15;
    private static final int SOFT_WINDOW_MINUTES = 10;
    private static final int HARD_WINDOW_MINUTES = 60;
    private static final int HARD_LOCK_FAILURES = 10;

    /**
     * Refresh slides a new access JWT onto the existing session row and keeps
     * the same refresh token. Rotating the refresh token on every access-token
     * renew (RFC 6819) logged owners out within minutes: background heartbeat,
     * activity refresh, and host-only cookie leftovers all replayed the previous
     * refresh value, which then family-revoked every session for the user.
     *
     * <p>Legacy rows that still have {@code rotatedTo} (from the old rotate-on-
     * every-refresh design) are rejected as {@link #REFRESH_ALREADY_ROTATED_TITLE}
     * without cascading a revoke-all.
     */
    @Value("${app.auth.refresh-rotation-grace-seconds:120}")
    private long refreshRotationGraceSeconds;

    /** RFC 9457 {@code detail} when user status is {@link UserStatus#INVITED}. */
    public static final String LOGIN_EMAIL_NOT_VERIFIED_DETAIL =
            "Email not verified. Open the link we sent you or use resend verification, then try again.";

    /** Returned when an apex sign-in cannot tell which of several shops the email meant. */
    public static final String MULTI_SHOP_LOGIN_DETAIL =
            "This email is registered with more than one shop. Open your shop's web address and sign in there.";

    /** Returned when a just-rotated refresh token is replayed inside the grace window. */
    public static final String REFRESH_ALREADY_ROTATED_TITLE = "Refresh token already rotated";

    /** Returned when {@code app.auth.idle-timeout-hours} of inactivity have elapsed. */
    public static final String SESSION_IDLE_EXPIRED_TITLE = "Session idle timeout expired";

    /**
     * Returned by {@link #unlockPin} when there is no usable refresh session
     * (client should fall back to full {@code login-pin}).
     */
    public static final String UNLOCK_NO_SESSION_DETAIL =
            "No active session to unlock. Sign in with PIN again.";

    private final UserRepository userRepository;
    private final UserSessionRepository userSessionRepository;
    private final UserSessionActivity userSessionActivity;
    private final EntityManager entityManager;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService jwtTokenService;
    private final PasswordResetEmailRenderer passwordResetEmailRenderer;
    private final NotificationService notificationService;
    private final FrontendAuthLinkBuilder frontendAuthLinkBuilder;
    private final RefreshTokenCookieSupport refreshTokenCookieSupport;
    private final AuditEventPublisher auditEventPublisher;
    private final AuditEventBuilder auditEventBuilder;
    private final TillDeviceService tillDeviceService;
    private final PermissionRepository permissionRepository;
    private final TillAccessRequestService tillAccessRequestService;
    private final ObjectProvider<zelisline.ub.billing.application.SubscriptionRenewalService> subscriptionRenewalService;
    private final PlatformAuthSettingsService platformAuthSettingsService;
    private final zelisline.ub.tenancy.repository.BusinessRepository businessRepository;
    /**
     * Desktop-only: cloud↔till mapping. Absent on cloud profiles
     * ({@code ObjectProvider} stays empty). Used so synced PIN hashes — keyed
     * to the online shop id — still verify on the local till business id.
     */
    private final ObjectProvider<zelisline.ub.desktop.application.CloudSyncSession> cloudSyncSession;
    /** Desktop-only (empty on cloud): online check for a staff member with no local password hash. */
    private final ObjectProvider<zelisline.ub.desktop.application.DesktopCloudCredentialVerifier>
            desktopCloudCredentialVerifier;
    /** Desktop-only (empty on cloud): repairs the till's online-shop link from a local sign-in. */
    private final ObjectProvider<zelisline.ub.desktop.application.DesktopCloudSessionRepairService>
            desktopCloudSessionRepair;
    private final RoleRepository roleRepository;

    @Value("${app.jwt.access-ttl-minutes:60}")
    private long accessTtlMinutes;

    /**
     * Non-blank only on the desktop SKU ({@code APP_DESKTOP_BUSINESS_ID}). When
     * set, credential calls always target this local business — never a stale
     * cloud {@code X-Tenant-Id} left in the webview from a browser session.
     */
    @Value("${app.desktop.business-id:}")
    private String desktopBusinessId;

    @Value("${app.jwt.refresh-ttl-days:30}")
    private long refreshTtlDays;

    @Value("${app.auth.password-reset-ttl-hours:1}")
    private long passwordResetTtlHours;

    @Transactional
    public LoginResponse login(HttpServletRequest http, LoginRequest request) {
        String email = request.email().trim().toLowerCase();
        String businessId = resolveCredentialBusinessId(http, email);
        User user = userRepository.findByBusinessIdAndEmailAndDeletedAtIsNull(businessId, email)
                .orElseThrow(this::invalidCredentials);
        if (user.getPasswordHash() == null) {
            // Desktop till connected by a cashier: staff arrive without
            // credential hashes. Verify this first sign-in with the online
            // shop and keep a local hash so the next one works offline.
            zelisline.ub.desktop.application.DesktopCloudCredentialVerifier verifier =
                    desktopCloudCredentialVerifier.getIfAvailable();
            if (verifier == null || !verifier.verify(email, request.password())) {
                throw invalidCredentials();
            }
            user.setPasswordHash(passwordEncoder.encode(request.password()));
            userRepository.save(user);
        }
        assertCanAuthenticate(user);
        assertTenantAllowsLogin(user.getBusinessId());
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            recordLoginFailure(user, http, AuditEventTypes.LOGIN_FAILED, "Incorrect password");
            throw invalidCredentials();
        }
        recordLoginSuccess(user);
        LoginResponse response = attachBillingGate(
                issueNewSessionWithSession(user, http).tokens(),
                user.getBusinessId());
        publishLoginEvent(user, http, response, AuditEventTypes.LOGIN_SUCCEEDED, null, null, "password");
        maybeRepairDesktopCloudSession(user, request.password());
        return response;
    }

    /** Issue a normal web session after phone OTP + tab PIN (shopper). */
    @Transactional
    public LoginResponse issueSessionForUser(User user, HttpServletRequest http) {
        return issueSessionForUser(user, http, "shopper_phone");
    }

    /** Issue a normal web session (email verification, shopper phone, etc.). */
    @Transactional
    public LoginResponse issueSessionForUser(User user, HttpServletRequest http, String loginMethod) {
        assertCanAuthenticate(user);
        assertTenantAllowsLogin(user.getBusinessId());
        recordLoginSuccess(user);
        LoginResponse response = attachBillingGate(
                issueNewSessionWithSession(user, http).tokens(),
                user.getBusinessId());
        String method = loginMethod == null || loginMethod.isBlank() ? "session" : loginMethod.trim();
        publishLoginEvent(user, http, response, AuditEventTypes.LOGIN_SUCCEEDED, null, null, method);
        return response;
    }

    @Transactional
    public LoginResponse loginPin(HttpServletRequest http, LoginPinRequest request) {
        String email = request.email().trim().toLowerCase();
        String businessId = resolveCredentialBusinessId(http, email);
        String tillDeviceKey = trimToNull(http.getHeader(TillDeviceService.TILL_DEVICE_HEADER));
        User user = userRepository.findByBusinessIdAndEmailAndDeletedAtIsNull(businessId, email)
                .orElseThrow(this::invalidCredentials);
        if (user.getPinHash() == null) {
            throw invalidCredentials();
        }
        boolean worksATill = worksATill(user);
        String branchId = worksATill ? resolvePinBranchId(user, request.branchId()) : trimToNull(user.getBranchId());
        assertCanAuthenticate(user);
        assertTenantAllowsLogin(user.getBusinessId());
        if (!pinMatches(user.getPinHash(), businessId, request.pin())) {
            recordLoginFailure(user, http, AuditEventTypes.LOGIN_FAILED, "Incorrect PIN");
            throw invalidCredentials();
        }
        if (worksATill) {
            assertTrustedTill(user, businessId, branchId, tillDeviceKey, http);
        }
        recordLoginSuccess(user);
        LoginResponse response = attachBillingGate(
                issueNewSessionWithSession(user, http).tokens(),
                user.getBusinessId());
        publishLoginEvent(user, http, response, AuditEventTypes.LOGIN_SUCCEEDED, null, tillDeviceKey, "pin");
        // The PIN cannot open the cloud account, but the stored refresh token
        // may still be usable even when the till's access JWT has lapsed.
        maybeRepairDesktopCloudSession(user, null);
        return response;
    }

    /**
     * Same-cashier till unlock: verify PIN against the user on the current refresh
     * session and reissue an access JWT <em>without</em> rotating the refresh token.
     *
     * <p>Requires a valid refresh cookie/body. Callers should fall back to
     * {@link #loginPin} when this returns {@link #UNLOCK_NO_SESSION_DETAIL} or idle expiry.
     */
    @Transactional
    public LoginResponse unlockPin(HttpServletRequest http, LoginPinRequest request) {
        String refreshRaw = resolveRefreshToken(http, new RefreshRequest(null));
        if (refreshRaw == null || refreshRaw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, UNLOCK_NO_SESSION_DETAIL);
        }

        String tillDeviceKey = trimToNull(http.getHeader(TillDeviceService.TILL_DEVICE_HEADER));
        String hash = TokenHasher.sha256Hex(refreshRaw);

        UserSession session = userSessionRepository.findByRefreshTokenHash(hash)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, UNLOCK_NO_SESSION_DETAIL));
        String businessId = adoptSessionBusinessId(http, session.getBusinessId());
        if (businessId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, UNLOCK_NO_SESSION_DETAIL);
        }
        assertRefreshSessionValid(session);

        User user = userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(session.getUserId(), businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, UNLOCK_NO_SESSION_DETAIL));

        String email = request.email().trim().toLowerCase();
        if (!email.equalsIgnoreCase(user.getEmail())) {
            // Switch-cashier must use full login-pin (different user / new session).
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, UNLOCK_NO_SESSION_DETAIL);
        }
        if (user.getPinHash() == null) {
            throw invalidCredentials();
        }
        boolean worksATill = worksATill(user);
        String branchId = worksATill ? resolvePinBranchId(user, request.branchId()) : trimToNull(user.getBranchId());
        assertCanAuthenticate(user);
        assertTenantAllowsLogin(user.getBusinessId());

        if (!pinMatches(user.getPinHash(), businessId, request.pin())) {
            recordLoginFailure(user, http, AuditEventTypes.LOGIN_FAILED, "Incorrect PIN");
            throw invalidCredentials();
        }
        if (worksATill) {
            assertTrustedTill(user, businessId, branchId, tillDeviceKey, http);
        }

        recordLoginSuccess(user);
        LoginResponse response = attachBillingGate(
                reissueAccessOnSession(session, user, http),
                user.getBusinessId());
        publishLoginEvent(user, http, response, AuditEventTypes.LOGIN_SUCCEEDED, null, tillDeviceKey, "pin_unlock");
        maybeRepairDesktopCloudSession(user, null);
        return response;
    }

    @Transactional
    public LoginResponse refresh(HttpServletRequest http, RefreshRequest request) {
        String refreshRaw = resolveRefreshToken(http, request);
        if (refreshRaw == null || refreshRaw.isBlank()) {
            throw invalidCredentials();
        }
        String hash = TokenHasher.sha256Hex(refreshRaw);

        // Read without row lock first so reuse revocation cannot deadlock with
        // another refresh holding FOR UPDATE on a sibling session row.
        UserSession peek = userSessionRepository.findByRefreshTokenHash(hash)
                .orElseThrow(this::invalidCredentials);

        String businessId = adoptSessionBusinessId(http, peek.getBusinessId());
        if (businessId == null) {
            throw invalidCredentials();
        }

        assertRefreshSessionValid(peek);

        UserSession old = userSessionRepository.findByRefreshTokenHashForUpdate(hash)
                .orElseThrow(this::invalidCredentials);
        entityManager.refresh(old);

        if (!old.getBusinessId().equals(businessId)) {
            throw invalidCredentials();
        }

        assertRefreshSessionValid(old);
        // An older install's browser-shaped session becomes a desk session the
        // first time it refreshes from the till (only while still valid — an
        // already idle-expired row must sign in again).
        if (SessionClientHeaders.isDesktopTill(http)) {
            old.setClientKind(UserSession.CLIENT_KIND_DESKTOP);
        }

        User user = userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(old.getUserId(), old.getBusinessId())
                .orElseThrow(this::invalidCredentials);
        assertCanAuthenticate(user);
        assertTenantAllowsLogin(user.getBusinessId());

        LoginResponse tokens = reissueAccessOnSession(old, user, http);
        return attachBillingGate(
                new LoginResponse(tokens.accessToken(), refreshRaw, tokens.user(), tokens.billing()),
                user.getBusinessId());
    }

    /**
     * Validates that a refresh token's session row can still mint a new access token.
     * Already-rotated legacy rows are rejected without family-wide revocation.
     */
    private void assertRefreshSessionValid(UserSession session) {
        if (session.getRevokedAt() != null) {
            if (session.getRotatedToId() != null && !session.getRotatedToId().isBlank()) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, REFRESH_ALREADY_ROTATED_TITLE);
            }
            throw invalidCredentials();
        }
        if (session.getRefreshExpiresAt().isBefore(Instant.now())) {
            session.setRevokedAt(Instant.now());
            userSessionRepository.save(session);
            throw invalidCredentials();
        }
        if (userSessionActivity.revokeIfIdle(session)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, SESSION_IDLE_EXPIRED_TITLE);
        }
    }

    /**
     * Returns true when the just-presented (already-revoked) refresh token was
     * rotated within the grace window <em>and</em> its successor session is
     * still active. See {@code app.auth.refresh-rotation-grace-seconds}.
     */
    private boolean isWithinRotationGrace(UserSession revoked) {
        Instant revokedAt = revoked.getRevokedAt();
        String successorId = revoked.getRotatedToId();
        if (revokedAt == null || successorId == null || successorId.isBlank()) {
            return false;
        }
        if (revokedAt.plusSeconds(refreshRotationGraceSeconds).isBefore(Instant.now())) {
            return false;
        }
        return userSessionRepository.findById(successorId)
                .map(successor -> successor.getRevokedAt() == null)
                .orElse(false);
    }

    @Transactional
    public void logout(TenantPrincipal principal, HttpServletRequest http) {
        if (principal.accessJti() == null) {
            return;
        }
        userSessionActivity.findLiveSessionForAccessJti(principal.accessJti())
                .ifPresent(session -> {
                    session.setRevokedAt(Instant.now());
                    userSessionRepository.save(session);
                });
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SECURITY, AuditEventTypes.LOGOUT, AuditEventSeverity.INFO)
                .businessId(principal.businessId())
                .branchId(principal.branchId())
                .actor(principal.userId(), AuditEventActorType.USER)
                .sessionId(principal.accessJti())
                .ipAddress(clientIp(http))
                .userAgent(trimToNull(http.getHeader("User-Agent")))
                .source("web_admin")
                .build());
        maybeForgetDesktopCloudSession(principal.userId());
    }

    @Transactional
    public void logoutAll(TenantPrincipal principal, HttpServletRequest http) {
        userSessionRepository.revokeAllActiveForUser(principal.userId(), Instant.now());
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SECURITY, AuditEventTypes.LOGOUT_ALL, AuditEventSeverity.INFO)
                .businessId(principal.businessId())
                .branchId(principal.branchId())
                .actor(principal.userId(), AuditEventActorType.USER)
                .ipAddress(clientIp(http))
                .userAgent(trimToNull(http.getHeader("User-Agent")))
                .source("web_admin")
                .build());
        maybeForgetDesktopCloudSession(principal.userId());
    }

    /** Always {@code 204} — no tenant user enumeration (§3.3). */
    @Transactional
    public void passwordForgot(HttpServletRequest http, PasswordForgotRequest request) {
        if (request == null || request.email() == null || request.email().isBlank()) {
            return;
        }
        String email = request.email().trim().toLowerCase();
        String businessId = resolveCredentialBusinessIdOrNull(http, email);
        if (businessId == null) {
            return;
        }
        userRepository.findByBusinessIdAndEmailAndDeletedAtIsNull(businessId, email).ifPresent(user -> {
            if (user.getPasswordHash() == null) {
                return;
            }
            String raw = newSecureRefresh();
            String tokenHash = TokenHasher.sha256Hex(raw);
            Instant now = Instant.now();
            PasswordResetToken entity = new PasswordResetToken();
            entity.setBusinessId(businessId);
            entity.setUserId(user.getId());
            entity.setTokenHash(tokenHash);
            entity.setExpiresAt(now.plus(passwordResetTtlHours, ChronoUnit.HOURS));
            passwordResetTokenRepository.save(entity);
            String link = frontendAuthLinkBuilder.passwordResetLink(http, businessId, raw);
            String body = passwordResetEmailRenderer.renderBody(user.getEmail(), link);
            notificationService.sendPasswordResetEmail(user.getEmail(), "Reset your UB password", body);
            auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SECURITY, AuditEventTypes.PASSWORD_RESET_REQUESTED, AuditEventSeverity.INFO)
                    .businessId(businessId)
                    .branchId(user.getBranchId())
                    .actor(user.getId(), AuditEventActorType.USER)
                    .actorName(user.getEmail())
                    .target("user", user.getId())
                    .targetLabel(user.getEmail())
                    .ipAddress(clientIp(http))
                    .userAgent(trimToNull(http.getHeader("User-Agent")))
                    .source("web_admin")
                    .build());
        });
    }

    @Transactional
    public void passwordReset(HttpServletRequest http, PasswordResetRequest request) {
        String hash = TokenHasher.sha256Hex(request.token());
        PasswordResetToken row = passwordResetTokenRepository.findByTokenHashAndUsedAtIsNull(hash)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired token"));
        if (row.getExpiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired token");
        }
        User user = userRepository.findById(row.getUserId()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired token"));
        String businessId = adoptSessionBusinessId(http, user.getBusinessId());
        if (user.getDeletedAt() != null || businessId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired token");
        }
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        // Admin-invited users land here via their invitation link with no
        // password set yet; accepting the invite (setting a password) also
        // activates the account so they can sign in.
        if (user.statusAsEnum() == UserStatus.INVITED) {
            user.setStatus(UserStatus.ACTIVE);
        }
        userRepository.save(user);
        row.setUsedAt(Instant.now());
        passwordResetTokenRepository.save(row);
        userSessionRepository.revokeAllActiveForUser(user.getId(), Instant.now());
        maybeForgetDesktopCloudSession(user.getId());
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SECURITY, AuditEventTypes.PASSWORD_RESET_USED, AuditEventSeverity.INFO)
                .businessId(businessId)
                .branchId(user.getBranchId())
                .actor(user.getId(), AuditEventActorType.USER)
                .actorName(user.getEmail())
                .target("user", user.getId())
                .targetLabel(user.getEmail())
                .ipAddress(clientIp(http))
                .userAgent(trimToNull(http.getHeader("User-Agent")))
                .source("web_admin")
                .build());
    }

    @Transactional
    public void passwordChange(HttpServletRequest http, TenantPrincipal principal, PasswordChangeRequest request) {
        User user = userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(principal.userId(), principal.businessId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Not authenticated"));
        TenantRequestIds.requireMatchingTenant(http, principal.businessId());
        if (user.getPasswordHash() == null
                || !passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Current password is incorrect.");
        }
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        userRepository.save(user);
        userSessionRepository.revokeAllActiveForUser(user.getId(), Instant.now());
        maybeForgetDesktopCloudSession(user.getId());
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SECURITY, AuditEventTypes.PASSWORD_CHANGED, AuditEventSeverity.INFO)
                .businessId(principal.businessId())
                .branchId(principal.branchId())
                .actor(principal.userId(), AuditEventActorType.USER)
                .target("user", user.getId())
                .targetLabel(user.getEmail())
                .ipAddress(clientIp(http))
                .userAgent(trimToNull(http.getHeader("User-Agent")))
                .source("web_admin")
                .build());
    }

    /** Public wrapper for apex / OAuth flows that need the same tenant resolution as password login. */
    public String resolveLoginBusinessId(HttpServletRequest http, String email) {
        return resolveCredentialBusinessId(http, email);
    }

    /**
     * Tenant for an unauthenticated credential call. Hosts without a domain
     * mapping — the platform apex, bare localhost, native shells, the desktop
     * till — carry no tenant context, so the email's single active membership
     * stands in for it instead of failing the sign-in.
     *
     * <p>On the desktop SKU the local {@code APP_DESKTOP_BUSINESS_ID} always
     * wins. A stale cloud {@code X-Tenant-Id} in the webview (from a previous
     * browser session) must not route password/PIN checks to a business id
     * that does not exist in the till MariaDB — that surfaces as "wrong
     * password" for the correct cloud credentials.
     *
     * @throws ResponseStatusException {@code 401} when the email has no active
     *     membership, {@code 400} when it has several and only the caller can
     *     say which shop they meant.
     */
    private String resolveCredentialBusinessId(HttpServletRequest http, String email) {
        String desktopId = desktopLocalBusinessId();
        if (desktopId != null) {
            TenantRequestIds.bindBusinessId(http, desktopId);
            return desktopId;
        }
        String resolved = TenantRequestIds.resolveBusinessIdOrNull(http);
        if (resolved != null) {
            return resolved;
        }
        List<User> memberships = userRepository.findAllActiveByEmail(email);
        if (memberships.size() == 1) {
            String businessId = memberships.get(0).getBusinessId();
            TenantRequestIds.bindBusinessId(http, businessId);
            return businessId;
        }
        if (memberships.size() > 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, MULTI_SHOP_LOGIN_DETAIL);
        }
        throw invalidCredentials();
    }

    /** Same resolution as {@link #resolveCredentialBusinessId}, but silent (anti-enumeration flows). */
    private String resolveCredentialBusinessIdOrNull(HttpServletRequest http, String email) {
        String desktopId = desktopLocalBusinessId();
        if (desktopId != null) {
            TenantRequestIds.bindBusinessId(http, desktopId);
            return desktopId;
        }
        String resolved = TenantRequestIds.resolveBusinessIdOrNull(http);
        if (resolved != null) {
            return resolved;
        }
        List<User> memberships = userRepository.findAllActiveByEmail(email);
        if (memberships.size() != 1) {
            return null;
        }
        String businessId = memberships.get(0).getBusinessId();
        TenantRequestIds.bindBusinessId(http, businessId);
        return businessId;
    }

    /** Local till business id, or {@code null} when this JVM is not a desktop install. */
    private String desktopLocalBusinessId() {
        if (desktopBusinessId == null || desktopBusinessId.isBlank()) {
            return null;
        }
        return desktopBusinessId.trim();
    }

    /**
     * PIN hashes are {@code bcrypt(businessId + ":" + pin)}. Cloud-synced staff
     * rows keep the online shop's business id in that payload, while the till
     * user row lives under {@code APP_DESKTOP_BUSINESS_ID}. Accept either.
     */
    private boolean pinMatches(String pinHash, String localBusinessId, String rawPin) {
        if (pinHash == null || pinHash.isBlank() || rawPin == null) {
            return false;
        }
        String pin = rawPin.trim();
        if (pin.isEmpty()) {
            return false;
        }
        if (passwordEncoder.matches(localBusinessId + ":" + pin, pinHash)) {
            return true;
        }
        zelisline.ub.desktop.application.CloudSyncSession session = cloudSyncSession.getIfAvailable();
        if (session == null) {
            return false;
        }
        String cloudId = session.load()
            .map(zelisline.ub.desktop.application.CloudSyncSession.Session::cloudBusinessId)
            .map(String::trim)
            .filter(id -> !id.isEmpty())
            .orElse(null);
        if (cloudId == null || cloudId.equals(localBusinessId)) {
            return false;
        }
        return passwordEncoder.matches(cloudId + ":" + pin, pinHash);
    }

    /**
     * Tenant for a call already scoped by a token (refresh token, reset token):
     * the stored row is authoritative, the request only has to not contradict it.
     *
     * @return the tenant to use, or {@code null} when the request asserts a different one
     */
    private String adoptSessionBusinessId(HttpServletRequest http, String rowBusinessId) {
        String resolved = TenantRequestIds.resolveBusinessIdOrNull(http);
        if (resolved == null) {
            TenantRequestIds.bindBusinessId(http, rowBusinessId);
            return rowBusinessId;
        }
        return resolved.equals(rowBusinessId) ? resolved : null;
    }

    private SessionBundle issueNewSessionWithSession(User user, HttpServletRequest http) {
        String jti = UUID.randomUUID().toString();
        String refreshRaw = newSecureRefresh();
        String refreshHash = TokenHasher.sha256Hex(refreshRaw);
        Instant now = Instant.now();
        Instant accessExp = now.plus(accessTtlMinutes, ChronoUnit.MINUTES);
        Instant refreshExp = now.plus(refreshTtlDays, ChronoUnit.DAYS);

        UserSession session = new UserSession();
        session.setUserId(user.getId());
        session.setBusinessId(user.getBusinessId());
        session.setAccessTokenJti(jti);
        session.setRefreshTokenHash(refreshHash);
        session.setUserAgent(trimToNull(http.getHeader("User-Agent")));
        session.setClientKind(SessionClientHeaders.isDesktopTill(http)
                ? UserSession.CLIENT_KIND_DESKTOP
                : null);
        session.setIp(clientIp(http));
        session.setExpiresAt(accessExp);
        session.setRefreshExpiresAt(refreshExp);
        session.setLastSeenAt(now);
        userSessionRepository.save(session);

        String access = jwtTokenService.createAccessToken(
                user.getId(),
                user.getBusinessId(),
                user.getRoleId(),
                user.getBranchId(),
                jti
        );
        LoginResponse response = new LoginResponse(access, refreshRaw, toAuthUser(user), null);
        return new SessionBundle(response, session);
    }

    /** Mint a new access JWT on an existing session row; leave refresh token unchanged. */
    private LoginResponse reissueAccessOnSession(UserSession session, User user, HttpServletRequest http) {
        String jti = UUID.randomUUID().toString();
        Instant now = Instant.now();
        Instant accessExp = now.plus(accessTtlMinutes, ChronoUnit.MINUTES);
        String currentJti = session.getAccessTokenJti();
        if (currentJti != null && !currentJti.isBlank() && !currentJti.equals(jti)) {
            session.setPreviousAccessTokenJti(currentJti);
        }
        session.setAccessTokenJti(jti);
        session.setExpiresAt(accessExp);
        // Slide the 30-day refresh window on every renewal (was implicit in the
        // old rotate-a-new-session design; without it a session hard-expired 30
        // days after login even for daily users).
        session.setRefreshExpiresAt(now.plus(refreshTtlDays, ChronoUnit.DAYS));
        session.setLastSeenAt(now);
        String ua = trimToNull(http.getHeader("User-Agent"));
        if (ua != null) {
            session.setUserAgent(ua);
        }
        String ip = clientIp(http);
        if (ip != null) {
            session.setIp(ip);
        }
        userSessionRepository.save(session);

        String access = jwtTokenService.createAccessToken(
                user.getId(),
                user.getBusinessId(),
                user.getRoleId(),
                user.getBranchId(),
                jti
        );
        return new LoginResponse(access, null, toAuthUser(user), null);
    }

    private LoginResponse attachBillingGate(LoginResponse response, String businessId) {
        if (response == null || businessId == null || businessId.isBlank()) {
            return response;
        }
        var renewal = subscriptionRenewalService.getIfAvailable();
        if (renewal == null) {
            return response;
        }
        AuthBillingGateResponse gate = renewal.authGate(businessId);
        if (gate == null) {
            return response;
        }
        return new LoginResponse(
                response.accessToken(),
                response.refreshToken(),
                response.user(),
                gate);
    }

    private void recordLoginFailure(User user, HttpServletRequest http, String eventType, String reason) {
        Instant now = Instant.now();

        if (user.getAuthSoftWindowStart() == null
                || user.getAuthSoftWindowStart().plus(SOFT_WINDOW_MINUTES, ChronoUnit.MINUTES).isBefore(now)) {
            user.setAuthSoftWindowStart(now);
            user.setFailedAttempts(1);
        } else {
            user.setFailedAttempts(user.getFailedAttempts() + 1);
        }

        if (user.getAuthHourWindowStart() == null
                || user.getAuthHourWindowStart().plus(HARD_WINDOW_MINUTES, ChronoUnit.MINUTES).isBefore(now)) {
            user.setAuthHourWindowStart(now);
            user.setAuthHourFailures(1);
        } else {
            user.setAuthHourFailures(user.getAuthHourFailures() + 1);
        }

        boolean softLocked = user.getFailedAttempts() >= FAILED_ATTEMPTS_SOFT_LOCK;
        boolean hardLocked = user.getAuthHourFailures() >= HARD_LOCK_FAILURES;
        if (softLocked) {
            user.setLockedUntil(now.plus(SOFT_LOCK_MINUTES, ChronoUnit.MINUTES));
        }
        if (user.getFailedAttempts() == FAILED_ATTEMPTS_SOFT_LOCK) {
            notificationService.sendTemporaryLockNotice(user.getEmail());
            publishSecurityEventSync(user, http, AuditEventTypes.ACCOUNT_LOCKED_SOFT, "Too many failed login attempts");
        }
        if (hardLocked) {
            user.setStatus(UserStatus.LOCKED);
            publishSecurityEventSync(user, http, AuditEventTypes.ACCOUNT_LOCKED_HARD, "Too many failed login attempts in one hour");
        }
        userRepository.save(user);
        publishSecurityEventSync(user, http, eventType, reason);
    }

    private void publishLoginEvent(
            User user,
            HttpServletRequest http,
            LoginResponse response,
            String eventType,
            String reason,
            String tillDeviceKey,
            String authMethod
    ) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("authMethod", authMethod);
        if (tillDeviceKey != null && !tillDeviceKey.isBlank()) {
            metadata.put("tillDeviceKey", tillDeviceKey);
        }
        auditEventPublisher.publish(auditEventBuilder.builder(AuditEventCategory.SECURITY, eventType,
                        AuditEventTypes.LOGIN_SUCCEEDED.equals(eventType) ? AuditEventSeverity.INFO : AuditEventSeverity.WARN)
                .businessId(user.getBusinessId())
                .branchId(user.getBranchId())
                .actor(user.getId(), AuditEventActorType.USER)
                .actorName(user.getEmail())
                .target("user", user.getId())
                .targetLabel(user.getEmail())
                .ipAddress(clientIp(http))
                .userAgent(trimToNull(http.getHeader("User-Agent")))
                .source("web_admin")
                .terminalId(tillDeviceKey)
                .reason(reason)
                .metadata(metadata)
                .build());
    }

    private void publishPinLoginDenied(User user, HttpServletRequest http, String tillDeviceKey, String reason) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("authMethod", "pin");
        metadata.put("denied", "till_not_registered");
        if (tillDeviceKey != null && !tillDeviceKey.isBlank()) {
            metadata.put("tillDeviceKey", tillDeviceKey);
        }
        auditEventPublisher.publishSynchronous(auditEventBuilder.builder(
                        AuditEventCategory.SECURITY, AuditEventTypes.LOGIN_FAILED, AuditEventSeverity.WARN)
                .businessId(user.getBusinessId())
                .branchId(user.getBranchId())
                .actor(user.getId(), AuditEventActorType.USER)
                .actorName(user.getEmail())
                .target("user", user.getId())
                .targetLabel(user.getEmail())
                .ipAddress(clientIp(http))
                .userAgent(trimToNull(http.getHeader("User-Agent")))
                .source("web_admin")
                .terminalId(tillDeviceKey)
                .reason(reason != null ? reason : TillDeviceService.TILL_DEVICE_NOT_REGISTERED_DETAIL)
                .metadata(metadata)
                .build());
    }

    private void notifyTillAccessIfDenied(
            User user,
            String branchId,
            String tillDeviceKey,
            HttpServletRequest http
    ) {
        try {
            tillAccessRequestService.recordPinDenied(
                    user, branchId, tillDeviceKey, http.getHeader("User-Agent"));
        } catch (RuntimeException ex) {
            log.warn("Failed to record till access request for user {}", user.getId(), ex);
        }
    }

    private void publishSecurityEventSync(User user, HttpServletRequest http, String eventType, String reason) {
        String tillDeviceKey = trimToNull(http.getHeader(TillDeviceService.TILL_DEVICE_HEADER));
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (tillDeviceKey != null) {
            metadata.put("tillDeviceKey", tillDeviceKey);
        }
        auditEventPublisher.publishSynchronous(auditEventBuilder.builder(AuditEventCategory.SECURITY, eventType, AuditEventSeverity.WARN)
                .businessId(user.getBusinessId())
                .branchId(user.getBranchId())
                .actor(user.getId(), AuditEventActorType.USER)
                .actorName(user.getEmail())
                .target("user", user.getId())
                .targetLabel(user.getEmail())
                .ipAddress(clientIp(http))
                .userAgent(trimToNull(http.getHeader("User-Agent")))
                .source("web_admin")
                .terminalId(tillDeviceKey)
                .reason(reason)
                .metadata(metadata.isEmpty() ? null : metadata)
                .build());
    }

    /**
     * Confirms a signed-in staff member's own PIN for a step that moves cash between people
     * (a till handover). A wrong PIN counts against the same lockout as PIN sign-in, and that
     * count is kept although the call fails. Answers 422 for a wrong PIN and 423 while locked,
     * never 401, so a till does not take a typo for an expired session.
     */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public void verifyOwnPin(String businessId, String userId, String rawPin, HttpServletRequest http) {
        User user = userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(userId, businessId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Unknown staff member."));
        if (user.statusAsEnum() != UserStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account cannot confirm with a PIN.");
        }
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.LOCKED,
                    "Too many wrong PINs. Try again in " + SOFT_LOCK_MINUTES + " minutes.");
        }
        if (user.getPinHash() == null || user.getPinHash().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "You have no PIN yet. Ask a manager to set one under Users.");
        }
        if (!pinMatches(user.getPinHash(), businessId, rawPin)) {
            recordLoginFailure(user, http, AuditEventTypes.LOGIN_FAILED, "Incorrect PIN (till handover)");
            userRepository.save(user);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Incorrect PIN.");
        }
        user.setFailedAttempts(0);
        user.setLockedUntil(null);
        user.setAuthSoftWindowStart(null);
        userRepository.save(user);
    }

    private void recordLoginSuccess(User user) {
        user.setFailedAttempts(0);
        user.setLockedUntil(null);
        user.setAuthSoftWindowStart(null);
        user.setAuthHourWindowStart(null);
        user.setAuthHourFailures(0);
        user.setLastLoginAt(Instant.now());
        userRepository.save(user);
    }

    private void assertCanAuthenticate(User user) {
        if (user.getDeletedAt() != null) {
            throw invalidCredentials();
        }
        if (user.statusAsEnum() == UserStatus.INVITED) {
            // Self-signup accounts that already set a password can sign in when
            // super-admin has turned email verification off. Staff invites with
            // no password still need their invite link.
            if (user.getPasswordHash() != null && !platformAuthSettingsService.isEmailVerificationRequired()) {
                user.setStatus(UserStatus.ACTIVE);
                userRepository.save(user);
            } else {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, LOGIN_EMAIL_NOT_VERIFIED_DETAIL);
            }
        }
        if (user.statusAsEnum() != UserStatus.ACTIVE) {
            throw invalidCredentials();
        }
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now())) {
            throw invalidCredentials();
        }
    }

    /**
     * SA {@code active=false} syncs to {@code tenant_status=INACTIVE}. That is a
     * hard lock — unlike billing {@code SUSPENDED}, login/refresh must fail even
     * on the platform apex (no host mapping).
     */
    private void assertTenantAllowsLogin(String businessId) {
        if (businessId == null || businessId.isBlank()) {
            return;
        }
        var status = businessRepository.findTenantStatusById(businessId).orElse(null);
        if (status == zelisline.ub.tenancy.domain.TenantStatus.INACTIVE) {
            throw new ResponseStatusException(HttpStatus.LOCKED, "Tenant is inactive");
        }
    }

    private AuthUserResponse toAuthUser(User user) {
        return new AuthUserResponse(
                user.getId(),
                user.getEmail(),
                user.getName(),
                user.getBusinessId(),
                user.getBranchId(),
                user.getRoleId(),
                user.getStatus()
        );
    }

    private static String newSecureRefresh() {
        byte[] rnd = new byte[32];
        new SecureRandom().nextBytes(rnd);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(rnd);
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    /**
     * PIN login is tied to the staff member's home branch. Callers may omit
     * {@code requestedBranchId}; when provided it must match the assigned branch.
     */
    /**
     * Whether the trusted-till rule applies to this person (ADR 0017). Someone whose role lets
     * them do none of the till's work is not signing in to a till: a barber checking their
     * earnings on their own phone must not be refused, nor the owner asked to register that phone.
     * A user with no role is treated as till staff, so a gap in the data never loosens the rule.
     */
    private boolean worksATill(User user) {
        String roleId = trimToNull(user.getRoleId());
        if (roleId == null) {
            return true;
        }
        return TillDeviceService.worksATill(permissionRepository.findPermissionKeysByRoleId(roleId));
    }

    private void assertTrustedTill(
            User user, String businessId, String branchId, String tillDeviceKey, HttpServletRequest http) {
        try {
            tillDeviceService.assertPinLoginAllowed(businessId, branchId, tillDeviceKey);
        } catch (ResponseStatusException ex) {
            publishPinLoginDenied(user, http, tillDeviceKey, ex.getReason());
            notifyTillAccessIfDenied(user, branchId, tillDeviceKey, http);
            throw ex;
        }
    }

    private String resolvePinBranchId(User user, String requestedBranchId) {
        String assigned = trimToNull(user.getBranchId());
        if (assigned == null) {
            throw invalidCredentials();
        }
        String requested = trimToNull(requestedBranchId);
        if (requested != null && !assigned.equals(requested)) {
            throw invalidCredentials();
        }
        return assigned;
    }

    /**
     * Desktop only: a local sign-in is the moment the owner is at the keypad,
     * so use the stored refresh token (and, on a password sign-in, the same
     * password) to repair the till's separate online-shop link. Runs off the
     * login thread; the password is never stored or logged. Absent on cloud.
     */
    private void maybeRepairDesktopCloudSession(User user, String password) {
        var repair = desktopCloudSessionRepair.getIfAvailable();
        if (repair == null || user == null) {
            return;
        }
        boolean ownerOrAdmin = false;
        if (user.getRoleId() != null) {
            ownerOrAdmin = roleRepository.findById(user.getRoleId())
                .map(role -> IdentityService.OWNER_ROLE_KEY.equalsIgnoreCase(role.getRoleKey())
                    || IdentityService.ADMIN_ROLE_KEY.equalsIgnoreCase(role.getRoleKey()))
                .orElse(false);
        }
        // Synchronously remember the current local sign-in so the dashboard's
        // automatic repair can use it without waiting for the async pass. The
        // password stays in memory only; a PIN sign-in stores no password.
        repair.rememberLocalLogin(user.getId(), user.getEmail(), password, ownerOrAdmin);
        repair.repairAfterLocalLogin(user.getId(), user.getEmail(), password, ownerOrAdmin);
    }

    private void maybeForgetDesktopCloudSession(String userId) {
        var repair = desktopCloudSessionRepair.getIfAvailable();
        if (repair != null && userId != null) {
            repair.forgetLocalLogin(userId);
        }
    }

    private ResponseStatusException invalidCredentials() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Incorrect email or password.");
    }

    private String resolveRefreshToken(HttpServletRequest http, RefreshRequest request) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>(refreshTokenCookieSupport.readAll(http));
        if (request != null && request.refreshToken() != null && !request.refreshToken().isBlank()) {
            candidates.add(request.refreshToken().trim());
        }
        String first = null;
        String grace = null;
        for (String raw : candidates) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            if (first == null) {
                first = raw;
            }
            Optional<UserSession> row =
                    userSessionRepository.findByRefreshTokenHash(TokenHasher.sha256Hex(raw));
            if (row.isEmpty()) {
                continue;
            }
            UserSession session = row.get();
            if (session.getRevokedAt() == null) {
                return raw;
            }
            if (grace == null && isWithinRotationGrace(session)) {
                grace = raw;
            }
        }
        return grace != null ? grace : first;
    }

    private record SessionBundle(LoginResponse tokens, UserSession session) {
    }
}
