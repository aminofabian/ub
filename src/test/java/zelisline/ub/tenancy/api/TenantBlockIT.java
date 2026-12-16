package zelisline.ub.tenancy.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.Duration;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.SuperAdmin;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserSession;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.SuperAdminRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.UserSessionRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.domain.SignupBlacklistEntry;
import zelisline.ub.tenancy.domain.TenantStatus;
import zelisline.ub.tenancy.repository.BusinessOwnerClaimRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.SignupBlacklistRepository;
import zelisline.ub.tenancy.support.OwnerClaimFixtures;

/**
 * Pins the super-admin tenant block contract:
 * {@code POST /super-admin/businesses/{id}/block}. The shop is taken offline at
 * once, and its name plus owner email/phone can no longer be used at any public
 * sign-up door.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class TenantBlockIT {

    private static final String OWNER_ROLE_ID = "22222222-0000-0000-0000-000000000101";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private SuperAdminRepository superAdminRepository;

    @Autowired
    private BusinessRepository businessRepository;

    @Autowired
    private BusinessOwnerClaimRepository businessOwnerClaimRepository;

    @Autowired
    private SignupBlacklistRepository signupBlacklistRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private UserSessionRepository userSessionRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private String saToken;
    private String ownerRoleId;

    @BeforeEach
    void seed() throws Exception {
        signupBlacklistRepository.deleteAll();
        userSessionRepository.deleteAll();
        userRepository.deleteAll();
        businessOwnerClaimRepository.deleteAll();
        roleRepository.deleteAll();
        businessRepository.deleteAll();
        superAdminRepository.deleteAll();

        SuperAdmin admin = new SuperAdmin();
        admin.setEmail("ops@example.com");
        admin.setName("Ops");
        admin.setPasswordHash(passwordEncoder.encode("super-secret-pass"));
        admin.setActive(true);
        superAdminRepository.save(admin);

        Role owner = new Role();
        owner.setId(OWNER_ROLE_ID);
        owner.setBusinessId(null);
        owner.setRoleKey("owner");
        owner.setName("Owner");
        owner.setSystem(true);
        roleRepository.save(owner);
        ownerRoleId = owner.getId();

        String json = mockMvc.perform(post("/api/v1/super-admin/auth/login")
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"ops@example.com","password":"super-secret-pass"}
                                """))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        saToken = JsonPath.read(json, "$.accessToken");
    }

    @Test
    void blockIsPermanentRevokesSessionsAndBlacklistsOwnerIdentity() throws Exception {
        String suffix = suffix();
        String email = "owner-" + suffix + "@blocked.test";
        String phone = "254712345678";
        Business blocked = business("Blocked Signup Shop " + suffix, "blocked-shop-" + suffix);
        User owner = user(blocked.getId(), email, ownerRoleId, phone);
        UserSession session = session(owner.getId(), blocked.getId());
        userSessionRepository.save(session);

        block(blocked.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.tenantStatus").value("INACTIVE"))
                .andExpect(jsonPath("$.blockedAt").isNotEmpty());

        Business reloaded = businessRepository.findById(blocked.getId()).orElseThrow();
        assertThat(reloaded.isActive()).isFalse();
        assertThat(reloaded.getTenantStatus()).isEqualTo(TenantStatus.INACTIVE);
        assertThat(reloaded.getBlockedAt()).isNotNull();
        assertThat(reloaded.getBlockedBy()).isNotBlank();

        var entries = signupBlacklistRepository.findBySourceBusinessId(blocked.getId());
        assertThat(entries).extracting(SignupBlacklistEntry::getKind)
                .containsExactlyInAnyOrder(
                        zelisline.ub.tenancy.domain.SignupBlacklistKind.NAME,
                        zelisline.ub.tenancy.domain.SignupBlacklistKind.EMAIL,
                        zelisline.ub.tenancy.domain.SignupBlacklistKind.PHONE);
        assertThat(entries).extracting(SignupBlacklistEntry::getValue)
                .containsExactlyInAnyOrder(
                        ("Blocked Signup Shop " + suffix).toLowerCase(),
                        email,
                        phone);

        UserSession revoked = userSessionRepository.findById(session.getId()).orElseThrow();
        assertThat(revoked.getRevokedAt()).isNotNull();

        // A second click is safe: no duplicate entries and the block is unchanged.
        block(blocked.getId()).andExpect(status().isOk());
        assertThat(signupBlacklistRepository.findBySourceBusinessId(blocked.getId()))
                .hasSize(3);

        // The existing suspension switch must not undo a permanent block.
        mockMvc.perform(patch("/api/v1/super-admin/businesses/{id}", blocked.getId())
                        .header("Authorization", "Bearer " + saToken)
                        .contentType(APPLICATION_JSON)
                        .content("{\"active\":true}"))
                .andExpect(status().isConflict());

        block("missing-business-id").andExpect(status().isNotFound());
    }

    @Test
    void blockedShopNameAndEmailCannotSignUpAgain() throws Exception {
        String suffix = suffix();
        String shopName = "Blocked Signup Shop " + suffix;
        String email = "owner-" + suffix + "@blocked.test";
        String phone = "254712345678";
        Business blocked = business(shopName, "blocked-shop-" + suffix);
        user(blocked.getId(), email, ownerRoleId, phone);
        block(blocked.getId()).andExpect(status().isOk());

        // The shop name, with different case and spacing, is refused at onboarding.
        mockMvc.perform(post("/api/v1/public/host/onboard")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper().writeValueAsString(java.util.Map.of(
                                "name", "  " + shopName.toUpperCase() + "  ",
                                "host", "kiosk.localhost"))))
                .andExpect(status().isForbidden());

        // The owner's email is refused on a different shop; the failed attempt
        // does not consume that shop's owner claim.
        Business fresh = business("Fresh Signup Shop " + suffix, "fresh-shop-" + suffix);
        String claim = OwnerClaimFixtures.issue(businessOwnerClaimRepository, fresh.getId());

        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Tenant-Id", fresh.getId())
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"%s","name":"Owner","password":"secretpass","ownerClaimToken":"%s"}
                                """.formatted(email, claim)))
                .andExpect(status().isForbidden());

        String freshEmail = "fresh-" + suffix + "@example.test";
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Tenant-Id", fresh.getId())
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"%s","name":"Fresh Owner","password":"secretpass","ownerClaimToken":"%s"}
                                """.formatted(freshEmail, claim)))
                .andExpect(status().isCreated());

        User freshOwner = userRepository
                .findByBusinessIdAndEmailAndDeletedAtIsNull(fresh.getId(), freshEmail)
                .orElseThrow();

        // The blocked number is refused wherever it is entered, in any format.
        mockMvc.perform(post("/api/v1/me/phone-request")
                        .header("X-Tenant-Id", fresh.getId())
                        .header(TestAuthenticationFilter.HEADER_USER_ID, freshOwner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ownerRoleId)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"phone":"+254 712 345 678"}
                                """))
                .andExpect(status().isForbidden());

        // A separate public sign-up surface (supplier portal self-claim) also refuses it.
        mockMvc.perform(post("/api/v1/supplier-portal/auth/claim/send-code")
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"phone":"+254 712 345 678"}
                                """))
                .andExpect(status().isForbidden());

        // A different shop name can still onboard.
        mockMvc.perform(post("/api/v1/public/host/onboard")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper().writeValueAsString(java.util.Map.of(
                                "name", "Another Fresh Shop " + suffix,
                                "host", "kiosk.localhost"))))
                .andExpect(status().isCreated());
    }

    @Test
    void blacklistSurvivesTenantRemoval() throws Exception {
        String suffix = suffix();
        String shopName = "Removed Signup Shop " + suffix;
        Business removed = business(shopName, "removed-shop-" + suffix);
        user(removed.getId(), "removed-" + suffix + "@blocked.test", ownerRoleId, "254720000001");

        block(removed.getId()).andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/super-admin/businesses/{id}", removed.getId())
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(status().isNoContent());

        assertThat(signupBlacklistRepository.findBySourceBusinessId(removed.getId()))
                .hasSize(3);

        mockMvc.perform(post("/api/v1/public/host/onboard")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper().writeValueAsString(java.util.Map.of(
                                "name", shopName,
                                "host", "kiosk.localhost"))))
                .andExpect(status().isForbidden());
    }

    private Business business(String name, String slug) {
        Business business = new Business();
        business.setName(name);
        business.setSlug(slug);
        business.setActive(true);
        return businessRepository.save(business);
    }

    private User user(String businessId, String email, String roleId, String phone) {
        User user = new User();
        user.setBusinessId(businessId);
        user.setEmail(email);
        user.setName("Owner");
        user.setPhone(phone);
        user.setRoleId(roleId);
        user.setStatus(UserStatus.ACTIVE);
        user.setPasswordHash(passwordEncoder.encode("secretpass"));
        return userRepository.save(user);
    }

    private UserSession session(String userId, String businessId) {
        UserSession session = new UserSession();
        session.setId(UUID.randomUUID().toString());
        session.setUserId(userId);
        session.setBusinessId(businessId);
        session.setAccessTokenJti(UUID.randomUUID().toString());
        session.setRefreshTokenHash("x".repeat(64));
        session.setUserAgent("test");
        session.setIp("127.0.0.1");
        session.setIssuedAt(Instant.now());
        session.setExpiresAt(Instant.now().plusSeconds(900));
        session.setRefreshExpiresAt(Instant.now().plus(Duration.ofDays(30)));
        session.setLastSeenAt(Instant.now());
        return session;
    }

    private org.springframework.test.web.servlet.ResultActions block(String businessId)
            throws Exception {
        return mockMvc.perform(post(
                        "/api/v1/super-admin/businesses/{id}/block", businessId)
                        .header("Authorization", "Bearer " + saToken));
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static com.fasterxml.jackson.databind.ObjectMapper objectMapper() {
        return new com.fasterxml.jackson.databind.ObjectMapper();
    }
}
