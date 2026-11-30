package zelisline.ub.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;

import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.domain.StaffPhoneRequest;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.StaffPhoneRequestRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.notifications.NotificationTypes;
import zelisline.ub.notifications.repository.NotificationRepository;
import zelisline.ub.payroll.repository.StaffProfileRepository;
import zelisline.ub.platform.pageseal.repository.PageSealChallengeRepository;
import zelisline.ub.platform.pageseal.repository.PageSealUnlockRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/** ADR 0061: "My profile" behind an SMS code; self-entered phones wait for an approver. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.staff-profile-lock.return-otp-when-stubbed=true"
})
class StaffProfileLockIT {

    private static final String TENANT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaa061";
    private static final String OTHER_TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbb061";
    private static final String P_USERS_UPDATE = "11111111-0000-0000-0000-000000000611";
    private static final String P_PAY_SELF = "11111111-0000-0000-0000-000000000612";
    private static final String ADMIN_ROLE = "22222222-0000-0000-0000-000000000611";
    private static final String STAFF_ROLE = "22222222-0000-0000-0000-000000000612";

    @Autowired private MockMvc mockMvc;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private StaffPhoneRequestRepository staffPhoneRequestRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private StaffProfileRepository staffProfileRepository;
    @Autowired private PageSealChallengeRepository challengeRepository;
    @Autowired private PageSealUnlockRepository unlockRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User admin;
    private User staff;
    private User otherTenantAdmin;

    @BeforeEach
    void seed() {
        unlockRepository.deleteAll();
        challengeRepository.deleteAll();
        notificationRepository.deleteAll();
        staffPhoneRequestRepository.deleteAll();
        staffProfileRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();

        business(TENANT, "Lock Shop", "lock-shop");
        business(OTHER_TENANT, "Other Shop", "other-shop");
        permission(P_USERS_UPDATE, "users.update");
        permission(P_PAY_SELF, "payroll.self.read");
        role(ADMIN_ROLE, "lock_admin_it", P_USERS_UPDATE, P_PAY_SELF);
        role(STAFF_ROLE, "lock_staff_it", P_PAY_SELF);

        admin = user(TENANT, "admin@lock.test", "Admin", ADMIN_ROLE, "0711000001");
        staff = user(TENANT, "staff@lock.test", "Wanjiru", STAFF_ROLE, null);
        otherTenantAdmin = user(OTHER_TENANT, "admin@other.test", "Other", ADMIN_ROLE, "0711000009");
    }

    @Test
    void staffWithoutPhone_isLocked_andCannotGetACode() throws Exception {
        mockMvc.perform(as(get("/api/v1/me/profile-lock"), staff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(false))
                .andExpect(jsonPath("$.hasPhone").value(false));

        mockMvc.perform(as(post("/api/v1/me/profile-lock/send-code"), staff))
                .andExpect(status().isConflict());

        mockMvc.perform(as(get("/api/v1/payroll/me"), staff))
                .andExpect(status().isLocked());
    }

    @Test
    void selfEnteredPhone_waitsForApproval_thenUnlocksWithCode() throws Exception {
        mockMvc.perform(as(post("/api/v1/me/phone-request"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"0722 123 456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("pending"))
                .andExpect(jsonPath("$.phoneHint").value("••• ••• 3456"));

        assertThat(userRepository.findById(staff.getId()).orElseThrow().getPhone()).isNull();
        assertThat(notificationRepository.findByBusinessIdAndUserIdOrderByCreatedAtDesc(TENANT, admin.getId()))
                .anyMatch(n -> NotificationTypes.STAFF_PHONE_REQUESTED.equals(n.getType()));

        mockMvc.perform(as(get("/api/v1/me/profile-lock"), staff))
                .andExpect(jsonPath("$.hasPhone").value(false))
                .andExpect(jsonPath("$.pendingPhoneHint").value("••• ••• 3456"));

        String body = mockMvc.perform(as(get("/api/v1/staff-phone-requests"), admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].phone").value("254722123456"))
                .andReturn().getResponse().getContentAsString();
        String requestId = JsonPath.read(body, "$[0].id");

        mockMvc.perform(as(post("/api/v1/staff-phone-requests/" + requestId + "/approve"), admin))
                .andExpect(status().isNoContent());
        assertThat(userRepository.findById(staff.getId()).orElseThrow().getPhone()).isEqualTo("254722123456");

        String sent = mockMvc.perform(as(post("/api/v1/me/profile-lock/send-code"), staff))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String code = JsonPath.read(sent, "$.devCode");

        mockMvc.perform(as(post("/api/v1/me/profile-lock/unlock"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(as(post("/api/v1/me/profile-lock/unlock"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unlocked").value(true));

        mockMvc.perform(as(get("/api/v1/me/profile-lock"), staff))
                .andExpect(jsonPath("$.unlocked").value(true));
        mockMvc.perform(as(get("/api/v1/payroll/me"), staff))
                .andExpect(status().isOk());

        // The code is single use.
        mockMvc.perform(as(post("/api/v1/me/profile-lock/unlock"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patchMe_withPhone_doesNotChangeItDirectly() throws Exception {
        mockMvc.perform(as(patch("/api/v1/me"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"0733 000 111\"}"))
                .andExpect(status().isOk());
        assertThat(userRepository.findById(staff.getId()).orElseThrow().getPhone()).isNull();
        assertThat(staffPhoneRequestRepository.findByBusinessIdAndUserIdAndStatus(
                TENANT, staff.getId(), StaffPhoneRequest.STATUS_PENDING)).hasSize(1);
    }

    @Test
    void soleApprover_ownNumberAppliesAtOnce() throws Exception {
        // Only the admin can approve, so the admin's own new number has nobody else to wait for.
        mockMvc.perform(as(post("/api/v1/me/phone-request"), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"0799 555 444\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("applied"));
        assertThat(userRepository.findById(admin.getId()).orElseThrow().getPhone()).isEqualTo("254799555444");
    }

    @Test
    void approverCannotApproveTheirOwnRequest_whenSomeoneElseCan() throws Exception {
        User secondAdmin = user(TENANT, "admin2@lock.test", "Second", ADMIN_ROLE, "0711000002");
        String body = mockMvc.perform(as(post("/api/v1/me/phone-request"), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"0799 555 444\"}"))
                .andExpect(jsonPath("$.status").value("pending"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("254799555444");
        String requestId = staffPhoneRequestRepository.findByBusinessIdAndUserIdAndStatus(
                TENANT, admin.getId(), StaffPhoneRequest.STATUS_PENDING).getFirst().getId();

        mockMvc.perform(as(post("/api/v1/staff-phone-requests/" + requestId + "/approve"), admin))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(post("/api/v1/staff-phone-requests/" + requestId + "/approve"), secondAdmin))
                .andExpect(status().isNoContent());
        mockMvc.perform(as(post("/api/v1/staff-phone-requests/" + requestId + "/approve"), secondAdmin))
                .andExpect(status().isConflict());
    }

    @Test
    void otherTenant_cannotSeeOrApprove() throws Exception {
        mockMvc.perform(as(post("/api/v1/me/phone-request"), staff)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"0722 123 456\"}"));
        String requestId = staffPhoneRequestRepository.findByBusinessIdAndUserIdAndStatus(
                TENANT, staff.getId(), StaffPhoneRequest.STATUS_PENDING).getFirst().getId();

        mockMvc.perform(as(get("/api/v1/staff-phone-requests"), otherTenantAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(as(post("/api/v1/staff-phone-requests/" + requestId + "/approve"), otherTenantAdmin))
                .andExpect(status().isNotFound());
        assertThat(userRepository.findById(staff.getId()).orElseThrow().getPhone()).isNull();
    }

    @Test
    void staffWithoutUsersUpdate_cannotListOrApprove() throws Exception {
        mockMvc.perform(as(get("/api/v1/staff-phone-requests"), staff))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(post("/api/v1/staff-phone-requests/x/approve"), staff))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidOrBlankPhone_isRejected() throws Exception {
        mockMvc.perform(as(post("/api/v1/me/phone-request"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"12345\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(patch("/api/v1/me"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void adminEditOfPhone_countsAsApproved() throws Exception {
        mockMvc.perform(as(patch("/api/v1/users/" + staff.getId()), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"254722999888\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(as(get("/api/v1/me/profile-lock"), staff))
                .andExpect(jsonPath("$.hasPhone").value(true))
                .andExpect(jsonPath("$.phoneHint").value("••• ••• 9888"));
    }

    @Test
    void wrongCodes_lockTheCode_afterFiveTries() throws Exception {
        mockMvc.perform(as(post("/api/v1/me/profile-lock/send-code"), admin)).andExpect(status().isOk());
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(as(post("/api/v1/me/profile-lock/unlock"), admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"000000\"}"))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(as(post("/api/v1/me/profile-lock/unlock"), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void codesPerHour_areCapped() throws Exception {
        for (int i = 0; i < 5; i++) {
            challengeRepository.findAll().forEach(c -> {
                c.setLastSentAt(java.time.Instant.now().minusSeconds(120));
                challengeRepository.save(c);
            });
            mockMvc.perform(as(post("/api/v1/me/profile-lock/send-code"), admin)).andExpect(status().isOk());
        }
        challengeRepository.findAll().forEach(c -> {
            c.setLastSentAt(java.time.Instant.now().minusSeconds(120));
            challengeRepository.save(c);
        });
        mockMvc.perform(as(post("/api/v1/me/profile-lock/send-code"), admin))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void adminEditingTheirOwnPhone_onUsersPage_stillNeedsAnotherApprover() throws Exception {
        user(TENANT, "admin2@lock.test", "Second", ADMIN_ROLE, "0711000002");
        mockMvc.perform(as(patch("/api/v1/users/" + admin.getId()), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"0799 555 444\"}"))
                .andExpect(status().isOk());
        assertThat(userRepository.findById(admin.getId()).orElseThrow().getPhone()).isEqualTo("0711000001");
        assertThat(staffPhoneRequestRepository.findByBusinessIdAndUserIdAndStatus(
                TENANT, admin.getId(), StaffPhoneRequest.STATUS_PENDING)).hasSize(1);
    }

    @Test
    void staffRequest_waits_evenWhenNoApproverIsActive() throws Exception {
        admin.setStatus(UserStatus.SUSPENDED);
        userRepository.save(admin);
        mockMvc.perform(as(post("/api/v1/me/phone-request"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"0722 123 456\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("pending"));
        assertThat(userRepository.findById(staff.getId()).orElseThrow().getPhone()).isNull();
    }

    @Test
    void adminSettingAPhone_closesTheOlderPendingRequest() throws Exception {
        mockMvc.perform(as(post("/api/v1/me/phone-request"), staff)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"phone\":\"0722 123 456\"}"));
        mockMvc.perform(as(patch("/api/v1/users/" + staff.getId()), admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"254722999888\"}"))
                .andExpect(status().isOk());
        assertThat(staffPhoneRequestRepository.findByBusinessIdAndUserIdAndStatus(
                TENANT, staff.getId(), StaffPhoneRequest.STATUS_PENDING)).isEmpty();
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder b, User u) {
        return b.header("X-Tenant-Id", u.getBusinessId())
                .header(TestAuthenticationFilter.HEADER_USER_ID, u.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, u.getRoleId());
    }

    private void business(String id, String name, String slug) {
        Business b = new Business();
        b.setId(id);
        b.setName(name);
        b.setSlug(slug);
        businessRepository.save(b);
    }

    private void permission(String id, String key) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(key);
        permissionRepository.save(p);
    }

    private void role(String id, String key, String... permissionIds) {
        Role r = new Role();
        r.setId(id);
        r.setBusinessId(null);
        r.setRoleKey(key);
        r.setName(key);
        r.setSystem(true);
        roleRepository.save(r);
        for (String pid : permissionIds) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(id, pid));
            rolePermissionRepository.save(rp);
        }
    }

    private User user(String businessId, String email, String name, String roleId, String phone) {
        User u = new User();
        u.setBusinessId(businessId);
        u.setEmail(email);
        u.setName(name);
        u.setRoleId(roleId);
        u.setPhone(phone);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return userRepository.save(u);
    }
}
