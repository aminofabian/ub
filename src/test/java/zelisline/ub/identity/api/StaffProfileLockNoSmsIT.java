package zelisline.ub.identity.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.platform.pageseal.repository.PageSealChallengeRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/** Without SMS set up, the profile code is refused, never handed back in the response (ADR 0061). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.staff-profile-lock.return-otp-when-stubbed=false"
})
class StaffProfileLockNoSmsIT {

    private static final String TENANT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaab061";
    private static final String ROLE = "22222222-0000-0000-0000-000000000619";

    @Autowired private MockMvc mockMvc;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PageSealChallengeRepository challengeRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User staff;

    @BeforeEach
    void seed() {
        challengeRepository.deleteAll();
        userRepository.deleteAll();
        roleRepository.deleteAll();
        businessRepository.deleteAll();
        Business b = new Business();
        b.setId(TENANT);
        b.setName("No SMS Shop");
        b.setSlug("no-sms-shop");
        businessRepository.save(b);
        Role r = new Role();
        r.setId(ROLE);
        r.setRoleKey("no_sms_staff_it");
        r.setName("Staff");
        r.setSystem(true);
        roleRepository.save(r);
        staff = new User();
        staff.setBusinessId(TENANT);
        staff.setEmail("staff@nosms.test");
        staff.setName("Staff");
        staff.setRoleId(ROLE);
        staff.setPhone("254722123456");
        staff.setStatus(UserStatus.ACTIVE);
        staff.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        staff = userRepository.save(staff);
    }

    @Test
    void sendCode_withoutSms_isRefused_andNoCodeIsReturned() throws Exception {
        mockMvc.perform(post("/api/v1/me/profile-lock/send-code")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, staff.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.devCode").doesNotExist());
    }
}
