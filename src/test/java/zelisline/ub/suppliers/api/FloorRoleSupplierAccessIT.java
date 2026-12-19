package zelisline.ub.suppliers.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.domain.ItemType;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserItemType;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserItemTypeRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierProduct;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierProductRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/**
 * Floor roles and suppliers (ADR 0070): cashiers, stock managers and department heads may link products to suppliers
 * and add new products by default, but may not create suppliers; department heads (and stock managers with
 * departments) are held to their departments on the server, whatever the app sends.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class FloorRoleSupplierAccessIT {

    private static final String TENANT = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String OTHER_TENANT = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";

    private static final String P_ITEMS_READ = "11111111-0000-0000-0000-000000000040";
    private static final String P_SUP_READ = "11111111-0000-0000-0000-000000000044";

    private static final String ROLE_CASHIER = "22222222-0000-0000-0000-000000000004";
    private static final String ROLE_STOCK_MANAGER = "22222222-0000-0000-0000-000000000007";
    private static final String ROLE_CLERK = "22222222-0000-0000-0000-000000000008";

    @Autowired private MockMvc mockMvc;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private UserItemTypeRepository userItemTypeRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private ItemTypeRepository itemTypeRepository;
    @Autowired private ItemRepository itemRepository;
    @Autowired private SupplierRepository supplierRepository;
    @Autowired private SupplierContactRepository supplierContactRepository;
    @Autowired private SupplierProductRepository supplierProductRepository;
    @Autowired private CatalogBootstrapService catalogBootstrapService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User cashier;
    private User stockManager;
    private User clerk;
    private User otherClerk;
    private String deptA;
    private String deptB;
    private String sugarInA;
    private String soapInB;
    private String otherShopItem;
    private String supplierForA;
    private String supplierForB;

    @BeforeEach
    void seed() {
        supplierProductRepository.deleteAll();
        supplierContactRepository.deleteAll();
        supplierRepository.deleteAll();
        itemRepository.deleteAll();
        userItemTypeRepository.deleteAll();
        itemTypeRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();

        business(TENANT, "floor-shop");
        business(OTHER_TENANT, "other-floor-shop");
        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        catalogBootstrapService.seedDefaultItemTypesIfMissing(OTHER_TENANT);
        deptA = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();
        deptB = department(TENANT, "household", "Household");

        permissionRepository.save(perm(P_ITEMS_READ, "catalog.items.read"));
        permissionRepository.save(perm(P_SUP_READ, "suppliers.read"));
        // The stored grants match the shipped roles: reading only. Everything else here comes by delegation.
        role(ROLE_CASHIER, "cashier");
        role(ROLE_STOCK_MANAGER, "stock_manager");
        role(ROLE_CLERK, "grocery_clerk");

        cashier = user("cashier@floor", TENANT, ROLE_CASHIER);
        stockManager = user("stock@floor", TENANT, ROLE_STOCK_MANAGER);
        clerk = user("clerk@floor", TENANT, ROLE_CLERK);
        otherClerk = user("clerk@other", OTHER_TENANT, ROLE_CLERK);
        assign(clerk, deptA);

        sugarInA = item(TENANT, deptA, "Sugar 1kg");
        soapInB = item(TENANT, deptB, "Soap bar");
        otherShopItem = item(OTHER_TENANT, itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(OTHER_TENANT).getFirst().getId(), "Theirs");
        supplierForA = supplier(TENANT, "Sugar Co");
        supplierForB = supplier(TENANT, "Soap Co");
        link(supplierForA, sugarInA);
        link(supplierForB, soapInB);
    }

    @Test
    void floorRolesLinkProductsByDefault() throws Exception {
        String unlinked = supplier(TENANT, "New Co");
        as(cashier, post("/api/v1/items/" + sugarInA + "/supplier-links").contentType(APPLICATION_JSON)
                .content("{\"supplierId\":\"" + unlinked + "\"}"))
                .andExpect(status().isCreated());
        as(stockManager, post("/api/v1/items/" + soapInB + "/supplier-links").contentType(APPLICATION_JSON)
                .content("{\"supplierId\":\"" + unlinked + "\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void anOwnerCanSwitchLinkingOffForCashiers() throws Exception {
        Business b = businessRepository.findById(TENANT).orElseThrow();
        b.setSettings("{\"inventory\":{\"suppliers\":{\"allowLinkProductsForCashier\":false}}}");
        businessRepository.save(b);
        String unlinked = supplier(TENANT, "New Co");
        as(cashier, post("/api/v1/items/" + sugarInA + "/supplier-links").contentType(APPLICATION_JSON)
                .content("{\"supplierId\":\"" + unlinked + "\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void floorRolesCannotCreateSuppliers() throws Exception {
        for (User who : List.of(cashier, stockManager, clerk)) {
            as(who, post("/api/v1/suppliers").contentType(APPLICATION_JSON).content("{\"name\":\"Sneaky Ltd\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void floorRolesMayAddAProductButNotChangeOne() throws Exception {
        as(cashier, post("/api/v1/items").contentType(APPLICATION_JSON)
                .content("{\"name\":\"Matchbox\",\"itemTypeId\":\"" + deptB + "\"}"))
                .andExpect(status().isCreated());
        as(cashier, patch("/api/v1/items/" + sugarInA).contentType(APPLICATION_JSON).content("{\"name\":\"Renamed\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anOwnerCanSwitchProductCreationOff() throws Exception {
        Business b = businessRepository.findById(TENANT).orElseThrow();
        b.setSettings("{\"inventory\":{\"suppliers\":{\"allowCreateProductsForCashier\":false}}}");
        businessRepository.save(b);
        as(cashier, post("/api/v1/items").contentType(APPLICATION_JSON)
                .content("{\"name\":\"Matchbox\",\"itemTypeId\":\"" + deptB + "\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void aDepartmentHeadWorksOnlyInTheirDepartments() throws Exception {
        String unlinked = supplier(TENANT, "New Co");
        // Linking: their department yes, another no.
        as(clerk, post("/api/v1/items/" + sugarInA + "/supplier-links").contentType(APPLICATION_JSON)
                .content("{\"supplierId\":\"" + unlinked + "\"}"))
                .andExpect(status().isCreated());
        as(clerk, post("/api/v1/items/" + soapInB + "/supplier-links").contentType(APPLICATION_JSON)
                .content("{\"supplierId\":\"" + unlinked + "\"}"))
                .andExpect(status().isForbidden());
        // A new product goes in their department only.
        as(clerk, post("/api/v1/items").contentType(APPLICATION_JSON)
                .content("{\"name\":\"Brown sugar\",\"itemTypeId\":\"" + deptB + "\"}"))
                .andExpect(status().isForbidden());
        as(clerk, post("/api/v1/items").contentType(APPLICATION_JSON)
                .content("{\"name\":\"Brown sugar\",\"itemTypeId\":\"" + deptA + "\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void aDepartmentHeadSeesOnlyTheirSuppliersAndProductsWhateverTheAppAsks() throws Exception {
        String body = as(clerk, get("/api/v1/suppliers?size=50&itemTypeIds=" + deptB))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(body, "$.content[*].id");
        assertThat(ids).contains(supplierForA).doesNotContain(supplierForB);

        as(clerk, get("/api/v1/suppliers/" + supplierForB + "/item-links"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        as(clerk, get("/api/v1/suppliers/" + supplierForA + "/item-links"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].itemId").value(sugarInA));
    }

    @Test
    void aDepartmentHeadCannotPutAnotherDepartmentsProductOnASupplyOrOrder() throws Exception {
        // The department check runs before the session or order is looked up: the same ids answer 403 for a product
        // outside their departments and get past it (to the service's own 404) for one inside.
        as(clerk, post("/api/v1/purchasing/path-b/sessions/no-such-session/lines").contentType(APPLICATION_JSON)
                .content("{\"description\":\"Soap\",\"amountMoney\":10,\"suggestedItemId\":\"" + soapInB + "\"}"))
                .andExpect(status().isForbidden());
        as(clerk, post("/api/v1/purchasing/path-b/sessions/no-such-session/lines").contentType(APPLICATION_JSON)
                .content("{\"description\":\"Sugar\",\"amountMoney\":10,\"suggestedItemId\":\"" + sugarInA + "\"}"))
                .andExpect(status().isNotFound());
        as(clerk, post("/api/v1/purchasing/path-a/purchase-orders/no-such-po/lines").contentType(APPLICATION_JSON)
                .content("{\"itemId\":\"" + soapInB + "\",\"qtyOrdered\":1,\"unitEstimatedCost\":10}"))
                .andExpect(status().isForbidden());
        as(clerk, post("/api/v1/purchasing/path-b/sessions/no-such-session/post").contentType(APPLICATION_JSON)
                .content("{\"lines\":[{\"lineId\":\"l1\",\"itemId\":\"" + soapInB + "\",\"usableQty\":1,\"wastageQty\":0}]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void aStockManagerWithNoDepartmentsIsNotLimited() throws Exception {
        String body = as(stockManager, get("/api/v1/suppliers?size=50"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(body, "$.content[*].id");
        assertThat(ids).contains(supplierForA, supplierForB);
    }

    @Test
    void anotherShopsProductIsNeverReachable() throws Exception {
        String unlinked = supplier(TENANT, "New Co");
        as(clerk, post("/api/v1/items/" + otherShopItem + "/supplier-links").contentType(APPLICATION_JSON)
                .content("{\"supplierId\":\"" + unlinked + "\"}"))
                .andExpect(status().isNotFound());
        as(otherClerk, get("/api/v1/suppliers/" + supplierForA + "/item-links"))
                .andExpect(status().isNotFound());
    }

    // ---- fixtures ----

    private ResultActions as(User who, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        return mockMvc.perform(request
                .header("X-Tenant-Id", who.getBusinessId())
                .header(TestAuthenticationFilter.HEADER_USER_ID, who.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, who.getRoleId()));
    }

    private void business(String id, String slug) {
        Business b = new Business();
        b.setId(id);
        b.setName("B " + id.substring(0, 8));
        b.setSlug(slug);
        businessRepository.save(b);
    }

    private String department(String tenant, String key, String label) {
        ItemType t = new ItemType();
        t.setBusinessId(tenant);
        t.setTypeKey(key);
        t.setLabel(label);
        t.setSortOrder(50);
        return itemTypeRepository.save(t).getId();
    }

    private static Permission perm(String id, String key) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(key);
        return p;
    }

    private void role(String id, String key) {
        Role r = new Role();
        r.setId(id);
        r.setBusinessId(null);
        r.setRoleKey(key);
        r.setName(key);
        r.setSystem(true);
        roleRepository.save(r);
        for (String permissionId : List.of(P_ITEMS_READ, P_SUP_READ)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(id, permissionId));
            rolePermissionRepository.save(rp);
        }
    }

    private User user(String email, String tenant, String roleId) {
        User u = new User();
        u.setBusinessId(tenant);
        u.setEmail(email);
        u.setName(email);
        u.setRoleId(roleId);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return userRepository.save(u);
    }

    private void assign(User who, String itemTypeId) {
        UserItemType row = new UserItemType();
        row.setId(new UserItemType.Id(who.getId(), itemTypeId));
        row.setBusinessId(who.getBusinessId());
        userItemTypeRepository.save(row);
    }

    private String item(String tenant, String itemTypeId, String name) {
        Item i = new Item();
        i.setBusinessId(tenant);
        i.setItemTypeId(itemTypeId);
        i.setName(name);
        i.setSku("SKU-" + name.replaceAll("\\W", "").toUpperCase() + "-" + tenant.substring(0, 4));
        return itemRepository.save(i).getId();
    }

    private String supplier(String tenant, String name) {
        Supplier s = new Supplier();
        s.setBusinessId(tenant);
        s.setName(name);
        s.setSupplierType("distributor");
        s.setStatus("active");
        return supplierRepository.save(s).getId();
    }

    private void link(String supplierId, String itemId) {
        SupplierProduct sp = new SupplierProduct();
        sp.setBusinessId(TENANT);
        sp.setSupplierId(supplierId);
        sp.setItemId(itemId);
        sp.setActive(true);
        sp.setPrimaryLink(true);
        supplierProductRepository.save(sp);
    }
}
