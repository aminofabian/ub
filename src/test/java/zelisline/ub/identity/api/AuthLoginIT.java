package zelisline.ub.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import zelisline.ub.identity.application.AuthService;
import zelisline.ub.identity.application.TokenHasher;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserSession;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.UserSessionRepository;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * Slice 3 — email login + refresh rotation smoke (PHASE_1_PLAN.md §3.3).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.security.login-rate-limit-per-minute=50"
})
class AuthLoginIT {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String TENANT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String ROLE_ID = "22222222-2222-2222-2222-222222222201";

    @Autowired
    private MockMvc mockMvc;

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

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    @BeforeEach
    void seed() {
        userRepository.deleteAll();
        roleRepository.deleteAll();
        businessRepository.deleteAll();

        Business business = new Business();
        business.setId(TENANT);
        business.setName("Tenant A");
        business.setSlug("tenant-a-auth");
        businessRepository.save(business);

        Role owner = new Role();
        owner.setId(ROLE_ID);
        owner.setBusinessId(null);
        owner.setRoleKey("owner");
        owner.setName("Owner");
        owner.setSystem(true);
        roleRepository.save(owner);

        User user = new User();
        user.setBusinessId(TENANT);
        user.setEmail("owner@example.com");
        user.setName("Owner");
        user.setRoleId(ROLE_ID);
        user.setStatus(UserStatus.ACTIVE);
        user.setPasswordHash(passwordEncoder.encode("correct-password"));
        userRepository.save(user);
    }

    @Test
    void loginReturnsTokens() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"owner@example.com","password":"correct-password"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andExpect(jsonPath("$.user.email").value("owner@example.com"));
    }

    @Test
    void wrongPasswordReturns401WithoutLeak() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"owner@example.com","password":"wrong-password"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.title").value("Incorrect email or password."))
                .andExpect(jsonPath("$.detail").value("Incorrect email or password."));
    }

    @Test
    void invitedUserGetsExplicitEmailNotVerifiedOnLogin() throws Exception {
        User invited = new User();
        invited.setBusinessId(TENANT);
        invited.setEmail("invited@example.com");
        invited.setName("Invited");
        invited.setRoleId(ROLE_ID);
        invited.setStatus(UserStatus.INVITED);
        invited.setPasswordHash(passwordEncoder.encode("ok-password"));
        userRepository.save(invited);

        mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"invited@example.com","password":"ok-password"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.title").value(AuthService.LOGIN_EMAIL_NOT_VERIFIED_DETAIL))
                .andExpect(jsonPath("$.detail").value(AuthService.LOGIN_EMAIL_NOT_VERIFIED_DETAIL));
    }

    @Test
    void refreshSlidesAccessAndKeepsTheSameRefreshToken() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"owner@example.com","password":"correct-password"}
                                """))
                .andExpect(status().isOk())
                .andReturn();

        String refresh1 = JsonPath.read(login.getResponse().getContentAsString(), "$.refreshToken");
        String oldAccess = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");

        MvcResult refreshed = mockMvc.perform(post("/api/v1/auth/refresh")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(java.util.Map.of("refreshToken", refresh1))))
                .andExpect(status().isOk())
                .andReturn();

        String refresh2 = JsonPath.read(refreshed.getResponse().getContentAsString(), "$.refreshToken");
        String newAccess = JsonPath.read(refreshed.getResponse().getContentAsString(), "$.accessToken");
        assertThat(refresh2).isEqualTo(refresh1);
        assertThat(newAccess).isNotEqualTo(oldAccess);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/permissions")
                        .header("X-Tenant-Id", TENANT)
                        .header("Authorization", "Bearer " + oldAccess))
                .andExpect(status().isOk());

        // Same refresh token can be presented again (tabs, retries, leftover cookies).
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(java.util.Map.of("refreshToken", refresh1))))
                .andExpect(status().isOk());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/permissions")
                        .header("X-Tenant-Id", TENANT)
                        .header("Authorization", "Bearer " + newAccess))
                .andExpect(status().isOk());
    }

    @Test
    void passwordForgotAlways204() throws Exception {
        mockMvc.perform(post("/api/v1/auth/password/forgot")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void accessTokenAuthenticatesApi() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"owner@example.com","password":"correct-password"}
                                """))
                .andExpect(status().isOk())
                .andReturn();

        String access = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/permissions")
                        .header("X-Tenant-Id", TENANT)
                        .header("Authorization", "Bearer " + access))
                .andExpect(status().isOk());
    }

    @Test
    void previousAccessTokenStillWorksAfterRefreshRotation() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"owner@example.com","password":"correct-password"}
                                """))
                .andExpect(status().isOk())
                .andReturn();

        String oldAccess = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
        String refresh1 = JsonPath.read(login.getResponse().getContentAsString(), "$.refreshToken");

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(java.util.Map.of("refreshToken", refresh1))))
                .andExpect(status().isOk());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/permissions")
                        .header("X-Tenant-Id", TENANT)
                        .header("Authorization", "Bearer " + oldAccess))
                .andExpect(status().isOk());
    }

    @Test
    void desktopTillSessionSurvivesTheIdleWindow() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .header("X-Kiosk-Session-Kind", "desktop")
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"owner@example.com","password":"correct-password"}
                                """))
                .andExpect(status().isOk())
                .andReturn();

        String refresh = JsonPath.read(login.getResponse().getContentAsString(), "$.refreshToken");
        idleOut(refresh);

        MvcResult refreshed = mockMvc.perform(post("/api/v1/auth/refresh")
                        .header("X-Tenant-Id", TENANT)
                        .header("X-Kiosk-Session-Kind", "desktop")
                        .contentType(APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(java.util.Map.of("refreshToken", refresh))))
                .andExpect(status().isOk())
                .andReturn();

        String access = JsonPath.read(refreshed.getResponse().getContentAsString(), "$.accessToken");
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/permissions")
                        .header("X-Tenant-Id", TENANT)
                        .header("Authorization", "Bearer " + access))
                .andExpect(status().isOk());
    }

    @Test
    void browserSessionStillIdlesOut() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"owner@example.com","password":"correct-password"}
                                """))
                .andExpect(status().isOk())
                .andReturn();

        String refresh = JsonPath.read(login.getResponse().getContentAsString(), "$.refreshToken");
        idleOut(refresh);

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(java.util.Map.of("refreshToken", refresh))))
                .andExpect(status().isUnauthorized());
    }

    private void idleOut(String refreshToken) {
        UserSession session = userSessionRepository
                .findByRefreshTokenHash(TokenHasher.sha256Hex(refreshToken))
                .orElseThrow();
        session.setLastSeenAt(Instant.now().minus(25, ChronoUnit.HOURS));
        userSessionRepository.save(session);
    }
}
