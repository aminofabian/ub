package zelisline.ub.tenancy.api;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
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
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Super-admin device view: {@code GET /super-admin/businesses/device-summary}
 * and {@code GET /super-admin/businesses/{id}/devices}, read from the user
 * agents stored on {@code user_sessions}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class SuperAdminTenantDevicesIT {

    private static final String OWNER_ROLE_ID = "22222222-0000-0000-0000-000000000001";
    private static final String ANDROID_CHROME =
            "Mozilla/5.0 (Linux; Android 13; SM-A145F) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String WINDOWS_CHROME =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Safari/537.36";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private SuperAdminRepository superAdminRepository;
    @Autowired
    private BusinessRepository businessRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserSessionRepository userSessionRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;

    private String saToken;
    private String businessA;
    private String businessB;
    private String ownerA;
    private String ownerB;

    @BeforeEach
    void seed() throws Exception {
        superAdminRepository.deleteAll();
        userSessionRepository.deleteAll();
        userRepository.deleteAll();
        roleRepository.deleteAll();
        businessRepository.deleteAll();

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

        businessA = business("Alpha Shop", "alpha-shop");
        businessB = business("Beta Shop", "beta-shop");
        ownerA = user(businessA, "Amina", "amina@alpha.test");
        ownerB = user(businessB, "Baraka", "baraka@beta.test");

        Instant now = Instant.now();
        session(businessA, ownerA, ANDROID_CHROME, now.minus(1, ChronoUnit.HOURS));
        session(businessA, ownerA, ANDROID_CHROME, now.minus(2, ChronoUnit.DAYS));
        session(businessA, ownerA, WINDOWS_CHROME, now.minus(3, ChronoUnit.DAYS));
        // Outside the default 30-day window.
        session(businessA, ownerA, "okhttp/4.12.0", now.minus(60, ChronoUnit.DAYS));
        session(businessB, ownerB, WINDOWS_CHROME, now.minus(1, ChronoUnit.DAYS));

        String json = mockMvc.perform(post("/api/v1/super-admin/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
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
    void listsOneTenantsDevicesNewestFirstAndOnlyThatTenant() throws Exception {
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/devices", businessA)
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].userId").value(ownerA))
                .andExpect(jsonPath("$[0].userName").value("Amina"))
                .andExpect(jsonPath("$[0].kind").value("phone"))
                .andExpect(jsonPath("$[0].os").value("Android"))
                .andExpect(jsonPath("$[0].browser").value("Chrome"))
                .andExpect(jsonPath("$[0].sessionCount").value(2))
                .andExpect(jsonPath("$[1].kind").value("computer"))
                .andExpect(jsonPath("$[1].os").value("Windows"));
    }

    @Test
    void widerWindowIncludesOlderSessions() throws Exception {
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/devices", businessA)
                        .param("days", "90")
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[2].kind").value("mobile_app"));
    }

    @Test
    void summaryCountsUsersPerKindPerTenant() throws Exception {
        mockMvc.perform(get("/api/v1/super-admin/businesses/device-summary")
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[?(@.businessId == '" + businessA + "')].usersByKind.phone").value(1))
                .andExpect(jsonPath("$[?(@.businessId == '" + businessA + "')].usersByKind.computer").value(1))
                .andExpect(jsonPath("$[?(@.businessId == '" + businessB + "')].usersByKind.computer").value(1));
    }

    @Test
    void unknownBusinessIs404() throws Exception {
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/devices", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + saToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void anonymousCallerIsRefused() throws Exception {
        mockMvc.perform(get("/api/v1/super-admin/businesses/device-summary"))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/devices", businessA))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void tenantUserTokenIsRefused() throws Exception {
        // An impersonation token is a tenant user's JWT (no super-admin permission).
        String json = mockMvc.perform(post("/api/v1/super-admin/businesses/{b}/impersonate", businessB)
                        .header("Authorization", "Bearer " + saToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String tenantAccess = JsonPath.read(json, "$.accessToken");

        mockMvc.perform(get("/api/v1/super-admin/businesses/{b}/devices", businessA)
                        .header("Authorization", "Bearer " + tenantAccess)
                        .header("X-Tenant-Id", businessB))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/super-admin/businesses/device-summary")
                        .header("Authorization", "Bearer " + tenantAccess)
                        .header("X-Tenant-Id", businessB))
                .andExpect(status().isForbidden());
    }

    private String business(String name, String slug) {
        Business b = new Business();
        b.setName(name);
        b.setSlug(slug);
        b.setActive(true);
        businessRepository.save(b);
        return b.getId();
    }

    private String user(String businessId, String name, String email) {
        User u = new User();
        u.setBusinessId(businessId);
        u.setEmail(email);
        u.setName(name);
        u.setRoleId(OWNER_ROLE_ID);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash(passwordEncoder.encode("p"));
        userRepository.save(u);
        return u.getId();
    }

    private void session(String businessId, String userId, String userAgent, Instant seenAt) {
        UserSession s = new UserSession();
        s.setUserId(userId);
        s.setBusinessId(businessId);
        s.setAccessTokenJti(UUID.randomUUID().toString());
        s.setRefreshTokenHash(UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", ""));
        s.setUserAgent(userAgent);
        s.setIssuedAt(seenAt.minus(1, ChronoUnit.HOURS));
        s.setLastSeenAt(seenAt);
        s.setExpiresAt(seenAt.plus(15, ChronoUnit.MINUTES));
        s.setRefreshExpiresAt(seenAt.plus(30, ChronoUnit.DAYS));
        userSessionRepository.save(s);
    }
}
