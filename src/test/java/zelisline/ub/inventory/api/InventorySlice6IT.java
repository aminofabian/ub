package zelisline.ub.inventory.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.identity.domain.Permission;
import zelisline.ub.identity.domain.Role;
import zelisline.ub.identity.domain.RolePermission;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.domain.UserStatus;
import zelisline.ub.identity.repository.PermissionRepository;
import zelisline.ub.identity.repository.RolePermissionRepository;
import zelisline.ub.identity.repository.RoleRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.inventory.api.dto.BranchValuationLine;
import zelisline.ub.inventory.api.dto.CostIssuesResponse;
import zelisline.ub.inventory.application.CostAuditService;
import zelisline.ub.inventory.api.dto.InventoryValuationResponse;
import zelisline.ub.inventory.api.dto.StockCostSyncResponse;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class InventorySlice6IT {

    private static final String TENANT = "dddddddd-dddd-dddd-dddd-dddddddddddd";
    private static final String P_READ = "11111111-0000-0000-0000-000000000041";
    private static final String P_INV_R = "11111111-0000-0000-0000-000000000057";
    private static final String P_COST = "11111111-0000-0000-0000-000000000058";
    private static final String OTHER_TENANT = "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee";
    private static final String ROLE_OWNER = "22222222-0000-0000-0000-000000000099";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private BusinessRepository businessRepository;
    @Autowired
    private BranchRepository branchRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PermissionRepository permissionRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private RolePermissionRepository rolePermissionRepository;
    @Autowired
    private ItemTypeRepository itemTypeRepository;
    @Autowired
    private ItemRepository itemRepository;
    @Autowired
    private CatalogBootstrapService catalogBootstrapService;
    @Autowired
    private ItemCatalogService itemCatalogService;
    @Autowired
    private InventoryBatchRepository inventoryBatchRepository;
    @Autowired
    private StockMovementRepository stockMovementRepository;
    @Autowired
    private CostAuditService costAuditService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User owner;
    private String branchAId;
    private String branchBId;
    private String itemId;

    @BeforeEach
    void seed() {
        stockMovementRepository.deleteAll();
        inventoryBatchRepository.deleteAll();
        itemRepository.deleteAll();
        itemTypeRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT);
        b.setName("Valuation Shop");
        b.setSlug("valuation-shop");
        businessRepository.save(b);

        Branch a = new Branch();
        a.setBusinessId(TENANT);
        a.setName("Alpha Branch");
        branchRepository.save(a);
        branchAId = a.getId();

        Branch brB = new Branch();
        brB.setBusinessId(TENANT);
        brB.setName("Beta Branch");
        branchRepository.save(brB);
        branchBId = brB.getId();

        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        String goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst()
                .getId();

        permissionRepository.save(perm(P_READ, "catalog.items.read", "r"));
        permissionRepository.save(perm(P_INV_R, "inventory.read", "ir"));
        permissionRepository.save(perm(P_COST, "pricing.cost_price.set", "set cost price"));

        Role ownerRole = new Role();
        ownerRole.setId(ROLE_OWNER);
        ownerRole.setBusinessId(null);
        ownerRole.setRoleKey("owner");
        ownerRole.setName("Owner");
        ownerRole.setSystem(true);
        roleRepository.save(ownerRole);
        for (String pid : List.of(P_READ, P_INV_R, P_COST)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_OWNER, pid));
            rolePermissionRepository.save(rp);
        }

        owner = new User();
        owner.setBusinessId(TENANT);
        owner.setEmail("owner-val@test");
        owner.setName("Owner");
        owner.setRoleId(ROLE_OWNER);
        owner.setStatus(UserStatus.ACTIVE);
        owner.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(owner);

        itemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-VAL", null, "Val Item", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, false, null, null, null, null),
                null
        ).body().id();

        Instant received = Instant.parse("2026-03-01T12:00:00Z");
        inventoryBatchRepository.save(batch("cccccccc-cccc-cccc-cccc-ccccccccaaa",
                branchAId, received, new BigDecimal("2"), new BigDecimal("5.00")));
        inventoryBatchRepository.save(batch("cccccccc-cccc-cccc-cccc-ccccccccbbb",
                branchBId, received, new BigDecimal("3"), new BigDecimal("4.00")));
    }

    @Test
    void valuation_sumsByBranchAndTotal() throws Exception {
        String json = mockMvc.perform(get("/api/v1/inventory/valuation")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        InventoryValuationResponse body = objectMapper.readValue(json, InventoryValuationResponse.class);
        assertThat(body.businessId()).isEqualTo(TENANT);
        assertThat(body.byBranch()).hasSize(2);
        assertThat(body.totalExtensionValue()).isEqualByComparingTo(new BigDecimal("22.00"));

        BranchValuationLine lineA = lineFor(body, branchAId);
        assertThat(lineA.branchName()).isEqualTo("Alpha Branch");
        assertThat(lineA.extensionValue()).isEqualByComparingTo(new BigDecimal("10.00"));

        BranchValuationLine lineB = lineFor(body, branchBId);
        assertThat(lineB.branchName()).isEqualTo("Beta Branch");
        assertThat(lineB.extensionValue()).isEqualByComparingTo(new BigDecimal("12.00"));
    }

    @Test
    void valuation_filteredByBranch() throws Exception {
        String json = mockMvc.perform(get("/api/v1/inventory/valuation")
                        .param("branchId", branchAId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        InventoryValuationResponse body = objectMapper.readValue(json, InventoryValuationResponse.class);
        assertThat(body.byBranch()).hasSize(1);
        assertThat(body.totalExtensionValue()).isEqualByComparingTo(new BigDecimal("10.00"));
    }

    @Test
    void valuation_unknownBranch_returnsBadRequest() throws Exception {
        mockMvc.perform(get("/api/v1/inventory/valuation")
                        .param("branchId", UUID.randomUUID().toString())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void costIssues_marginUsesTheCatalogBuyingPriceNotTheStockWac() {
        Item item = itemRepository.findById(itemId).orElseThrow();
        item.setBuyingPrice(new BigDecimal("7.00"));
        item.setBundlePrice(new BigDecimal("10.00"));
        item.setSellable(true);
        item.setActive(true);
        itemRepository.save(item);

        CostIssuesResponse issues = costAuditService.listCostIssues(TENANT, null, null, null);

        // 30% margin at the 7.00 buying price is healthy. The old WAC basis (22/5 = 4.40)
        // would have shown a 56% exaggerated margin and flagged the item.
        assertThat(issues.items()).isEmpty();
    }

    @Test
    void stockCostSync_previewsThenRecostsOnHandBatchesToBuyingPrice() throws Exception {
        setBuyingPrice("7.00");

        StockCostSyncResponse preview = postStockCostSync("/preview", List.of(itemId), null);
        assertThat(preview.matchedItems()).isEqualTo(1);
        assertThat(preview.itemsRecosted()).isEqualTo(1);
        assertThat(preview.batchesRecosted()).isEqualTo(2);
        assertThat(preview.itemsWithoutBuyingPrice()).isZero();
        assertThat(preview.itemsWithoutStock()).isZero();
        assertThat(preview.valueBefore()).isEqualByComparingTo("22.00");
        assertThat(preview.valueAfter()).isEqualByComparingTo("35.00");

        // The preview must not write anything.
        assertThat(inventoryBatchRepository.findById("cccccccc-cccc-cccc-cccc-ccccccccaaa")
                .orElseThrow().getUnitCost()).isEqualByComparingTo("5.00");
        assertThat(valuationTotal()).isEqualByComparingTo("22.00");

        StockCostSyncResponse applied = postStockCostSync("", List.of(itemId), null);
        assertThat(applied.itemsRecosted()).isEqualTo(1);
        assertThat(applied.batchesRecosted()).isEqualTo(2);
        assertThat(applied.valueBefore()).isEqualByComparingTo("22.00");
        assertThat(applied.valueAfter()).isEqualByComparingTo("35.00");
        assertThat(inventoryBatchRepository.findAll())
                .allSatisfy(batch -> assertThat(batch.getUnitCost()).isEqualByComparingTo("7.00"));
        assertThat(valuationTotal()).isEqualByComparingTo("35.00");

        // A second sync changes nothing.
        StockCostSyncResponse again = postStockCostSync("", List.of(itemId), null);
        assertThat(again.itemsRecosted()).isZero();
        assertThat(again.itemsAlreadyInSync()).isEqualTo(1);
        assertThat(again.batchesRecosted()).isZero();
        assertThat(again.valueBefore()).isEqualByComparingTo("35.00");
        assertThat(again.valueAfter()).isEqualByComparingTo("35.00");
    }

    @Test
    void stockCostSync_isBranchScoped() throws Exception {
        setBuyingPrice("7.00");

        StockCostSyncResponse result = postStockCostSync("", List.of(itemId), branchAId);
        assertThat(result.itemsRecosted()).isEqualTo(1);
        assertThat(result.batchesRecosted()).isEqualTo(1);
        assertThat(result.valueBefore()).isEqualByComparingTo("10.00");
        assertThat(result.valueAfter()).isEqualByComparingTo("14.00");
        assertThat(inventoryBatchRepository.findById("cccccccc-cccc-cccc-cccc-ccccccccaaa")
                .orElseThrow().getUnitCost()).isEqualByComparingTo("7.00");
        assertThat(inventoryBatchRepository.findById("cccccccc-cccc-cccc-cccc-ccccccccbbb")
                .orElseThrow().getUnitCost()).isEqualByComparingTo("4.00");
        assertThat(valuationTotal()).isEqualByComparingTo("26.00");
    }

    @Test
    void stockCostSync_leavesItemsWithoutBuyingPriceUntouched() throws Exception {
        Item item = itemRepository.findById(itemId).orElseThrow();
        item.setBuyingPrice(null);
        itemRepository.save(item);

        StockCostSyncResponse result = postStockCostSync("", List.of(itemId), null);
        assertThat(result.itemsWithoutBuyingPrice()).isEqualTo(1);
        assertThat(result.itemsRecosted()).isZero();
        assertThat(result.batchesRecosted()).isZero();
        assertThat(result.valueBefore()).isEqualByComparingTo("22.00");
        assertThat(result.valueAfter()).isEqualByComparingTo("22.00");
        assertThat(valuationTotal()).isEqualByComparingTo("22.00");
    }

    @Test
    void stockCostSync_ignoresItemsFromAnotherTenant() throws Exception {
        setBuyingPrice("7.00");

        Item foreign = new Item();
        foreign.setId(UUID.randomUUID().toString());
        foreign.setBusinessId(OTHER_TENANT);
        foreign.setSku("SKU-OTHER");
        foreign.setName("Other tenant item");
        foreign.setItemTypeId("type-other");
        foreign.setBuyingPrice(new BigDecimal("1.00"));
        itemRepository.save(foreign);
        InventoryBatch foreignBatch = batch(
                "cccccccc-cccc-cccc-cccc-ccccccccccc",
                branchAId,
                Instant.parse("2026-03-01T12:00:00Z"),
                new BigDecimal("100"),
                new BigDecimal("100.00"));
        foreignBatch.setBusinessId(OTHER_TENANT);
        foreignBatch.setItemId(foreign.getId());
        inventoryBatchRepository.save(foreignBatch);

        StockCostSyncResponse result = postStockCostSync(
                "", List.of(itemId, foreign.getId()), null);
        assertThat(result.matchedItems()).isEqualTo(1);
        assertThat(result.missingItems()).isEqualTo(1);
        assertThat(result.itemsRecosted()).isEqualTo(1);
        assertThat(inventoryBatchRepository.findById(foreignBatch.getId())
                .orElseThrow().getUnitCost()).isEqualByComparingTo("100.00");
    }

    @Test
    void stockCostSync_rejectsAnUnknownBranch() throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("itemIds", List.of(itemId));
        body.put("branchId", UUID.randomUUID().toString());
        mockMvc.perform(post("/api/v1/inventory/cost-issues/sync-costs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void stockCostSync_rejectsAnEmptySelection() throws Exception {
        mockMvc.perform(post("/api/v1/inventory/cost-issues/sync-costs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"itemIds\":[]}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    private void setBuyingPrice(String value) {
        Item item = itemRepository.findById(itemId).orElseThrow();
        item.setBuyingPrice(new BigDecimal(value));
        itemRepository.save(item);
    }

    private BigDecimal valuationTotal() throws Exception {
        String json = mockMvc.perform(get("/api/v1/inventory/valuation")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readValue(json, InventoryValuationResponse.class).totalExtensionValue();
    }

    private StockCostSyncResponse postStockCostSync(
            String endpoint, List<String> ids, String branchId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("itemIds", ids);
        if (branchId != null) {
            body.put("branchId", branchId);
        }
        String json = mockMvc.perform(post("/api/v1/inventory/cost-issues/sync-costs" + endpoint)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readValue(json, StockCostSyncResponse.class);
    }

    private static BranchValuationLine lineFor(InventoryValuationResponse body, String branchId) {
        return body.byBranch().stream()
                .filter(l -> l.branchId().equals(branchId))
                .findFirst()
                .orElseThrow();
    }

    private InventoryBatch batch(
            String id,
            String branchId,
            Instant receivedAt,
            BigDecimal qtyRemaining,
            BigDecimal unitCost
    ) {
        InventoryBatch b = new InventoryBatch();
        b.setId(id);
        b.setBusinessId(TENANT);
        b.setBranchId(branchId);
        b.setItemId(itemId);
        b.setSupplierId(null);
        b.setBatchNumber("BN-" + id.substring(0, 8));
        b.setSourceType("test");
        b.setSourceId(UUID.randomUUID().toString());
        b.setInitialQuantity(qtyRemaining);
        b.setQuantityRemaining(qtyRemaining);
        b.setUnitCost(unitCost);
        b.setReceivedAt(receivedAt);
        b.setExpiryDate(null);
        b.setStatus("active");
        return b;
    }

    private static Permission perm(String id, String key, String desc) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(desc);
        return p;
    }
}
