package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.identity.api.dto.AuthUserResponse;
import zelisline.ub.identity.api.dto.LoginResponse;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;

class DesktopResetAuthorizerTest {

    private static final String BIZ = "biz-1";

    private final UserRepository users = mock(UserRepository.class);
    private final RoleRepository roles = mock(RoleRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final DesktopCloudCredentialVerifier cloud = mock(DesktopCloudCredentialVerifier.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-03T09:00:00Z"), ZoneOffset.UTC);

    private DesktopResetAuthorizer authorizer;

    @BeforeEach
    void setUp() {
        authorizer = new DesktopResetAuthorizer(users, roles, encoder, cloud, clock);
        when(roles.findByIdAndDeletedAtIsNull("role-owner")).thenReturn(Optional.of(role("owner")));
        when(roles.findByIdAndDeletedAtIsNull("role-cashier")).thenReturn(Optional.of(role("cashier")));
    }

    @Test
    void ownerWithCorrectLocalPasswordMayReset() {
        givenUser("owner@shop.ke", "role-owner", "hash");
        when(encoder.matches("secret", "hash")).thenReturn(true);

        assertDoesNotThrow(() -> authorizer.assertOwner(BIZ, " Owner@Shop.KE ", "secret"));
        verify(cloud, never()).login(anyString(), anyString());
    }

    @Test
    void cashierIsDeniedEvenWithCorrectPassword() {
        givenUser("cashier@shop.ke", "role-cashier", "hash");
        when(encoder.matches("secret", "hash")).thenReturn(true);

        assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(BIZ, "cashier@shop.ke", "secret"));
    }

    @Test
    void wrongPasswordIsDeniedWhenOnlineShopAlsoRejectsIt() {
        givenUser("owner@shop.ke", "role-owner", "hash");
        when(encoder.matches("wrong", "hash")).thenReturn(false);
        when(cloud.login("owner@shop.ke", "wrong")).thenReturn(Optional.empty());

        assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(BIZ, "owner@shop.ke", "wrong"));
    }

    @Test
    void ownerWhosePasswordChangedOnlineIsVerifiedWithTheOnlineShop() {
        givenUser("owner@shop.ke", "role-owner", "old-hash");
        when(encoder.matches("new-pass", "old-hash")).thenReturn(false);
        when(cloud.login("owner@shop.ke", "new-pass")).thenReturn(onlineLogin("role-owner"));

        assertDoesNotThrow(() -> authorizer.assertOwner(BIZ, "owner@shop.ke", "new-pass"));
    }

    @Test
    void suspendedOwnerIsDenied() {
        User u = givenUser("owner@shop.ke", "role-owner", "hash");
        u.setStatus(UserStatus.SUSPENDED);
        when(encoder.matches("secret", "hash")).thenReturn(true);

        assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(BIZ, "owner@shop.ke", "secret"));
    }

    @Test
    void unknownEmailIsDeniedWhileTheShopHasAnOwner() {
        when(users.findByBusinessIdAndEmailAndDeletedAtIsNull(BIZ, "stranger@x.ke")).thenReturn(Optional.empty());
        when(users.countActiveByRoleKey(BIZ, "owner")).thenReturn(1L);

        assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(BIZ, "stranger@x.ke", "secret"));
        verify(cloud, never()).login(anyString(), anyString());
    }

    @Test
    void halfCopiedShopWithNoOwnerFallsBackToTheOnlineShop() {
        when(users.findByBusinessIdAndEmailAndDeletedAtIsNull(BIZ, "owner@shop.ke")).thenReturn(Optional.empty());
        when(users.countActiveByRoleKey(BIZ, "owner")).thenReturn(0L);
        when(cloud.login("owner@shop.ke", "secret")).thenReturn(onlineLogin("role-owner"));

        assertDoesNotThrow(() -> authorizer.assertOwner(BIZ, "owner@shop.ke", "secret"));
    }

    @Test
    void halfCopiedShopRejectsAnOnlineCashier() {
        when(users.findByBusinessIdAndEmailAndDeletedAtIsNull(BIZ, "cashier@shop.ke")).thenReturn(Optional.empty());
        when(users.countActiveByRoleKey(BIZ, "owner")).thenReturn(0L);
        when(cloud.login("cashier@shop.ke", "secret")).thenReturn(onlineLogin("role-cashier"));

        assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(BIZ, "cashier@shop.ke", "secret"));
    }

    @Test
    void localOwnerIsDeniedWhenOnlineShopSaysTheAccountIsNoLongerOwner() {
        givenUser("owner@shop.ke", "role-owner", "old-hash");
        when(encoder.matches("new-pass", "old-hash")).thenReturn(false);
        when(cloud.login("owner@shop.ke", "new-pass")).thenReturn(onlineLogin("role-cashier"));

        assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(BIZ, "owner@shop.ke", "new-pass"));
    }

    @Test
    void blankInputIsDenied() {
        assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(BIZ, "owner@shop.ke", ""));
        assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(null, "owner@shop.ke", "x"));
    }

    @Test
    void locksOutAfterRepeatedFailuresEvenForTheRightPassword() {
        givenUser("owner@shop.ke", "role-owner", "hash");
        when(encoder.matches("wrong", "hash")).thenReturn(false);
        when(encoder.matches("secret", "hash")).thenReturn(true);

        for (int i = 0; i < DesktopResetAuthorizer.MAX_FAILURES; i++) {
            assertStatus(HttpStatus.FORBIDDEN, () -> authorizer.assertOwner(BIZ, "owner@shop.ke", "wrong"));
        }
        assertStatus(HttpStatus.TOO_MANY_REQUESTS,
            () -> authorizer.assertOwner(BIZ, "owner@shop.ke", "secret"));
    }

    private User givenUser(String email, String roleId, String hash) {
        User u = new User();
        u.setBusinessId(BIZ);
        u.setEmail(email);
        u.setRoleId(roleId);
        u.setPasswordHash(hash);
        u.setStatus(UserStatus.ACTIVE);
        when(users.findByBusinessIdAndEmailAndDeletedAtIsNull(BIZ, email)).thenReturn(Optional.of(u));
        return u;
    }

    private static Optional<LoginResponse> onlineLogin(String roleId) {
        AuthUserResponse user = new AuthUserResponse("u1", "x@shop.ke", "X", "cloud-biz", null, roleId, "active");
        return Optional.of(new LoginResponse("access", "refresh", user, null));
    }

    private static Role role(String key) {
        Role r = new Role();
        r.setRoleKey(key);
        return r;
    }

    private static void assertStatus(HttpStatus expected, Runnable call) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, call::run);
        assertEquals(expected, ex.getStatusCode());
    }
}
