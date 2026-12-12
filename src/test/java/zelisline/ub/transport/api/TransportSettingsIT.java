package zelisline.ub.transport.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.transport.repository.TransportSettingsRepository;

/**
 * Transport settings and setup status (milestone M1): a transport tenant can read and save its
 * settings, a manager may read but not change them, a retail tenant cannot call the endpoints at
 * all, and one business can never see another's settings.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class TransportSettingsIT {

    private static final String TENANT = "7a1e0000-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    private static final String OTHER = "7a1e0000-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    private static final String RETAIL = "7a1e0000-cccc-4ccc-8ccc-cccccccccccc";
    private static final String ROLE_OWNER = "7a1e2222-2222-4222-8222-222222222201";
    private static final String ROLE_MANAGER = "7a1e2222-2222-4222-8222-222222222202";
    private static final String ROLE_CASHIER = "7a1e2222-2222-4222-8222-222222222203";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private BusinessRepository businessRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private PermissionRepository permissionRepository;
    @Autowired
    private RolePermissionRepository rolePermissionRepository;
    @Autowired
    private TransportSettingsRepository settingsRepository;

    private User owner;
    private User manager;
    private User cashier;
    private User otherOwner;
    private User retailOwner;

    @BeforeEach
    void seed() {
        settingsRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();

        business(TENANT, "matatu-fleet", "transport");
        business(OTHER, "other-fleet", "transport");
        business(RETAIL, "a-shop", "mixed-shop");

        role(ROLE_OWNER, "owner");
        role(ROLE_MANAGER, "manager");
        role(ROLE_CASHIER, "cashier");

        // One permission row per key (the key is unique), granted to whichever roles hold it.
        for (String key : List.of("transport.fleet.read", "transport.fleet.manage",
                "transport.routes.manage", "transport.trips.dispatch", "transport.collections.declare",
                "transport.collections.verify", "transport.remit", "transport.reports.read",
                "transport.settings.manage")) {
            key(key);
        }
        // A manager may read but not change settings (scope §8).
        grant(ROLE_OWNER, "transport.fleet.read");
        grant(ROLE_OWNER, "transport.fleet.manage");
        grant(ROLE_OWNER, "transport.routes.manage");
        grant(ROLE_OWNER, "transport.trips.dispatch");
        grant(ROLE_OWNER, "transport.collections.declare");
        grant(ROLE_OWNER, "transport.collections.verify");
        grant(ROLE_OWNER, "transport.remit");
        grant(ROLE_OWNER, "transport.reports.read");
        grant(ROLE_OWNER, "transport.settings.manage");
        grant(ROLE_MANAGER, "transport.fleet.read");
        grant(ROLE_CASHIER, "transport.collections.declare");

        owner = user(TENANT, "owner@fleet.test", "Owner", ROLE_OWNER);
        manager = user(TENANT, "manager@fleet.test", "Manager", ROLE_MANAGER);
        cashier = user(TENANT, "conductor@fleet.test", "Conductor", ROLE_CASHIER);
        otherOwner = user(OTHER, "owner@other-fleet.test", "Other owner", ROLE_OWNER);
        retailOwner = user(RETAIL, "owner@shop.test", "Shop owner", ROLE_OWNER);
    }

    @Test
    void defaultsAreSafeOnAFirstRead() throws Exception {
        mockMvc.perform(as(get("/api/v1/transport/settings"), TENANT, owner, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dayStartsAtMinute").value(0))
                .andExpect(jsonPath("$.targetModel").value("NONE"))
                // Revenue posts on a verified collection, not on a crew's declaration (scope §3.3).
                .andExpect(jsonPath("$.collectionsRequireVerification").value(true))
                .andExpect(jsonPath("$.blockDispatchOnExpiredDocument").value(false))
                .andExpect(jsonPath("$.defaultTransportCategory").value(nullValue()));

        // Reading never creates the row: a tenant that has changed nothing owns nothing yet.
        assertThat(settingsRepository.findAll()).isEmpty();
    }

    @Test
    void settingsAreSavedAndReadBack() throws Exception {
        MvcResult saved = mockMvc.perform(as(patch("/api/v1/transport/settings"), TENANT, owner, ROLE_OWNER)
                        .content("{\"dayStartsAtMinute\":240,\"targetModel\":\"FIXED_DAILY\","
                                + "\"defaultCrewTarget\":20000,\"collectionsRequireVerification\":true,"
                                + "\"defaultTransportCategory\":\"MATATU\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dayStartsAtMinute").value(240))
                .andExpect(jsonPath("$.targetModel").value("FIXED_DAILY"))
                .andExpect(jsonPath("$.defaultTransportCategory").value("MATATU"))
                .andReturn();
        JsonNode savedBody = objectMapper.readTree(saved.getResponse().getContentAsString());
        assertThat(savedBody.get("defaultCrewTarget").decimalValue()).isEqualByComparingTo("20000");

        mockMvc.perform(as(get("/api/v1/transport/settings"), TENANT, owner, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dayStartsAtMinute").value(240))
                .andExpect(jsonPath("$.defaultTransportCategory").value("MATATU"));
    }

    @Test
    void aNullFieldLeavesTheSettingAloneAndAnEmptyCategoryClearsIt() throws Exception {
        patchSettings(TENANT, owner, ROLE_OWNER, "{\"dayStartsAtMinute\":240,\"defaultTransportCategory\":\"COACH\"}");

        mockMvc.perform(as(patch("/api/v1/transport/settings"), TENANT, owner, ROLE_OWNER)
                        .content("{\"defaultTransportCategory\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dayStartsAtMinute").value(240))
                .andExpect(jsonPath("$.defaultTransportCategory").value(nullValue()));
    }

    @Test
    void outOfRangeValuesAreRefused() throws Exception {
        mockMvc.perform(as(patch("/api/v1/transport/settings"), TENANT, owner, ROLE_OWNER)
                        .content("{\"dayStartsAtMinute\":1500}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(patch("/api/v1/transport/settings"), TENANT, owner, ROLE_OWNER)
                        .content("{\"defaultCrewCommissionPercent\":101}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(patch("/api/v1/transport/settings"), TENANT, owner, ROLE_OWNER)
                        .content("{\"defaultTransportCategory\":\"HELICOPTER\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aManagerMayReadSettingsButNotChangeThem() throws Exception {
        mockMvc.perform(as(get("/api/v1/transport/settings"), TENANT, manager, ROLE_MANAGER))
                .andExpect(status().isOk());
        mockMvc.perform(as(patch("/api/v1/transport/settings"), TENANT, manager, ROLE_MANAGER)
                        .content("{\"dayStartsAtMinute\":240}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void aConductorCannotReachSettings() throws Exception {
        mockMvc.perform(as(get("/api/v1/transport/settings"), TENANT, cashier, ROLE_CASHIER))
                .andExpect(status().isForbidden());
    }

    @Test
    void aRetailTenantHasNoTransportEndpoints() throws Exception {
        mockMvc.perform(as(get("/api/v1/transport/settings"), RETAIL, retailOwner, ROLE_OWNER))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(get("/api/v1/transport/setup-status"), RETAIL, retailOwner, ROLE_OWNER))
                .andExpect(status().isForbidden());
    }

    @Test
    void anotherBusinessNeverSeesThisOnesSettings() throws Exception {
        patchSettings(TENANT, owner, ROLE_OWNER, "{\"dayStartsAtMinute\":240}");
        patchSettings(OTHER, otherOwner, ROLE_OWNER, "{\"dayStartsAtMinute\":60}");

        mockMvc.perform(as(get("/api/v1/transport/settings"), OTHER, otherOwner, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dayStartsAtMinute").value(60));

        mockMvc.perform(as(get("/api/v1/transport/settings"), TENANT, owner, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dayStartsAtMinute").value(240));
    }

    @Test
    void setupStatusNamesTheStepsInOrder() throws Exception {
        MvcResult result = mockMvc.perform(as(get("/api/v1/transport/setup-status"), TENANT, owner, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ready").value(false))
                .andExpect(jsonPath("$.steps[*].key", contains("fleet", "routes", "fares", "crew")))
                .andExpect(jsonPath("$.steps[*].done", contains(false, false, false, false)))
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("steps").get(0).get("label").asText()).isNotBlank();
    }

    // ------------------------------------------------------------------ helpers

    private void patchSettings(String tenant, User user, String roleId, String body) throws Exception {
        mockMvc.perform(as(patch("/api/v1/transport/settings"), tenant, user, roleId).content(body))
                .andExpect(status().isOk());
    }

    private static MockHttpServletRequestBuilder as(
            MockHttpServletRequestBuilder builder, String tenant, User user, String roleId) {
        return builder
                .header("X-Tenant-Id", tenant)
                .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, roleId)
                .contentType(APPLICATION_JSON);
    }

    private void business(String id, String slug, String... formats) {
        Business business = new Business();
        business.setId(id);
        business.setName(slug);
        business.setSlug(slug);
        String storeTypes = String.join("\",\"", List.of(formats));
        business.setSettings("{\"profile\":{\"storeTypes\":[\"" + storeTypes + "\"]}}");
        businessRepository.save(business);
    }

    private void role(String id, String key) {
        Role role = new Role();
        role.setId(id);
        role.setBusinessId(null);
        role.setRoleKey(key);
        role.setName(key);
        role.setSystem(true);
        roleRepository.save(role);
    }

    private User user(String tenant, String email, String name, String roleId) {
        User user = new User();
        user.setBusinessId(tenant);
        user.setEmail(email);
        user.setName(name);
        user.setRoleId(roleId);
        user.setStatus(UserStatus.ACTIVE);
        user.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return userRepository.save(user);
    }

    /** Saves the permission row for {@code key} once, keyed by the key itself so ids never collide. */
    private Permission key(String key) {
        return permissionRepository.findByPermissionKey(key).orElseGet(() -> {
            Permission permission = new Permission();
            permission.setId(java.util.UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .toString());
            permission.setPermissionKey(key);
            permission.setDescription(key);
            return permissionRepository.save(permission);
        });
    }

    private void grant(String roleId, String key) {
        RolePermission link = new RolePermission();
        link.setId(new RolePermission.Id(roleId, key(key).getId()));
        rolePermissionRepository.save(link);
    }
}
