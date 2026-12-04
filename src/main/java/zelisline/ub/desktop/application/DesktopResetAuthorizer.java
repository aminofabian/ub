package zelisline.ub.desktop.application;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import lombok.RequiredArgsConstructor;
import zelisline.ub.identity.api.dto.LoginResponse;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;

/**
 * Checks that the person resetting this PC is an active owner of the shop
 * set up on it. Reset wipes the local database (including sales not yet
 * uploaded), so a cashier or anyone at the login screen must not be able to
 * trigger it.
 *
 * <p>Owners whose account arrived without a local password hash (a till
 * connected by a cashier), or who changed their password online, are checked
 * against the linked online shop, which must also report an owner role.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopResetAuthorizer {

    static final String OWNER_ROLE_KEY = "owner";
    static final int MAX_FAILURES = 5;
    static final long LOCKOUT_SECONDS = 300;
    static final String DENIED_DETAIL =
        "Only the shop owner can set up this till again. Check the owner email and password.";

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final DesktopCloudCredentialVerifier cloudCredentialVerifier;
    private final Clock clock;

    private int failures;
    private Instant lockedUntil;

    public synchronized void assertOwner(String businessId, String email, String password) {
        Instant now = clock.instant();
        if (lockedUntil != null && now.isBefore(lockedUntil)) {
            throw new ResponseStatusException(
                HttpStatus.TOO_MANY_REQUESTS,
                "Too many wrong attempts. Wait a few minutes and try again."
            );
        }
        if (isOwner(businessId, email, password)) {
            failures = 0;
            lockedUntil = null;
            return;
        }
        failures++;
        if (failures >= MAX_FAILURES) {
            failures = 0;
            lockedUntil = now.plusSeconds(LOCKOUT_SECONDS);
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, DENIED_DETAIL);
    }

    private boolean isOwner(String businessId, String email, String password) {
        if (businessId == null || businessId.isBlank() || email == null || password == null
                || password.isEmpty()) {
            return false;
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        User user = userRepository
            .findByBusinessIdAndEmailAndDeletedAtIsNull(businessId, normalized)
            .orElse(null);
        if (user == null) {
            // A setup that failed mid-copy can leave the shop on this PC with no
            // owner account at all; then the online shop vouches for the person.
            return !hasActiveOwner(businessId) && isOnlineOwner(normalized, password);
        }
        if (user.statusAsEnum() != UserStatus.ACTIVE || !isOwnerRole(user.getRoleId())) {
            return false;
        }
        if (user.getPasswordHash() != null && passwordEncoder.matches(password, user.getPasswordHash())) {
            return true;
        }
        // No local hash yet, or the owner changed the password online.
        return isOnlineOwner(normalized, password);
    }

    /** The linked online shop accepts these credentials and says the account is an owner. */
    private boolean isOnlineOwner(String email, String password) {
        return cloudCredentialVerifier
            .login(email, password)
            .map(LoginResponse::user)
            .map(u -> isOwnerRole(u.roleId()))
            .orElse(false);
    }

    private boolean hasActiveOwner(String businessId) {
        return userRepository.countActiveByRoleKey(businessId, OWNER_ROLE_KEY) > 0;
    }

    private boolean isOwnerRole(String roleId) {
        if (roleId == null) {
            return false;
        }
        return roleRepository
            .findByIdAndDeletedAtIsNull(roleId)
            .map(r -> OWNER_ROLE_KEY.equals(r.getRoleKey()))
            .orElse(false);
    }
}
