package zelisline.ub.identity.api;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import zelisline.ub.identity.application.NotificationService;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.platform.api.dto.UpdatePlatformAuthSettingsRequest;
import zelisline.ub.platform.application.PlatformAuthSettingsService;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessOwnerClaimRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.support.OwnerClaimFixtures;

/**
 * ADR 0069: per-IP limits on onboard / register / verify-email / resend, and
 * per-email limits on register and resend. Each test uses its own client IP
 * ({@code X-Forwarded-For}) and email, since the limiter is shared by the context.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.security.signup.onboard-per-ip-per-hour=2",
        "app.security.signup.register-per-ip-per-hour=3",
        "app.security.signup.register-per-email-per-hour=1",
        "app.security.signup.verify-per-ip-per-hour=2",
        "app.security.signup.resend-per-ip-per-hour=5",
        "app.security.signup.resend-per-email-per-hour=1"
})
class SignupRateLimitIT {

    @Autowired private MockMvc mockMvc;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private BusinessOwnerClaimRepository businessOwnerClaimRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PlatformAuthSettingsService platformAuthSettingsService;

    @MockitoBean private NotificationService notificationService;

    private String shopId;

    @BeforeEach
    void seed() {
        org.mockito.Mockito.when(notificationService.canDeliverEmail()).thenReturn(true);
        if (roleRepository.findSystemRoleByKey("owner").isEmpty()) {
            roleRepository.save(role("owner"));
            roleRepository.save(role("buyer"));
        }
        platformAuthSettingsService.update(new UpdatePlatformAuthSettingsRequest(true));
        Business shop = new Business();
        shop.setName("Limits " + UUID.randomUUID());
        shop.setSlug("limits-" + UUID.randomUUID().toString().substring(0, 8));
        shopId = businessRepository.save(shop).getId();
    }

    @Test
    void onboardIsLimitedPerIp() throws Exception {
        String ip = "203.0.113.10";
        onboard(ip, "Limit One").andExpect(status().isCreated());
        onboard(ip, "Limit Two").andExpect(status().isCreated());
        onboard(ip, "Limit Three")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "3600"))
                .andExpect(jsonPath("$.type").value("urn:problem:rate-limited"));
        // Another network is unaffected.
        onboard("203.0.113.11", "Limit Four").andExpect(status().isCreated());
    }

    @Test
    void registerIsLimitedPerIp() throws Exception {
        String ip = "203.0.113.20";
        String claim = OwnerClaimFixtures.issue(businessOwnerClaimRepository, shopId);
        register(ip, "ip-a@limit.test", claim).andExpect(status().isCreated());
        register(ip, "ip-b@limit.test", null).andExpect(status().isCreated());
        register(ip, "ip-c@limit.test", null).andExpect(status().isCreated());
        register(ip, "ip-d@limit.test", null).andExpect(status().isTooManyRequests());
    }

    @Test
    void registerIsLimitedPerEmailAcrossIps() throws Exception {
        String claim = OwnerClaimFixtures.issue(businessOwnerClaimRepository, shopId);
        register("203.0.113.30", "same@limit.test", claim).andExpect(status().isCreated());
        // Second try for the same address from a different network: refused before the duplicate check.
        register("203.0.113.31", "same@limit.test", null).andExpect(status().isTooManyRequests());
        register("203.0.113.31", "SAME@limit.test", null).andExpect(status().isTooManyRequests());
    }

    @Test
    void verifyEmailIsLimitedPerIp() throws Exception {
        String ip = "203.0.113.40";
        verify(ip).andExpect(status().isUnauthorized());
        verify(ip).andExpect(status().isUnauthorized());
        verify(ip).andExpect(status().isTooManyRequests());
    }

    @Test
    void resendIsLimitedPerEmailWhetherOrNotTheAddressExists() throws Exception {
        resend("203.0.113.50", "nobody@limit.test").andExpect(status().isNoContent());
        resend("203.0.113.51", "nobody@limit.test").andExpect(status().isTooManyRequests());
    }

    // --- helpers ---

    private ResultActions onboard(String ip, String name) throws Exception {
        return mockMvc.perform(post("/api/v1/public/host/onboard")
                .header("X-Forwarded-For", ip)
                .contentType(APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\",\"host\":\"kiosk.localhost\"}"));
    }

    private ResultActions register(String ip, String email, String claim) throws Exception {
        String claimJson = claim == null ? "" : ",\"ownerClaimToken\":\"" + claim + "\"";
        return mockMvc.perform(post("/api/v1/auth/register")
                .header("X-Forwarded-For", ip)
                .header("X-Tenant-Id", shopId)
                .contentType(APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"name\":\"Limit\",\"password\":\"secretpass\""
                        + claimJson + "}"));
    }

    private ResultActions verify(String ip) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/verify-email")
                .header("X-Forwarded-For", ip)
                .header("X-Tenant-Id", shopId)
                .contentType(APPLICATION_JSON)
                .content("{\"token\":\"123456\",\"email\":\"nobody@limit.test\"}"));
    }

    private ResultActions resend(String ip, String email) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/resend-verification")
                .header("X-Forwarded-For", ip)
                .header("X-Tenant-Id", shopId)
                .contentType(APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\"}"));
    }

    private static Role role(String key) {
        Role role = new Role();
        role.setId(UUID.randomUUID().toString());
        role.setBusinessId(null);
        role.setRoleKey(key);
        role.setName(key);
        role.setSystem(true);
        return role;
    }
}
