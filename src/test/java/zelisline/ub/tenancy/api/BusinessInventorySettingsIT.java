package zelisline.ub.tenancy.api;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import zelisline.ub.identity.PermissionCacheProbeController;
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
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(PermissionCacheProbeController.class)
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class BusinessInventorySettingsIT {

    private static final String TENANT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String PERM_MANAGE = "11111111-1111-1111-1111-111111111199";
    private static final String ROLE_OWNER = "22222222-2222-2222-2222-222222222201";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BusinessRepository businessRepository;

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private RolePermissionRepository rolePermissionRepository;

    @Autowired
    private UserRepository userRepository;

    @PersistenceContext
    private EntityManager entityManager;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User owner;

    @BeforeEach
    void setUp() {
        userRepository.deleteAll();
        businessRepository.deleteAll();

        Business business = new Business();
        business.setId(TENANT);
        business.setName("Inventory Settings Co");
        business.setSlug("inventory-settings-co");
        business.setSettings("{}");
        businessRepository.save(business);

        permissionRepository.save(perm(PERM_MANAGE, "business.manage_settings", "Settings"));
        Role ownerRole = role(ROLE_OWNER, "owner");
        roleRepository.save(ownerRole);
        grant(ROLE_OWNER, PERM_MANAGE);

        owner = user(TENANT, "owner@inventory-settings.test", ROLE_OWNER);
        userRepository.save(owner);
    }

    @Test
    void getDefaultsStocktakeSystemStockHiddenForManagers() throws Exception {
        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stocktake.showSystemStockToStockManager")
                        .value(false))
                .andExpect(jsonPath("$.inventory.stocktake.morningStartsAt").value("08:00"))
                .andExpect(jsonPath("$.inventory.stocktake.morningEndsAt").value("09:00"))
                .andExpect(jsonPath("$.inventory.stocktake.eveningStartsAt").value("20:00"))
                .andExpect(jsonPath("$.inventory.stocktake.eveningEndsAt").value("21:00"));
    }

    @Test
    void getDefaultsStockLevelsEditEnabled() throws Exception {
        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stockLevels.allowStockEditForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.stockLevels.allowStockEditForGroceryClerk")
                        .value(true))
                .andExpect(jsonPath("$.inventory.stockLevels.allowNegativeStock")
                        .value(true))
                .andExpect(jsonPath("$.inventory.stockLevels.allowActivityForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.stockLevels.allowStockPageForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowSupplierWriteForStockManager")
                        .value(false))
                .andExpect(jsonPath("$.inventory.suppliers.allowSupplierWriteForCashier")
                        .value(false))
                .andExpect(jsonPath("$.inventory.suppliers.allowSupplierOrderGenerationForCashier")
                        .value(false))
                // Linking and adding products are on by default for floor roles (ADR 0070).
                .andExpect(jsonPath("$.inventory.suppliers.allowLinkProductsForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowLinkProductsForCashier")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowLinkProductsForGroceryClerk")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowCreateProductsForCashier")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowCreateProductsForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowCreateProductsForGroceryClerk")
                        .value(true))
                .andExpect(jsonPath("$.inventory.receiveStock.allowReceiveForCashier")
                        .value(true))
                .andExpect(jsonPath("$.inventory.receiveStock.allowReceiveForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.creditTabs.allowCashierTabClearance")
                        .value(false))
                .andExpect(jsonPath("$.inventory.creditTabs.requirePhoneVerificationForNewTabCustomers")
                        .value(true))
                .andExpect(jsonPath("$.inventory.creditTabs.allowCashierSearchCustomersByName")
                        .value(false))
                .andExpect(jsonPath("$.inventory.checkout.captureCustomerForCashAndMpesa")
                        .value(false))
                .andExpect(jsonPath("$.inventory.checkout.allowCashierRecentSales")
                        .value(true));
    }

    @Test
    void patchCheckoutSettingsPersist() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"checkout":{"captureCustomerForCashAndMpesa":true,"allowCashierRecentSales":false}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.checkout.captureCustomerForCashAndMpesa")
                        .value(true))
                .andExpect(jsonPath("$.inventory.checkout.allowCashierRecentSales")
                        .value(false));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.checkout.captureCustomerForCashAndMpesa")
                        .value(true))
                .andExpect(jsonPath("$.inventory.checkout.allowCashierRecentSales")
                        .value(false));
    }

    @Test
    void patchCreditTabsSettingsPersist() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"creditTabs":{"allowCashierTabClearance":true,"allowCashierSearchCustomersByName":true}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.creditTabs.allowCashierTabClearance")
                        .value(true))
                .andExpect(jsonPath("$.inventory.creditTabs.allowCashierSearchCustomersByName")
                        .value(true));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.creditTabs.allowCashierTabClearance")
                        .value(true))
                .andExpect(jsonPath("$.inventory.creditTabs.allowCashierSearchCustomersByName")
                        .value(true));
    }

    @Test
    void patchReceiveStockSettingsPersist() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"receiveStock":{
                                  "allowReceiveForCashier":false,
                                  "allowReceiveForStockManager":false
                                }}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.receiveStock.allowReceiveForCashier")
                        .value(false))
                .andExpect(jsonPath("$.inventory.receiveStock.allowReceiveForStockManager")
                        .value(false));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.receiveStock.allowReceiveForCashier")
                        .value(false))
                .andExpect(jsonPath("$.inventory.receiveStock.allowReceiveForStockManager")
                        .value(false));
    }

    @Test
    void patchSuppliersAccessSettingsPersist() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"suppliers":{
                                  "allowSupplierWriteForStockManager":true,
                                  "allowLinkProductsForCashier":true,
                                  "allowSupplierOrderGenerationForCashier":true
                                }}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.suppliers.allowSupplierWriteForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowLinkProductsForCashier")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowSupplierWriteForCashier")
                        .value(false))
                .andExpect(jsonPath("$.inventory.suppliers.allowSupplierOrderGenerationForCashier")
                        .value(true));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.suppliers.allowSupplierWriteForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowLinkProductsForCashier")
                        .value(true))
                .andExpect(jsonPath("$.inventory.suppliers.allowSupplierOrderGenerationForCashier")
                        .value(true));
    }

    @Test
    void patchAllowNegativeStockPersists() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"stockLevels":{"allowNegativeStock":false}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stockLevels.allowNegativeStock")
                        .value(false));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stockLevels.allowNegativeStock")
                        .value(false));
    }

    @Test
    void patchStockLevelsSettingsPersist() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"stockLevels":{
                                  "allowStockEditForStockManager":true,
                                  "allowStockEditForGroceryClerk":true
                                }}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stockLevels.allowStockEditForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.stockLevels.allowStockEditForGroceryClerk")
                        .value(true));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stockLevels.allowStockEditForStockManager")
                        .value(true))
                .andExpect(jsonPath("$.inventory.stockLevels.allowStockEditForGroceryClerk")
                        .value(true));
    }

    @Test
    void patchShowSystemStockToStockManagerPersists() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"stocktake":{"showSystemStockToStockManager":true}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stocktake.showSystemStockToStockManager")
                        .value(true));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stocktake.showSystemStockToStockManager")
                        .value(true));
    }

    @Test
    void patchDailyAuditSchedulePersists() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"stocktake":{"morningStartsAt":"07:30","morningEndsAt":"08:30","eveningStartsAt":"16:00","eveningEndsAt":"20:15"}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stocktake.morningStartsAt").value("07:30"))
                .andExpect(jsonPath("$.inventory.stocktake.morningEndsAt").value("08:30"))
                .andExpect(jsonPath("$.inventory.stocktake.eveningStartsAt").value("16:00"))
                .andExpect(jsonPath("$.inventory.stocktake.eveningEndsAt").value("20:15"));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stocktake.morningStartsAt").value("07:30"))
                .andExpect(jsonPath("$.inventory.stocktake.morningEndsAt").value("08:30"))
                .andExpect(jsonPath("$.inventory.stocktake.eveningStartsAt").value("16:00"))
                .andExpect(jsonPath("$.inventory.stocktake.eveningEndsAt").value("20:15"));
    }

    @Test
    void patchDailyAuditScheduleRejectsUnorderedTimes() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"stocktake":{"morningStartsAt":"18:00","morningEndsAt":"19:00","eveningStartsAt":"17:00","eveningEndsAt":"21:00"}}}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patchDailyAuditSampleSizePersistsAndClamps() throws Exception {
        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"stocktake":{"dailyAuditSampleSize":40}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stocktake.dailyAuditSampleSize").value(40));

        entityManager.clear();

        mockMvc.perform(get("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stocktake.dailyAuditSampleSize").value(40));

        mockMvc.perform(patch("/api/v1/businesses/me")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"inventory":{"stocktake":{"dailyAuditSampleSize":999}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.stocktake.dailyAuditSampleSize").value(200));
    }

    private static Permission perm(String id, String key, String description) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(description);
        return p;
    }

    private static Role role(String id, String key) {
        Role r = new Role();
        r.setId(id);
        r.setBusinessId(null);
        r.setRoleKey(key);
        r.setName(key);
        r.setSystem(true);
        return r;
    }

    private void grant(String roleId, String permissionId) {
        RolePermission rp = new RolePermission();
        rp.setId(new RolePermission.Id(roleId, permissionId));
        rolePermissionRepository.save(rp);
    }

    private static User user(String tenant, String email, String roleId) {
        User u = new User();
        u.setBusinessId(tenant);
        u.setEmail(email);
        u.setName("User");
        u.setRoleId(roleId);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return u;
    }
}
