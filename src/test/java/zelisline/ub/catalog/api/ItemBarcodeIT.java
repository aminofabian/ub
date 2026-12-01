package zelisline.ub.catalog.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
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

import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserSession;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.identity.repository.UserSessionRepository;
import zelisline.ub.platform.security.JwtTokenService;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

/** {@code PUT /api/v1/items/{id}/barcode}: the till's barcode fix, behind {@code catalog.items.barcode}. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class ItemBarcodeIT {

    private static final String TENANT_A = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String TENANT_B = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    private static final String PERM_READ = "11111111-0000-0000-0000-000000000040";
    private static final String PERM_WRITE = "11111111-0000-0000-0000-000000000041";
    private static final String PERM_BARCODE = "5b0c7a3e-2f41-4d6b-9c2e-8a1f4e7d0470";
    private static final String ROLE_EDITOR = "22222222-0000-0000-0000-000000000003";
    private static final String ROLE_CASHIER = "22222222-0000-0000-0000-000000000004";
    private static final String ROLE_VIEWER = "22222222-0000-0000-0000-000000000005";

    @Autowired private MockMvc mockMvc;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private ItemTypeRepository itemTypeRepository;
    @Autowired private ItemRepository itemRepository;
    @Autowired private CatalogBootstrapService catalogBootstrapService;
    @Autowired private ItemCatalogService itemCatalogService;
    @Autowired private UserSessionRepository userSessionRepository;
    @Autowired private JwtTokenService jwtTokenService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private String cashierA;
    private String editorA;
    private String viewerA;
    private String cashierB;
    private String itemA;
    private String otherItemA;

    @BeforeEach
    void seed() {
        userSessionRepository.deleteAll();
        itemRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        businessRepository.deleteAll();

        insertBusiness(TENANT_A, "shop-a");
        insertBusiness(TENANT_B, "shop-b");
        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT_A);
        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT_B);

        permissionRepository.save(perm(PERM_READ, "catalog.items.read"));
        permissionRepository.save(perm(PERM_WRITE, "catalog.items.write"));
        permissionRepository.save(perm(PERM_BARCODE, "catalog.items.barcode"));

        role(ROLE_EDITOR, "manager", PERM_READ, PERM_WRITE);
        role(ROLE_CASHIER, "cashier", PERM_READ, PERM_BARCODE);
        role(ROLE_VIEWER, "viewer", PERM_READ);

        cashierA = user(TENANT_A, "cashier-a@test", ROLE_CASHIER);
        editorA = user(TENANT_A, "editor-a@test", ROLE_EDITOR);
        viewerA = user(TENANT_A, "viewer-a@test", ROLE_VIEWER);
        cashierB = user(TENANT_B, "cashier-b@test", ROLE_CASHIER);

        itemA = itemCatalogService
                .createItem(TENANT_A, minimalItem("MNDZ-001", null, "Mandazi", goodsTypeId(TENANT_A)), null)
                .body()
                .id();
        otherItemA = itemCatalogService
                .createItem(TENANT_A, minimalItem("CHAI-001", "6161100001234", "Chai", goodsTypeId(TENANT_A)), null)
                .body()
                .id();
    }

    @Test
    void cashierSetsAndNormalisesBarcode() throws Exception {
        setBarcode(TENANT_A, cashierA, ROLE_CASHIER, itemA, "6161 1000-0999 9")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.barcode").value("6161100009999"));
        assertThat(barcodeOf(itemA)).isEqualTo("6161100009999");
    }

    @Test
    void blankBarcodeClearsIt() throws Exception {
        setBarcode(TENANT_A, cashierA, ROLE_CASHIER, otherItemA, "  ").andExpect(status().isOk());
        assertThat(barcodeOf(otherItemA)).isNull();
    }

    @Test
    void codeThatWouldNotScanIsRefusedNotCleared() throws Exception {
        setBarcode(TENANT_A, cashierA, ROLE_CASHIER, otherItemA, "ABC-12").andExpect(status().isBadRequest());
        setBarcode(TENANT_A, cashierA, ROLE_CASHIER, otherItemA, "123").andExpect(status().isBadRequest());
        assertThat(barcodeOf(otherItemA)).isEqualTo("6161100001234");
    }

    @Test
    void barcodeAlreadyOnAnotherProductIsAConflict() throws Exception {
        setBarcode(TENANT_A, cashierA, ROLE_CASHIER, itemA, "6161100001234").andExpect(status().isConflict());
        assertThat(barcodeOf(itemA)).isNull();
    }

    @Test
    void sameBarcodeInAnotherBusinessIsFine() throws Exception {
        String itemB = itemCatalogService
                .createItem(TENANT_B, minimalItem("CHAI-B", null, "Chai B", goodsTypeId(TENANT_B)), null)
                .body()
                .id();
        setBarcode(TENANT_B, cashierB, ROLE_CASHIER, itemB, "6161100001234").andExpect(status().isOk());
    }

    @Test
    void readOnlyRoleIsDenied() throws Exception {
        setBarcode(TENANT_A, viewerA, ROLE_VIEWER, itemA, "6161100009999").andExpect(status().isForbidden());
        assertThat(barcodeOf(itemA)).isNull();
    }

    @Test
    void anotherBusinessCannotTouchTheItem() throws Exception {
        setBarcode(TENANT_B, cashierB, ROLE_CASHIER, itemA, "6161100009999").andExpect(status().isNotFound());
        assertThat(barcodeOf(itemA)).isNull();
    }

    @Test
    void realSessionOfAnotherBusinessCannotClaimThisOneByHeader() throws Exception {
        // The test-auth headers take the business from X-Tenant-Id, so they cannot express this: a genuine token
        // for business B's cashier, sent with business A's id.
        String jti = UUID.randomUUID().toString();
        UserSession session = new UserSession();
        session.setUserId(cashierB);
        session.setBusinessId(TENANT_B);
        session.setAccessTokenJti(jti);
        session.setRefreshTokenHash("a".repeat(64));
        session.setExpiresAt(Instant.now().plus(1, ChronoUnit.HOURS));
        session.setRefreshExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS));
        userSessionRepository.save(session);
        String tokenB = jwtTokenService.createAccessToken(cashierB, TENANT_B, ROLE_CASHIER, null, jti);

        mockMvc.perform(put("/api/v1/items/{id}/barcode", itemA)
                        .header("Authorization", "Bearer " + tokenB)
                        .header("X-Tenant-Id", TENANT_A)
                        .contentType(APPLICATION_JSON)
                        .content("{\"barcode\":\"6161100009999\"}"))
                .andExpect(status().isForbidden());
        assertThat(barcodeOf(itemA)).isNull();

        // The same token on its own business works, so the 403 above is the tenant check, not a bad token.
        String itemB = itemCatalogService
                .createItem(TENANT_B, minimalItem("CHAI-B2", null, "Chai B2", goodsTypeId(TENANT_B)), null)
                .body()
                .id();
        mockMvc.perform(put("/api/v1/items/{id}/barcode", itemB)
                        .header("Authorization", "Bearer " + tokenB)
                        .header("X-Tenant-Id", TENANT_B)
                        .contentType(APPLICATION_JSON)
                        .content("{\"barcode\":\"6161100009999\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void catalogueEditorsMayUseItToo() throws Exception {
        setBarcode(TENANT_A, editorA, ROLE_EDITOR, itemA, "6161100009999").andExpect(status().isOk());
        assertThat(barcodeOf(itemA)).isEqualTo("6161100009999");
    }

    private ResultActions setBarcode(String tenant, String userId, String roleId, String itemId, String barcode)
            throws Exception {
        return mockMvc.perform(put("/api/v1/items/{id}/barcode", itemId)
                .header("X-Tenant-Id", tenant)
                .header(TestAuthenticationFilter.HEADER_USER_ID, userId)
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, roleId)
                .contentType(APPLICATION_JSON)
                .content("{\"barcode\":\"" + barcode + "\"}"));
    }

    private String barcodeOf(String itemId) {
        return itemRepository.findById(itemId).orElseThrow().getBarcode();
    }

    private void role(String id, String key, String... permissionIds) {
        Role r = new Role();
        r.setId(id);
        r.setBusinessId(null);
        r.setRoleKey(key);
        r.setName(key);
        r.setSystem(true);
        roleRepository.save(r);
        for (String p : permissionIds) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(id, p));
            rolePermissionRepository.save(rp);
        }
    }

    private String user(String tenant, String email, String roleId) {
        User u = new User();
        u.setBusinessId(tenant);
        u.setEmail(email);
        u.setName(email);
        u.setRoleId(roleId);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return userRepository.save(u).getId();
    }

    private static CreateItemRequest minimalItem(String sku, String barcode, String name, String itemTypeId) {
        return new CreateItemRequest(
                sku,
                barcode,
                name,
                null,
                itemTypeId,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    private String goodsTypeId(String tenant) {
        return itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(tenant).stream()
                .filter(t -> "goods".equals(t.getTypeKey()))
                .findFirst()
                .orElseThrow()
                .getId();
    }

    private void insertBusiness(String id, String slug) {
        Business b = new Business();
        b.setId(id);
        b.setName("Test " + slug);
        b.setSlug(slug);
        b.setSettings("{}");
        businessRepository.save(b);
    }

    private static Permission perm(String id, String key) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(key);
        return p;
    }
}
