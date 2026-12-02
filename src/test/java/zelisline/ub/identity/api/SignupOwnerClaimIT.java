package zelisline.ub.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.identity.application.NotificationService;
import zelisline.ub.identity.domain.OAuthLoginState;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.EmailVerificationTokenRepository;
import zelisline.ub.identity.repository.OAuthLoginStateRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.platform.api.dto.UpdatePlatformAuthSettingsRequest;
import zelisline.ub.platform.application.PlatformAuthSettingsService;
import zelisline.ub.platform.application.PlatformIntegrationSettingsService;
import zelisline.ub.tenancy.repository.BusinessOwnerClaimRepository;
import zelisline.ub.tenancy.support.OwnerClaimFixtures;

/**
 * ADR 0069: the first registration at a self-serve shop must present the one-time
 * owner claim that {@code POST /public/host/onboard} returned; the 6-digit code has
 * an attempt cap.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.auth.email-verification-otp-max-attempts=3",
        "app.public.frontend-base-url=http://localhost:3000"
})
class SignupOwnerClaimIT {

    private static final String OWNER_ROLE_ID = "22222222-0000-0000-0000-0000000000a1";
    private static final String BUYER_ROLE_ID = "22222222-0000-0000-0000-0000000000a2";
    private static final Pattern OTP_IN_BODY = Pattern.compile("data-verification-code=\"(\\d{6})\"");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private RoleRepository roleRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private EmailVerificationTokenRepository emailVerificationTokenRepository;
    @Autowired private BusinessOwnerClaimRepository businessOwnerClaimRepository;
    @Autowired private OAuthLoginStateRepository oauthLoginStateRepository;
    @Autowired private PlatformAuthSettingsService platformAuthSettingsService;
    @Autowired private PlatformIntegrationSettingsService platformIntegrationSettingsService;

    @MockitoBean private NotificationService notificationService;

    @BeforeEach
    void seed() {
        emailVerificationTokenRepository.deleteAll();
        oauthLoginStateRepository.deleteAll();
        userRepository.deleteAll();
        roleRepository.deleteAll();
        org.mockito.Mockito.when(notificationService.canDeliverEmail()).thenReturn(true);
        roleRepository.save(role(OWNER_ROLE_ID, "owner"));
        roleRepository.save(role(BUYER_ROLE_ID, "buyer"));
        platformAuthSettingsService.update(new UpdatePlatformAuthSettingsRequest(true));
    }

    @Test
    void onboardReturnsClaimAndFirstRegistrationWithItBecomesOwner() throws Exception {
        Shop shop = onboard("Claim Happy");
        assertThat(shop.claim()).hasSizeGreaterThan(30);
        // Only the hash is stored.
        assertThat(businessOwnerClaimRepository.findAll())
                .noneMatch(c -> c.getTokenHash().equals(shop.claim()));

        register(shop.id(), "owner@claim.test", shop.claim()).andExpect(status().isCreated());

        assertThat(roleOf(shop.id(), "owner@claim.test")).isEqualTo(OWNER_ROLE_ID);
        // Later sign-ups at the shop are buyers and need no claim.
        register(shop.id(), "buyer@claim.test", null).andExpect(status().isCreated());
        assertThat(roleOf(shop.id(), "buyer@claim.test")).isEqualTo(BUYER_ROLE_ID);
    }

    @Test
    void firstRegistrationWithoutClaimIsRefused() throws Exception {
        Shop shop = onboard("Claim Missing");

        register(shop.id(), "squatter@claim.test", null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.title").value(
                        zelisline.ub.tenancy.application.BusinessOwnerClaimService.CLAIM_REQUIRED_MESSAGE));
        assertThat(userRepository.countByBusinessIdAndDeletedAtIsNull(shop.id())).isZero();

        // The real creator can still claim it.
        register(shop.id(), "creator@claim.test", shop.claim()).andExpect(status().isCreated());
        assertThat(roleOf(shop.id(), "creator@claim.test")).isEqualTo(OWNER_ROLE_ID);
    }

    @Test
    void wrongClaimIsRefused() throws Exception {
        Shop shop = onboard("Claim Wrong");
        register(shop.id(), "guess@claim.test", "not-the-token-" + shop.claim().substring(5))
                .andExpect(status().isForbidden());
        assertThat(userRepository.countByBusinessIdAndDeletedAtIsNull(shop.id())).isZero();
    }

    @Test
    void expiredClaimIsRefused() throws Exception {
        Shop shop = onboard("Claim Expired");
        String stale = OwnerClaimFixtures.issue(
                businessOwnerClaimRepository, shop.id(), Instant.now().minus(1, ChronoUnit.MINUTES));
        register(shop.id(), "late@claim.test", stale).andExpect(status().isForbidden());
    }

    @Test
    void usedClaimCannotBeReplayedOnceTheShopIsOwnerlessAgain() throws Exception {
        Shop shop = onboard("Claim Reuse");
        register(shop.id(), "first@claim.test", shop.claim()).andExpect(status().isCreated());

        // The owner is removed, so the shop is ownerless again: the spent token must not work twice.
        User first = userRepository
                .findByBusinessIdAndEmailAndDeletedAtIsNull(shop.id(), "first@claim.test").orElseThrow();
        first.setDeletedAt(Instant.now());
        userRepository.save(first);

        register(shop.id(), "replay@claim.test", shop.claim()).andExpect(status().isForbidden());
        assertThat(userRepository.countByBusinessIdAndDeletedAtIsNull(shop.id())).isZero();
    }

    @Test
    void anotherShopsClaimIsRefusedAndNotSpent() throws Exception {
        Shop mine = onboard("Claim Mine");
        Shop theirs = onboard("Claim Theirs");

        register(theirs.id(), "cross@claim.test", mine.claim()).andExpect(status().isForbidden());
        assertThat(userRepository.countByBusinessIdAndDeletedAtIsNull(theirs.id())).isZero();

        // The failed cross-shop attempt did not consume it.
        register(mine.id(), "owner@mine.test", mine.claim()).andExpect(status().isCreated());
        assertThat(roleOf(mine.id(), "owner@mine.test")).isEqualTo(OWNER_ROLE_ID);
    }

    @Test
    void googleSignUpStartAtOwnerlessShopNeedsTheClaimAndKeepsOnlyItsHash() throws Exception {
        platformIntegrationSettingsService.update(new zelisline.ub.platform.api.dto.UpdatePlatformIntegrationsRequest(
                null, null, null, null,
                null, null, null, null, null,
                null, null, null, null, null, null,
                null, null, null, null,
                null, null, null,
                null, null, null, null, null,
                true, "999790256759-test.apps.googleusercontent.com", "GOCSPX-test-secret-value"));
        Shop shop = onboard("Claim Google");
        Shop other = onboard("Claim Google Other");

        googleStart(shop.id(), null).andExpect(status().isForbidden());
        googleStart(shop.id(), other.claim()).andExpect(status().isForbidden());
        googleStart(shop.id(), shop.claim()).andExpect(status().isOk());

        List<OAuthLoginState> states = oauthLoginStateRepository.findAll();
        assertThat(states).hasSize(1);
        assertThat(states.get(0).getOnboardDraftJson())
                .contains("ownerClaimHash")
                .doesNotContain(shop.claim());
    }

    @Test
    void otpStopsWorkingAfterTheAttemptCap() throws Exception {
        Shop shop = onboard("Claim Otp");
        register(shop.id(), "otp@claim.test", shop.claim()).andExpect(status().isCreated());
        String otp = sentOtp();
        String wrong = otp.equals("000000") ? "111111" : "000000";

        for (int i = 0; i < 3; i++) {
            verifyOtp(shop.id(), "otp@claim.test", wrong).andExpect(status().isUnauthorized());
        }
        // Cap reached: even the right code is refused, with the same answer.
        verifyOtp(shop.id(), "otp@claim.test", otp).andExpect(status().isUnauthorized());
    }

    @Test
    void otpUnderTheCapStillVerifies() throws Exception {
        Shop shop = onboard("Claim Otp Ok");
        register(shop.id(), "otp-ok@claim.test", shop.claim()).andExpect(status().isCreated());
        String otp = sentOtp();
        String wrong = otp.equals("000000") ? "111111" : "000000";

        verifyOtp(shop.id(), "otp-ok@claim.test", wrong).andExpect(status().isUnauthorized());
        verifyOtp(shop.id(), "otp-ok@claim.test", otp)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString());
    }

    // --- helpers ---

    private record Shop(String id, String claim) {}

    private Shop onboard(String name) throws Exception {
        String body = mockMvc.perform(post("/api/v1/public/host/onboard")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of(
                                "name", name, "host", "kiosk.localhost"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tenantId").isString())
                .andExpect(jsonPath("$.slug").isString())
                .andExpect(jsonPath("$.ownerClaimToken").isString())
                .andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(body);
        return new Shop(json.get("tenantId").asText(), json.get("ownerClaimToken").asText());
    }

    private org.springframework.test.web.servlet.ResultActions register(
            String businessId, String email, String claim) throws Exception {
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("email", email);
        payload.put("name", "Signup Person");
        payload.put("password", "secretpass");
        if (claim != null) {
            payload.put("ownerClaimToken", claim);
        }
        return mockMvc.perform(post("/api/v1/auth/register")
                .header("X-Tenant-Id", businessId)
                .contentType(APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(payload)));
    }

    private org.springframework.test.web.servlet.ResultActions googleStart(
            String businessId, String claim) throws Exception {
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("intent", "sign_up");
        payload.put("next", "/business");
        payload.put("businessId", businessId);
        if (claim != null) {
            payload.put("ownerClaimToken", claim);
        }
        return mockMvc.perform(post("/api/v1/auth/oauth/google/start")
                .contentType(APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(payload)));
    }

    private org.springframework.test.web.servlet.ResultActions verifyOtp(
            String businessId, String email, String code) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/verify-email")
                .header("X-Tenant-Id", businessId)
                .contentType(APPLICATION_JSON)
                .content("{\"token\":\"" + code + "\",\"email\":\"" + email + "\"}"));
    }

    private String sentOtp() {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(notificationService, atLeastOnce()).sendEmailVerificationEmail(anyString(), anyString(), body.capture());
        Matcher m = OTP_IN_BODY.matcher(body.getValue());
        if (!m.find()) {
            throw new IllegalStateException("No 6-digit code in verification email");
        }
        return m.group(1);
    }

    private String roleOf(String businessId, String email) {
        return userRepository.findByBusinessIdAndEmailAndDeletedAtIsNull(businessId, email)
                .orElseThrow()
                .getRoleId();
    }

    private static Role role(String id, String key) {
        Role role = new Role();
        role.setId(id);
        role.setBusinessId(null);
        role.setRoleKey(key);
        role.setName(key);
        role.setSystem(true);
        return role;
    }
}
