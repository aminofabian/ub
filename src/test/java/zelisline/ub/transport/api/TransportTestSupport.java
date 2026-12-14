package zelisline.ub.transport.api;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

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
import zelisline.ub.transport.repository.VehicleDocumentRepository;
import zelisline.ub.transport.repository.VehicleOwnerRepository;
import zelisline.ub.transport.repository.VehicleRepository;

/**
 * Shared set-up for the fleet tests: three businesses — two that run transport and one that does
 * not — an owner role that may manage the fleet, a reader that may only see it, and the repositories
 * the assertions use.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.media.cloudinary.enabled=true"
})
abstract class TransportTestSupport {

    protected static final String TENANT = "8a1e0000-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    protected static final String OTHER = "8a1e0000-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    protected static final String RETAIL = "8a1e0000-cccc-4ccc-8ccc-cccccccccccc";
    protected static final String ROLE_MANAGER = "8a1e2222-2222-4222-8222-222222222201";
    protected static final String ROLE_READER = "8a1e2222-2222-4222-8222-222222222202";

    @Autowired
    protected MockMvc mockMvc;
    @Autowired
    protected ObjectMapper objectMapper;
    @Autowired
    protected BusinessRepository businessRepository;
    @Autowired
    protected UserRepository userRepository;
    @Autowired
    protected RoleRepository roleRepository;
    @Autowired
    protected PermissionRepository permissionRepository;
    @Autowired
    protected RolePermissionRepository rolePermissionRepository;
    @Autowired
    protected VehicleRepository vehicleRepository;
    @Autowired
    protected VehicleOwnerRepository ownerRepository;
    @Autowired
    protected VehicleDocumentRepository documentRepository;
    @Autowired
    protected TransportSettingsRepository settingsRepository;

    protected User manager;
    protected User reader;
    protected User otherManager;
    protected User retailManager;

    protected void seedFleetWorld() {
        documentRepository.deleteAll();
        ownerRepository.deleteAll();
        vehicleRepository.deleteAll();
        settingsRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();

        business(TENANT, "matatu-fleet", "transport");
        business(OTHER, "other-fleet", "transport");
        business(RETAIL, "a-shop", "mixed-shop");

        role(ROLE_MANAGER, "owner");
        role(ROLE_READER, "manager");
        // The manager runs the fleet; the reader may only look at it.
        String readId = permission("transport.fleet.read");
        String manageId = permission("transport.fleet.manage");
        String routesId = permission("transport.routes.manage");
        String tripsId = permission("transport.trips.dispatch");
        grant(ROLE_MANAGER, readId);
        grant(ROLE_MANAGER, manageId);
        grant(ROLE_MANAGER, routesId);
        grant(ROLE_MANAGER, tripsId);
        grant(ROLE_READER, readId);

        manager = user(TENANT, "manager@fleet.test", "Manager", ROLE_MANAGER);
        reader = user(TENANT, "reader@fleet.test", "Reader", ROLE_READER);
        otherManager = user(OTHER, "manager@other-fleet.test", "Other manager", ROLE_MANAGER);
        retailManager = user(RETAIL, "manager@shop.test", "Shop manager", ROLE_MANAGER);
    }

    // ------------------------------------------------------------------ helpers

    protected JsonNode createVehicle(String tenant, User user, String body, int expectedStatus) throws Exception {
        MvcResult result = mockMvc.perform(as(post("/api/v1/transport/vehicles"), tenant, user)
                        .content(body))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    protected JsonNode vehicleBody(String registration, int capacity) {
        return objectMapper.valueToTree(java.util.Map.of(
                "registration", registration,
                "approvedCapacity", capacity));
    }

    protected static MockHttpServletRequestBuilder as(
            MockHttpServletRequestBuilder builder, String tenant, User user) {
        return builder
                .header("X-Tenant-Id", tenant)
                .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, user.getRoleId())
                .contentType(APPLICATION_JSON);
    }

    protected void business(String id, String slug, String... formats) {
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

    private String permission(String key) {
        return permissionRepository.findByPermissionKey(key).orElseGet(() -> {
            Permission permission = new Permission();
            permission.setId(java.util.UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .toString());
            permission.setPermissionKey(key);
            permission.setDescription(key);
            return permissionRepository.save(permission);
        }).getId();
    }

    private void grant(String roleId, String permissionId) {
        RolePermission link = new RolePermission();
        link.setId(new RolePermission.Id(roleId, permissionId));
        rolePermissionRepository.save(link);
    }

    protected void grantManageOnly(String roleId) {
        grant(roleId, permission("transport.fleet.manage"));
    }

    protected static java.time.LocalDate nairobiToday() {
        return java.time.LocalDate.now(java.time.ZoneId.of("Africa/Nairobi"));
    }

    /** Adds a document straight through the repository, for a test that is not about the endpoint. */
    protected zelisline.ub.transport.domain.VehicleDocument document(
            String businessId, String vehicleId, String type, java.time.LocalDate expiresOn) {
        zelisline.ub.transport.domain.VehicleDocument doc = new zelisline.ub.transport.domain.VehicleDocument();
        doc.setBusinessId(businessId);
        doc.setVehicleId(vehicleId);
        doc.setDocType(type);
        doc.setNumber(type + "-1");
        doc.setExpiresOn(expiresOn);
        return documentRepository.save(doc);
    }
}
