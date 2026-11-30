package zelisline.ub.workrecord.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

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
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.notifications.NotificationTypes;
import zelisline.ub.notifications.repository.NotificationRepository;
import zelisline.ub.platform.pageseal.domain.PageSealScopes;
import zelisline.ub.platform.pageseal.domain.PageSealUnlock;
import zelisline.ub.platform.pageseal.repository.PageSealUnlockRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;
import zelisline.ub.workrecord.repository.StaffCvProfileRepository;
import zelisline.ub.workrecord.repository.StaffReferenceRepository;

/** ADR 0063: private work record + CV data, and references from an owner/admin. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class WorkRecordIT {

    private static final String TENANT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaa063";
    private static final String OTHER_TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbb063";
    private static final String P_USERS_UPDATE = "11111111-0000-0000-0000-000000000631";
    private static final String ADMIN_ROLE = "22222222-0000-0000-0000-000000000631";
    private static final String STAFF_ROLE = "22222222-0000-0000-0000-000000000632";

    @Autowired private MockMvc mockMvc;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private PageSealUnlockRepository unlockRepository;
    @Autowired private StaffCvProfileRepository cvRepository;
    @Autowired private StaffReferenceRepository referenceRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User owner;
    private User staff;
    private User coworker;
    private User otherOwner;

    @BeforeEach
    void seed() {
        referenceRepository.deleteAll();
        cvRepository.deleteAll();
        unlockRepository.deleteAll();
        notificationRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();

        business(TENANT, "Palmart Ruiru", "palmart-ruiru");
        business(OTHER_TENANT, "Other Shop", "other-shop-063");
        Permission p = new Permission();
        p.setId(P_USERS_UPDATE);
        p.setPermissionKey("users.update");
        p.setDescription("users.update");
        permissionRepository.save(p);
        role(ADMIN_ROLE, "Owner", true);
        role(STAFF_ROLE, "Cashier", false);

        owner = user(TENANT, "owner@ref.test", "Amina Owner", ADMIN_ROLE, "254711000001");
        staff = user(TENANT, "staff@ref.test", "Wanjiru", STAFF_ROLE, "254722000002");
        coworker = user(TENANT, "co@ref.test", "Coworker", STAFF_ROLE, null);
        otherOwner = user(OTHER_TENANT, "owner@other.test", "Other Owner", ADMIN_ROLE, null);
        unlock(staff);
    }

    @Test
    void workProfile_isLocked_untilTheProfileCode() throws Exception {
        mockMvc.perform(as(get("/api/v1/me/work-profile"), coworker))
                .andExpect(status().isLocked());
        mockMvc.perform(as(get("/api/v1/me/references"), coworker))
                .andExpect(status().isLocked());
    }

    @Test
    void workProfile_showsFacts_andSavesWhatTheyAdd() throws Exception {
        mockMvc.perform(as(get("/api/v1/me/work-profile"), staff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facts.shopName").value("Palmart Ruiru"))
                .andExpect(jsonPath("$.facts.roleName").value("Cashier"))
                .andExpect(jsonPath("$.facts.shiftsWorked").value(0))
                .andExpect(jsonPath("$.skills.length()").value(0));

        mockMvc.perform(as(put("/api/v1/me/work-profile"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"headline":"Cashier, 2 years","summary":"Fast and careful.",
                                 "skills":["M-Pesa"," Customer care ","M-Pesa",""],
                                 "experience":[{"role":"Shop attendant","place":"Kamau Stores","from":"2023-01","to":"2024-06"},{"role":"","place":""}],
                                 "education":[{"course":"KCSE","school":"Ruiru High","year":"2022"}]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.headline").value("Cashier, 2 years"))
                .andExpect(jsonPath("$.skills.length()").value(2))
                .andExpect(jsonPath("$.skills[1]").value("Customer care"))
                .andExpect(jsonPath("$.experience.length()").value(1))
                .andExpect(jsonPath("$.education[0].school").value("Ruiru High"));
    }

    @Test
    void workProfile_rejectsTooManySkills() throws Exception {
        StringBuilder skills = new StringBuilder();
        for (int i = 0; i < 21; i++) {
            skills.append(i == 0 ? "" : ",").append("\"s").append(i).append('"');
        }
        mockMvc.perform(as(put("/api/v1/me/work-profile"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"skills\":[" + skills + "]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reference_requestWriteAndAddToCv() throws Exception {
        mockMvc.perform(as(get("/api/v1/me/references/referees"), staff))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(owner.getId()));

        String created = mockMvc.perform(as(post("/api/v1/me/references"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refereeUserId\":\"" + owner.getId() + "\",\"note\":\"Applying at a supermarket\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("requested"))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(created, "$.id");
        assertThat(notificationRepository.findByBusinessIdAndUserIdOrderByCreatedAtDesc(TENANT, owner.getId()))
                .anyMatch(n -> NotificationTypes.STAFF_REFERENCE_REQUESTED.equals(n.getType()));

        mockMvc.perform(as(post("/api/v1/me/references"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refereeUserId\":\"" + owner.getId() + "\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(as(patch("/api/v1/me/references/" + id), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"includeOnCv\":true}"))
                .andExpect(status().isConflict());

        mockMvc.perform(as(get("/api/v1/reference-requests"), owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].staffName").value("Wanjiru"))
                .andExpect(jsonPath("$[0].requestNote").value("Applying at a supermarket"));

        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/write"), owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Wanjiru was honest and on time for every shift.\",\"refereeTitle\":\"Owner\",\"shareContact\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("written"));
        assertThat(notificationRepository.findByBusinessIdAndUserIdOrderByCreatedAtDesc(TENANT, staff.getId()))
                .anyMatch(n -> NotificationTypes.STAFF_REFERENCE_WRITTEN.equals(n.getType()));

        mockMvc.perform(as(patch("/api/v1/me/references/" + id), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"includeOnCv\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(as(get("/api/v1/me/references"), staff))
                .andExpect(jsonPath("$[0].referenceText").value("Wanjiru was honest and on time for every shift."))
                .andExpect(jsonPath("$[0].refereeName").value("Amina Owner"))
                .andExpect(jsonPath("$[0].refereePhone").value("254711000001"))
                .andExpect(jsonPath("$[0].includeOnCv").value(true));
    }

    @Test
    void reference_contactIsHidden_unlessTheRefereeSharesIt() throws Exception {
        String id = request(staff, owner);
        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/write"), owner)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"A reliable cashier who handled cash carefully.\",\"shareContact\":false}"));
        mockMvc.perform(as(get("/api/v1/me/references"), staff))
                .andExpect(jsonPath("$[0].refereePhone").doesNotExist())
                .andExpect(jsonPath("$[0].refereeEmail").doesNotExist());
    }

    @Test
    void reference_onlyFromAnOwnerOrAdmin_andNeverYourself() throws Exception {
        mockMvc.perform(as(post("/api/v1/me/references"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refereeUserId\":\"" + coworker.getId() + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(post("/api/v1/me/references"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refereeUserId\":\"" + staff.getId() + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(post("/api/v1/me/references"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refereeUserId\":\"" + otherOwner.getId() + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void referee_canDecline_onceAnswerIsFinal() throws Exception {
        String id = request(staff, owner);
        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/decline"), owner))
                .andExpect(status().isNoContent());
        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/write"), owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Changed my mind, here is a reference.\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(as(get("/api/v1/me/references"), staff))
                .andExpect(jsonPath("$[0].status").value("declined"));
    }

    @Test
    void otherTenant_andNonReferee_cannotSeeOrWrite() throws Exception {
        String id = request(staff, owner);
        mockMvc.perform(as(get("/api/v1/reference-requests"), otherOwner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/write"), otherOwner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Not my staff but writing anyway.\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(as(get("/api/v1/reference-requests"), coworker))
                .andExpect(status().isForbidden());
        unlock(coworker);
        mockMvc.perform(as(post("/api/v1/me/references/" + id + "/withdraw"), coworker))
                .andExpect(status().isNotFound());
    }

    @Test
    void reference_textMustBeMeaningful() throws Exception {
        String id = request(staff, owner);
        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/write"), owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"ok\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void refereeEditing_takesTheReferenceOffTheCv_untilTheyLookAgain() throws Exception {
        String id = request(staff, owner);
        write(id, "Wanjiru was honest and on time for every shift.");
        mockMvc.perform(as(patch("/api/v1/me/references/" + id), staff)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"includeOnCv\":true}"));
        write(id, "On reflection, Wanjiru was often late for shifts.");
        mockMvc.perform(as(get("/api/v1/me/references"), staff))
                .andExpect(jsonPath("$[0].includeOnCv").value(false))
                .andExpect(jsonPath("$[0].referenceText").value("On reflection, Wanjiru was often late for shifts."));
        assertThat(notificationRepository.findByBusinessIdAndUserIdOrderByCreatedAtDesc(TENANT, staff.getId())
                .stream().filter(n -> NotificationTypes.STAFF_REFERENCE_WRITTEN.equals(n.getType())).count())
                .isEqualTo(2);
    }

    @Test
    void afterADecline_theSameRefereeCannotBeAskedRightAway() throws Exception {
        String id = request(staff, owner);
        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/decline"), owner));
        mockMvc.perform(as(post("/api/v1/me/references"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refereeUserId\":\"" + owner.getId() + "\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void workProfile_rejectsOverlongJobFields() throws Exception {
        mockMvc.perform(as(put("/api/v1/me/work-profile"), staff)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"experience\":[{\"role\":\"Cashier\",\"place\":\"Shop\",\"from\":\"January 2023 to June 2024\"}]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reference_paddedWithSpaces_isTooShort() throws Exception {
        String id = request(staff, owner);
        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/write"), owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"ok                       \"}"))
                .andExpect(status().isBadRequest());
    }

    private void write(String id, String text) throws Exception {
        mockMvc.perform(as(post("/api/v1/reference-requests/" + id + "/write"), owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"" + text + "\"}"))
                .andExpect(status().isOk());
    }

    private String request(User who, User referee) throws Exception {
        String body = mockMvc.perform(as(post("/api/v1/me/references"), who)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refereeUserId\":\"" + referee.getId() + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    /** Header-authenticated tests have no session; the lock falls back to "user:" + id. */
    private void unlock(User u) {
        PageSealUnlock unlock = new PageSealUnlock();
        unlock.setScope(PageSealScopes.STAFF_PROFILE);
        unlock.setSubjectId("user:" + u.getId());
        unlock.setTokenHash(Long.toHexString(System.nanoTime()) + u.getId().substring(0, 8));
        unlock.setExpiresAt(Instant.now().plus(1, ChronoUnit.HOURS));
        unlockRepository.save(unlock);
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

    private void role(String id, String name, boolean canUpdateUsers) {
        Role r = new Role();
        r.setId(id);
        r.setRoleKey(name.toLowerCase() + "_063_it");
        r.setName(name);
        r.setSystem(true);
        roleRepository.save(r);
        if (canUpdateUsers) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(id, P_USERS_UPDATE));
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
