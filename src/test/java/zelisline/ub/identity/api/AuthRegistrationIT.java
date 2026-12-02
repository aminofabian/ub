package zelisline.ub.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import zelisline.ub.identity.application.NotificationService;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthRegistrationIT {

    /** Owner claim for the seeded shop; the first registration must send it (ADR 0069). */
    private String ownerClaim;

    @Autowired
    private zelisline.ub.tenancy.repository.BusinessOwnerClaimRepository businessOwnerClaimRepository;

    private static final String TENANT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String OWNER_ROLE_ID = "22222222-0000-0000-0000-000000000001";
    private static final String VIEWER_ROLE_ID = "22222222-0000-0000-0000-000000000005";

    private static final Pattern TOKEN_IN_LINK = Pattern.compile("token=([^&\\s\"']+)");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BusinessRepository businessRepository;

    @Autowired
    private zelisline.ub.identity.repository.RoleRepository roleRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private zelisline.ub.platform.application.PlatformAuthSettingsService platformAuthSettingsService;

    @MockitoBean
    private NotificationService notificationService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    @BeforeEach
    void seed() {
        userRepository.deleteAll();
        roleRepository.deleteAll();
        businessRepository.deleteAll();

        // A normal deployment: mail is deliverable, so the register response must
        // NOT carry the verification link unless the flag turns it on. Stated
        // explicitly because a Mockito mock returns `false` for the
        // NotificationService.canDeliverEmail() default, which would silently
        // put these tests on the no-mail degraded path.
        org.mockito.Mockito.when(notificationService.canDeliverEmail()).thenReturn(true);

        Business business = new Business();
        business.setId(TENANT);
        business.setName("Tenant A");
        business.setSlug("tenant-a-reg");
        businessRepository.save(business);
        ownerClaim = zelisline.ub.tenancy.support.OwnerClaimFixtures.issue(
                businessOwnerClaimRepository, TENANT);

        Role owner = new Role();
        owner.setId(OWNER_ROLE_ID);
        owner.setBusinessId(null);
        owner.setRoleKey("owner");
        owner.setName("Owner");
        owner.setSystem(true);
        roleRepository.save(owner);

        Role viewer = new Role();
        viewer.setId(VIEWER_ROLE_ID);
        viewer.setBusinessId(null);
        viewer.setRoleKey("viewer");
        viewer.setName("Viewer");
        viewer.setSystem(true);
        roleRepository.save(viewer);

        platformAuthSettingsService.update(
                new zelisline.ub.platform.api.dto.UpdatePlatformAuthSettingsRequest(true));
    }

    @Test
    void emailLookup_reportsRegistrationStatusForTenant() throws Exception {
        mockMvc.perform(post("/api/v1/auth/email-lookup")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"unknown@example.com"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registered").value(false));

        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"known@example.com","name":"Known User","password":"secretpass","ownerClaimToken":"%s"}
                                """.formatted(ownerClaim)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/auth/email-lookup")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"known@example.com"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.registered").value(true));
    }

    @Test
    void registerReturnsVerificationLinkWhenNoMailProviderCanDeliver() throws Exception {
        // The link-exposure flag is off (application-test.properties), but this
        // deployment cannot send mail at all. Returning null would leave the
        // account unreachable forever while the UI claimed an email was sent,
        // so the link comes back for the caller to show on screen.
        org.mockito.Mockito.when(notificationService.canDeliverEmail()).thenReturn(false);

        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"nomail@example.com","name":"No Mail","password":"secretpass","ownerClaimToken":"%s"}
                                """.formatted(ownerClaim)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("invited"))
                .andExpect(jsonPath("$.verificationUrl").isNotEmpty());
    }

    @Test
    void resendReturnsVerificationLinkWhenNoMailProviderCanDeliver() throws Exception {
        org.mockito.Mockito.when(notificationService.canDeliverEmail()).thenReturn(false);

        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"nomail-resend@example.com","name":"No Mail Resend","password":"secretpass","ownerClaimToken":"%s"}
                                """.formatted(ownerClaim)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/auth/resend-verification")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"nomail-resend@example.com"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verificationUrl").isNotEmpty());
    }

    @Test
    void registerOmitsVerificationLinkWhenMailIsDeliverable() throws Exception {
        // Same request, mail working and the flag off: the link must not be
        // exposed in the response.
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"mailok@example.com","name":"Mail Ok","password":"secretpass","ownerClaimToken":"%s"}
                                """.formatted(ownerClaim)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("invited"))
                .andExpect(jsonPath("$.verificationUrl").doesNotExist());
    }

    @Test
    void registerVerifyThenLogin() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"new@example.com","name":"New User","password":"secretpass","ownerClaimToken":"%s"}
                                """.formatted(ownerClaim)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("new@example.com"))
                .andExpect(jsonPath("$.status").value("invited"));

        assertThat(
                userRepository
                        .findByBusinessIdAndEmailAndDeletedAtIsNull(TENANT, "new@example.com")
                        .orElseThrow()
                        .getRoleId()
        ).isEqualTo(OWNER_ROLE_ID);

        mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"new@example.com","password":"secretpass"}
                                """))
                .andExpect(status().isForbidden());

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(notificationService).sendEmailVerificationEmail(anyString(), anyString(), bodyCaptor.capture());
        verify(notificationService).sendWelcomeEmail(
                org.mockito.ArgumentMatchers.eq("new@example.com"),
                org.mockito.ArgumentMatchers.contains("Welcome to Kiosk"),
                anyString());
        String emailBody = bodyCaptor.getValue();
        assertThat(emailBody).contains("Your verification code");
        String rawToken = extractToken(emailBody);

        mockMvc.perform(post("/api/v1/auth/verify-email")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("{\"token\":\"" + rawToken + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString());

        mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"new@example.com","password":"secretpass"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString());
    }

    @Test
    void registerVerifyWithInboxCodeThenLogin() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"otp@example.com","name":"Otp User","password":"secretpass","ownerClaimToken":"%s"}
                                """.formatted(ownerClaim)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("invited"));

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(notificationService).sendEmailVerificationEmail(anyString(), anyString(), bodyCaptor.capture());
        String otp = extractOtp(bodyCaptor.getValue());

        mockMvc.perform(post("/api/v1/auth/verify-email")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("{\"token\":\"" + otp + "\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/auth/verify-email")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(APPLICATION_JSON)
                        .content("{\"token\":\"" + otp + "\",\"email\":\"otp@example.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString());
    }

    private static String extractToken(String emailBody) {
        Matcher m = TOKEN_IN_LINK.matcher(emailBody);
        if (!m.find()) {
            throw new IllegalStateException("No token= in body: " + emailBody);
        }
        return m.group(1).trim();
    }

    private static final Pattern OTP_IN_BODY =
            Pattern.compile("data-verification-code=\"(\\d{6})\"");

    private static String extractOtp(String emailBody) {
        Matcher m = OTP_IN_BODY.matcher(emailBody);
        if (!m.find()) {
            throw new IllegalStateException("No 6-digit code in body: " + emailBody);
        }
        return m.group(1);
    }
}
