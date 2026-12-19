package zelisline.ub.purchasing.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.api.dto.CreateVariantRequest;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.repository.IdempotencyKeyRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.finance.domain.JournalLine;
import zelisline.ub.finance.application.LedgerBootstrapService;
import zelisline.ub.finance.repository.JournalEntryRepository;
import zelisline.ub.finance.repository.JournalLineRepository;
import zelisline.ub.finance.repository.LedgerAccountRepository;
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
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.domain.PurchaseOrder;
import zelisline.ub.purchasing.domain.PurchaseOrderLine;
import zelisline.ub.purchasing.repository.GoodsReceiptLineRepository;
import zelisline.ub.purchasing.repository.PurchaseOrderLineRepository;
import zelisline.ub.purchasing.repository.GoodsReceiptRepository;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.PurchaseOrderRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierProduct;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierProductRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class PathAPurchaseIT {

    private static final String TENANT = "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee";
    private static final String P_READ = "11111111-0000-0000-0000-000000000040";
    private static final String P_WRITE = "11111111-0000-0000-0000-000000000041";
    private static final String P_PATH_AR = "11111111-0000-0000-0000-000000000049";
    private static final String P_PATH_AW = "11111111-0000-0000-0000-000000000050";
    private static final String P_PATH_BR = "11111111-0000-0000-0000-000000000051";
    private static final String P_PATH_BW = "11111111-0000-0000-0000-000000000052";
    private static final String ROLE_OWNER = "22222222-0000-0000-0000-000000000001";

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
    private SupplierRepository supplierRepository;
    @Autowired
    private SupplierContactRepository supplierContactRepository;
    @Autowired
    private SupplierProductRepository supplierProductRepository;
    @Autowired
    private CatalogBootstrapService catalogBootstrapService;
    @Autowired
    private ItemCatalogService itemCatalogService;
    @Autowired
    private JournalLineRepository journalLineRepository;
    @Autowired
    private JournalEntryRepository journalEntryRepository;
    @Autowired
    private LedgerAccountRepository ledgerAccountRepository;
    @Autowired
    private LedgerBootstrapService ledgerBootstrapService;
    @Autowired
    private SupplierInvoiceRepository supplierInvoiceRepository;
    @Autowired
    private SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    @Autowired
    private StockMovementRepository stockMovementRepository;
    @Autowired
    private InventoryBatchRepository inventoryBatchRepository;
    @Autowired
    private GoodsReceiptLineRepository goodsReceiptLineRepository;
    @Autowired
    private GoodsReceiptRepository goodsReceiptRepository;
    @Autowired
    private PurchaseOrderRepository purchaseOrderRepository;
    @Autowired
    private PurchaseOrderLineRepository purchaseOrderLineRepository;
    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @Autowired
    private EntityManager entityManager;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User owner;
    private String branchId;
    private String supplierId;
    private String itemId;
    private String goodsTypeId;

    @BeforeEach
    void seed() {
        journalLineRepository.deleteAll();
        journalEntryRepository.deleteAll();
        supplierInvoiceLineRepository.deleteAll();
        supplierInvoiceRepository.deleteAll();
        stockMovementRepository.deleteAll();
        goodsReceiptLineRepository.deleteAll();
        goodsReceiptRepository.deleteAll();
        inventoryBatchRepository.deleteAll();
        purchaseOrderRepository.deleteAll();
        idempotencyKeyRepository.deleteAll();

        supplierProductRepository.deleteAll();
        supplierContactRepository.deleteAll();
        supplierRepository.deleteAll();
        itemRepository.deleteAll();
        itemTypeRepository.deleteAll();
        ledgerAccountRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT);
        b.setName("Path A Shop");
        b.setSlug("path-a-shop");
        b.setSettings("{}");
        businessRepository.save(b);

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Warehouse");
        branchRepository.save(br);
        branchId = br.getId();

        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        ledgerBootstrapService.ensureStandardAccounts(TENANT);
        goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();

        permissionRepository.save(perm(P_READ, "catalog.items.read", "r"));
        permissionRepository.save(perm(P_WRITE, "catalog.items.write", "w"));
        permissionRepository.save(perm(P_PATH_AR, "purchasing.path_a.read", "par"));
        permissionRepository.save(perm(P_PATH_AW, "purchasing.path_a.write", "paw"));
        permissionRepository.save(perm(P_PATH_BR, "purchasing.path_b.read", "pbr"));
        permissionRepository.save(perm(P_PATH_BW, "purchasing.path_b.write", "pbw"));

        Role ownerRole = new Role();
        ownerRole.setId(ROLE_OWNER);
        ownerRole.setBusinessId(null);
        ownerRole.setRoleKey("owner");
        ownerRole.setName("Owner");
        ownerRole.setSystem(true);
        roleRepository.save(ownerRole);
        for (String pid : List.of(P_READ, P_WRITE, P_PATH_AR, P_PATH_AW, P_PATH_BR, P_PATH_BW)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_OWNER, pid));
            rolePermissionRepository.save(rp);
        }

        owner = new User();
        owner.setBusinessId(TENANT);
        owner.setEmail("owner-patha@test");
        owner.setName("Owner");
        owner.setRoleId(ROLE_OWNER);
        owner.setStatus(UserStatus.ACTIVE);
        owner.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(owner);

        Supplier sup = new Supplier();
        sup.setBusinessId(TENANT);
        sup.setName("Formal Foods");
        sup.setSupplierType("distributor");
        sup.setStatus("active");
        supplierRepository.save(sup);
        supplierId = sup.getId();

        itemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-RICE", null, "Rice 50kg", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                null
        ).body().id();
    }

    @Test
    void packageVariantReceive_storesBaseUnitCostNotPackCost() throws Exception {
        String parentId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-EGG", null, "Eggs", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                null
        ).body().id();
        String trayId = itemCatalogService.createVariant(
                TENANT,
                parentId,
                new CreateVariantRequest(
                        "SKU-EGG-TRAY",
                        "Tray of 30",
                        null,
                        "Eggs Tray",
                        null,
                        null,
                        null,
                        null,
                        false,
                        true,
                        false,
                        true,
                        "tray",
                        new BigDecimal("30"),
                        null,
                        null,
                        new BigDecimal("300"),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null
                ),
                null
        ).id();

        String poId = createPo();
        String lineBody = """
                {"itemId":"%s","qtyOrdered":2,"unitEstimatedCost":300}
                """.formatted(trayId);
        MvcResult lineRes = mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(lineBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        String poLineId = objectMapper.readTree(lineRes.getResponse().getContentAsString()).get("id").asText();
        sendPo(poId);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":2}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-07-02T08:00:00Z"), poLineId);

        MvcResult grnRes = mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode grnJson = objectMapper.readTree(grnRes.getResponse().getContentAsString());
        // 2 trays × 300 = 600 — must NOT be inflated to 60 × 300
        assertThat(grnJson.get("grniAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("600.00"));

        assertThat(itemRepository.findById(parentId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo(new BigDecimal("60.0000"));

        var batches = inventoryBatchRepository.findAll().stream()
                .filter(b -> parentId.equals(b.getItemId()))
                .toList();
        assertThat(batches).hasSize(1);
        assertThat(batches.getFirst().getQuantityRemaining()).isEqualByComparingTo(new BigDecimal("60.0000"));
        assertThat(batches.getFirst().getUnitCost()).isEqualByComparingTo(new BigDecimal("10.0000"));
    }

    @Test
    void goodsReceipt_makesThePurchaseOrderUnitCostTheDefaultBuyingPrice() throws Exception {
        var rice = itemRepository.findById(itemId).orElseThrow();
        rice.setBuyingPrice(new BigDecimal("50.00"));
        itemRepository.save(rice);
        SupplierProduct link = new SupplierProduct();
        link.setBusinessId(TENANT);
        link.setSupplierId(supplierId);
        link.setItemId(itemId);
        link.setDefaultCostPrice(new BigDecimal("50.0000"));
        link.setActive(true);
        supplierProductRepository.save(link);

        String poId = createPo();
        String poLineId = addPoLine(poId, "2", "75");
        sendPo(poId);
        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":2}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-07-02T08:00:00Z"), poLineId);
        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        assertThat(itemRepository.findById(itemId).orElseThrow().getBuyingPrice())
                .isEqualByComparingTo("75.00");
        SupplierProduct after = supplierProductRepository.findBySupplierIdAndItemId(supplierId, itemId).orElseThrow();
        assertThat(after.getDefaultCostPrice()).isEqualByComparingTo("75.00");
        assertThat(after.getLastCostPrice()).isEqualByComparingTo("75.00");
    }

    @Test
    void partialReceiveThenInvoice_balancedJournalAndStock() throws Exception {
        String poId = createPo();
        String poLineId = addPoLine(poId, "100", "10");
        sendPo(poId);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":40}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-05-10T08:00:00Z"), poLineId);

        MvcResult grnRes = mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode grnJson = objectMapper.readTree(grnRes.getResponse().getContentAsString());
        String grnId = grnJson.get("goodsReceiptId").asText();
        assertThat(grnJson.get("grniAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("400.00"));

        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo(new BigDecimal("40.0000"));

        // Partial receipt: order stays open, delivery phase is partially_delivered.
        JsonNode poAfterPartial = getPo(poId);
        assertThat(poAfterPartial.get("status").asText()).isEqualTo("sent");
        assertThat(poAfterPartial.get("deliveryStatus").asText())
                .isEqualTo("partially_delivered");

        List<JournalLine> grnJ = journalLineRepository.findByJournalEntryId(
                journalEntryRepository.findAll().stream()
                        .filter(e -> grnId.equals(e.getSourceId()))
                        .findFirst()
                        .orElseThrow()
                        .getId());
        assertDebitCreditEqual(grnJ);

        String invBody = """
                {"invoiceNumber":"INV-PA-1","invoiceDate":"2026-05-10","lines":[
                  {"itemId":"%s","qty":40,"unitCost":10,"lineTotal":400.00}
                ]}
                """.formatted(itemId);

        MvcResult invRes = mockMvc.perform(post(
                "/api/v1/purchasing/path-a/goods-receipts/" + grnId + "/supplier-invoice")
                        .contentType(APPLICATION_JSON)
                        .content(invBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode invJson = objectMapper.readTree(invRes.getResponse().getContentAsString());
        String jeId = invJson.get("journalEntryId").asText();
        List<JournalLine> invJ = journalLineRepository.findByJournalEntryId(jeId);
        assertDebitCreditEqual(invJ);

        String grnBody2 = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":60}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-05-11T08:00:00Z"), poLineId);
        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody2)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo(new BigDecimal("100.00"));

        // Final receipt: delivery complete and the order closes itself.
        JsonNode poAfterFull = getPo(poId);
        assertThat(poAfterFull.get("status").asText()).isEqualTo("received");
        assertThat(poAfterFull.get("deliveryStatus").asText()).isEqualTo("delivered");

        // A received order can no longer be cancelled.
        mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/cancel")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isConflict());
    }

    @Test
    void receivedPurchaseOrder_acceptsBackorderReceipt_andStaysReceived() throws Exception {
        String poId = createPo();
        String poLineId = addPoLine(poId, "100", "10");
        sendPo(poId);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":100}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-05-10T08:00:00Z"), poLineId);
        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());
        assertThat(getPo(poId).get("status").asText()).isEqualTo("received");

        // Supplier tops up the delivery after closure: confirm-supply raises the ordered qty.
        String topUpBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":5}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-05-12T08:00:00Z"), poLineId);
        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(topUpBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        JsonNode po = getPo(poId);
        assertThat(po.get("status").asText()).isEqualTo("received");
        assertThat(po.get("deliveryStatus").asText()).isEqualTo("delivered");
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo(new BigDecimal("105.00"));
    }

    @Test
    void pathAInvoice_appearsOnSuppliesBoardAndDetail() throws Exception {
        String poId = createPo();
        String poLineId = addPoLine(poId, "20", "5");
        sendPo(poId);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":20}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-07-01T08:00:00Z"), poLineId);
        MvcResult grnRes = mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String grnId = objectMapper.readTree(grnRes.getResponse().getContentAsString()).get("goodsReceiptId").asText();

        String invBody = """
                {"invoiceNumber":"INV-SUP-PA","invoiceDate":"2026-07-01","lines":[
                  {"itemId":"%s","qty":20,"unitCost":5,"lineTotal":100.00}
                ]}
                """.formatted(itemId);
        MvcResult invRes = mockMvc.perform(post(
                "/api/v1/purchasing/path-a/goods-receipts/" + grnId + "/supplier-invoice")
                        .contentType(APPLICATION_JSON)
                        .content(invBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String invId = objectMapper.readTree(invRes.getResponse().getContentAsString()).get("supplierInvoiceId").asText();

        MvcResult list = mockMvc.perform(get("/api/v1/purchasing/supplies")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode arr = objectMapper.readTree(list.getResponse().getContentAsString());
        assertThat(arr.isArray()).isTrue();
        assertThat(arr.size()).isEqualTo(1);
        assertThat(arr.get(0).get("supplierInvoiceId").asText()).isEqualTo(invId);
        assertThat(arr.get(0).get("source").asText()).isEqualTo("path_a");
        assertThat(arr.get(0).get("branchId").asText()).isEqualTo(branchId);

        MvcResult detail = mockMvc.perform(get("/api/v1/purchasing/supplies/" + invId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = objectMapper.readTree(detail.getResponse().getContentAsString());
        assertThat(body.get("source").asText()).isEqualTo("path_a");
        assertThat(body.get("branchId").asText()).isEqualTo(branchId);
        assertThat(body.get("lines").size()).isEqualTo(1);
        assertThat(body.get("lines").get(0).get("usableQty").decimalValue())
                .isEqualByComparingTo(new BigDecimal("20"));

        String patchJson = """
                {"invoiceNumber":"INV-SUP-PA-2","invoiceDate":"2026-07-02","dueDate":null,"notes":"DN 7"}
                """;
        mockMvc.perform(patch("/api/v1/purchasing/supplies/" + invId)
                        .contentType(APPLICATION_JSON)
                        .content(patchJson)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/purchasing/supplies/" + invId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void threeWayBlock_rejectsInvoiceTotalMismatch() throws Exception {
        Business b = businessRepository.findById(TENANT).orElseThrow();
        b.setSettings("{\"threeWayMatchMode\":\"block\"}");
        businessRepository.saveAndFlush(b);
        entityManager.clear();

        String poId = createPo();
        String poLineId = addPoLine(poId, "50", "20");
        sendPo(poId);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":10}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-06-01T10:00:00Z"), poLineId);

        MvcResult grnRes = mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String grnId = objectMapper.readTree(grnRes.getResponse().getContentAsString()).get("goodsReceiptId").asText();

        String invBody = """
                {"invoiceNumber":"INV-BAD","invoiceDate":"2026-06-01","lines":[
                  {"itemId":"%s","qty":10,"unitCost":25,"lineTotal":250.00}
                ]}
                """.formatted(itemId);

        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts/" + grnId + "/supplier-invoice")
                        .contentType(APPLICATION_JSON)
                        .content(invBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deletePurchaseOrderLine_removesUnreceivedLine() throws Exception {
        String poId = createPo();
        String poLineId = addPoLine(poId, "10", "5");
        sendPo(poId);

        mockMvc.perform(delete("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines/" + poLineId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        JsonNode detail = objectMapper.readTree(
                mockMvc.perform(get("/api/v1/purchasing/path-a/purchase-orders/" + poId)
                                        .header("X-Tenant-Id", TENANT)
                                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
        assertThat(detail.get("lines")).isEmpty();
    }

    @Test
    void portalSentPurchaseOrder_canReceiveIgnoringSupplierAcceptedQty() throws Exception {
        String poId = createPo();
        String poLineId = addPoLine(poId, "10", "5");
        sendPo(poId);

        PurchaseOrder awaiting = purchaseOrderRepository.findById(poId).orElseThrow();
        awaiting.setSentToSupplierAt(Instant.parse("2026-06-02T09:00:00Z"));
        awaiting.setSupplierResponseAt(null);
        purchaseOrderRepository.saveAndFlush(awaiting);

        PurchaseOrderLine pendingLine = purchaseOrderLineRepository.findById(poLineId).orElseThrow();
        pendingLine.setSupplierLineStatus(PurchasingConstants.SUPPLIER_LINE_REJECTED);
        pendingLine.setQtyAccepted(BigDecimal.ZERO);
        purchaseOrderLineRepository.saveAndFlush(pendingLine);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":10}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-06-02T10:00:00Z"), poLineId);

        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo(new BigDecimal("10.0000"));
    }

    @Test
    void cancelledPurchaseOrder_cannotReceive() throws Exception {
        String poId = createPo();
        addPoLine(poId, "10", "5");
        sendPo(poId);

        mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/cancel")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        String poLineId = objectMapper.readTree(
                mockMvc.perform(get("/api/v1/purchasing/path-a/purchase-orders/" + poId)
                                        .header("X-Tenant-Id", TENANT)
                                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString()
        ).get("lines").get(0).get("id").asText();

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":2}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-06-02T10:00:00Z"), poLineId);

        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isConflict());
    }

    @Test
    void multiLineInvoice_succeedsWhenPayloadOrderDiffersFromUuidSort() throws Exception {
        String itemB = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-BEANS", null, "Beans 25kg", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                null
        ).body().id();

        String poId = createPo();
        String lineA = addPoLine(poId, "10", "5");
        String lineBBody = """
                {"itemId":"%s","qtyOrdered":4,"unitEstimatedCost":12.5}
                """.formatted(itemB);
        MvcResult lineBRes = mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(lineBBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        String lineB = objectMapper.readTree(lineBRes.getResponse().getContentAsString()).get("id").asText();
        sendPo(poId);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":10},
                  {"purchaseOrderLineId":"%s","qtyReceived":4}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-05-15T08:00:00Z"), lineA, lineB);

        MvcResult grnRes = mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String grnId = objectMapper.readTree(grnRes.getResponse().getContentAsString()).get("goodsReceiptId").asText();

        // Invoice lines in reverse of UUID id order — positional matching against OrderByIdAsc would 400.
        var byId = goodsReceiptLineRepository.findByGoodsReceiptIdOrderByIdAsc(grnId);
        assertThat(byId).hasSize(2);
        StringBuilder invLines = new StringBuilder();
        for (int i = byId.size() - 1; i >= 0; i--) {
            var gl = byId.get(i);
            var pol = purchaseOrderLineRepository.findById(gl.getPurchaseOrderLineId()).orElseThrow();
            BigDecimal qty = gl.getQtyReceived();
            BigDecimal unit = pol.getUnitEstimatedCost();
            BigDecimal total = qty.multiply(unit).setScale(2, RoundingMode.HALF_UP);
            if (invLines.length() > 0) {
                invLines.append(',');
            }
            invLines.append("""
                    {"itemId":"%s","qty":%s,"unitCost":%s,"lineTotal":%s}
                    """.formatted(pol.getItemId(), qty.toPlainString(), unit.toPlainString(), total.toPlainString()).trim());
        }

        String invBody = """
                {"invoiceNumber":"INV-MULTI-1","invoiceDate":"2026-05-15","lines":[%s]}
                """.formatted(invLines);

        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts/" + grnId + "/supplier-invoice")
                        .contentType(APPLICATION_JSON)
                        .content(invBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        assertThat(supplierInvoiceRepository.existsByGoodsReceiptId(grnId)).isTrue();
    }

    @Test
    void receiveMoreThanOrdered_raisesOrderedQtyToWhatArrived() throws Exception {
        String poId = createPo();
        String poLineId = addPoLine(poId, "10", "5");
        sendPo(poId);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":12}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-05-12T08:00:00Z"), poLineId);

        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        PurchaseOrderLine line = purchaseOrderLineRepository.findById(poLineId).orElseThrow();
        assertThat(line.getQtyOrdered()).isEqualByComparingTo(new BigDecimal("12.0000"));
        assertThat(line.getQtyReceived()).isEqualByComparingTo(new BigDecimal("12.0000"));
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo(new BigDecimal("12.0000"));
    }

    @Test
    void sendPurchaseOrderWithoutLinesIsBadRequest() throws Exception {
        String poId = createPo();
        mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/send")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listSentPurchaseOrders_bySupplier_returnsOrders() throws Exception {
        String poId = createPo();
        addPoLine(poId, "100", "10");
        sendPo(poId);

        MvcResult list = mockMvc.perform(get("/api/v1/purchasing/path-a/purchase-orders")
                        .param("supplierId", supplierId)
                        .param("status", "sent")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode arr = objectMapper.readTree(list.getResponse().getContentAsString());
        assertThat(arr.isArray()).isTrue();
        assertThat(arr.size()).isEqualTo(1);
        assertThat(arr.get(0).get("id").asText()).isEqualTo(poId);
        assertThat(arr.get(0).get("supplierId").asText()).isEqualTo(supplierId);
        assertThat(arr.get(0).get("lineCount").asInt()).isEqualTo(1);
        assertThat(arr.get(0).get("totalOrdered").decimalValue()).isEqualByComparingTo(new BigDecimal("100.0000"));
        assertThat(arr.get(0).get("totalReceived").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void addPoLineWithPackaging_recordsOrderViewAndKeepsBaseQty() throws Exception {
        String poId = createPo();
        String body = """
                {"itemId":"%s","qtyOrdered":48,"unitEstimatedCost":50,
                 "purchaseUnit":"carton","purchaseQty":2,"unitsPerPurchaseUnit":24,"packPrice":1200}
                """.formatted(itemId);
        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode line = objectMapper.readTree(r.getResponse().getContentAsString());
        assertThat(line.get("purchaseUnit").asText()).isEqualTo("carton");
        assertThat(line.get("purchaseQty").decimalValue()).isEqualByComparingTo("2");
        assertThat(line.get("unitsPerPurchaseUnit").decimalValue()).isEqualByComparingTo("24");
        assertThat(line.get("packPrice").decimalValue()).isEqualByComparingTo("1200");
        assertThat(line.get("qtyOrdered").decimalValue()).isEqualByComparingTo("48");
        assertThat(line.get("baseUnit").asText()).isEqualTo("each");

        JsonNode po = getPo(poId);
        assertThat(po.get("lines").get(0).get("purchaseUnit").asText()).isEqualTo("carton");
    }

    @Test
    void addPoLineWithMismatchedPackaging_isRejected() throws Exception {
        String poId = createPo();
        String body = """
                {"itemId":"%s","qtyOrdered":48,"unitEstimatedCost":50,
                 "purchaseUnit":"carton","purchaseQty":2,"unitsPerPurchaseUnit":20}
                """.formatted(itemId);
        mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
        assertThat(purchaseOrderLineRepository.findByPurchaseOrderIdOrderBySortOrderAscIdAsc(poId)).isEmpty();
    }

    @Test
    void receivePackagedPo_snapshotsPackagingOnInvoiceLine() throws Exception {
        String poId = createPo();
        String body = """
                {"itemId":"%s","qtyOrdered":48,"unitEstimatedCost":50,
                 "purchaseUnit":"carton","purchaseQty":2,"unitsPerPurchaseUnit":24,"packPrice":1200}
                """.formatted(itemId);
        MvcResult added = mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        String poLineId = objectMapper.readTree(added.getResponse().getContentAsString()).get("id").asText();
        sendPo(poId);

        String grnBody = """
                {"purchaseOrderId":"%s","branchId":"%s","receivedAt":"%s","lines":[
                  {"purchaseOrderLineId":"%s","qtyReceived":48}
                ]}
                """.formatted(poId, branchId, Instant.parse("2026-05-12T08:00:00Z"), poLineId);
        MvcResult grn = mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts")
                        .contentType(APPLICATION_JSON)
                        .content(grnBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String grnId = objectMapper.readTree(grn.getResponse().getContentAsString())
                .get("goodsReceiptId").asText();

        String invBody = """
                {"invoiceNumber":"INV-PACK-1","invoiceDate":"2026-05-15","lines":[
                  {"itemId":"%s","qty":48,"unitCost":50,"lineTotal":2400}
                ]}
                """.formatted(itemId);
        mockMvc.perform(post("/api/v1/purchasing/path-a/goods-receipts/" + grnId + "/supplier-invoice")
                        .contentType(APPLICATION_JSON)
                        .content(invBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        var invoiceLine = supplierInvoiceLineRepository.findAll().getFirst();
        assertThat(invoiceLine.getPurchaseUnit()).isEqualTo("carton");
        assertThat(invoiceLine.getPurchaseQty()).isEqualByComparingTo("2");
        assertThat(invoiceLine.getUnitsPerPurchaseUnit()).isEqualByComparingTo("24");
        assertThat(invoiceLine.getPackPrice()).isEqualByComparingTo("1200");
        assertThat(invoiceLine.getBaseUnit()).isEqualTo("each");
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo("48");
    }

    @Test
    void updatePoLine_canClearRecordedPackaging() throws Exception {
        String poId = createPo();
        String body = """
                {"itemId":"%s","qtyOrdered":48,"unitEstimatedCost":50,
                 "purchaseUnit":"carton","purchaseQty":2,"unitsPerPurchaseUnit":24}
                """.formatted(itemId);
        MvcResult added = mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        String poLineId = objectMapper.readTree(added.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(patch("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines/" + poLineId)
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"purchaseUnit":""}
                                """)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());
        PurchaseOrderLine line = purchaseOrderLineRepository.findById(poLineId).orElseThrow();
        assertThat(line.getPurchaseUnit()).isNull();
        assertThat(line.getPurchaseQty()).isNull();
        assertThat(line.getUnitsPerPurchaseUnit()).isNull();
        assertThat(line.getQtyOrdered()).isEqualByComparingTo("48");
    }

    private String createPo() throws Exception {
        String body = """
                {"supplierId":"%s","branchId":"%s","expectedDate":"2026-05-01"}
                """.formatted(supplierId, branchId);
        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    private String addPoLine(String poId, String qtyOrdered, String unitCost) throws Exception {
        String body = """
                {"itemId":"%s","qtyOrdered":%s,"unitEstimatedCost":%s}
                """.formatted(itemId, qtyOrdered, unitCost);
        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    private void sendPo(String poId) throws Exception {
        mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/send")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());
    }

    private JsonNode getPo(String poId) throws Exception {
        MvcResult r = mockMvc.perform(get("/api/v1/purchasing/path-a/purchase-orders/" + poId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString());
    }

    private static void assertDebitCreditEqual(List<JournalLine> lines) {
        BigDecimal dr = BigDecimal.ZERO;
        BigDecimal cr = BigDecimal.ZERO;
        for (JournalLine jl : lines) {
            dr = dr.add(jl.getDebit());
            cr = cr.add(jl.getCredit());
        }
        assertThat(dr).isEqualByComparingTo(cr);
    }

    private static Permission perm(String id, String key, String desc) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(desc);
        return p;
    }

    @Test
    void addPoLineWithPackOnATraySku_isRejected() throws Exception {
        String trayId = createEggTray(TENANT, goodsTypeId);
        String poId = createPo();
        String body = """
                {"itemId":"%s","qtyOrdered":60,"unitEstimatedCost":10,
                 "purchaseUnit":"tray","purchaseQty":2,"unitsPerPurchaseUnit":30}
                """.formatted(trayId);
        mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
        assertThat(purchaseOrderLineRepository.findByPurchaseOrderIdOrderBySortOrderAscIdAsc(poId)).isEmpty();
    }

    /** Eggs base product with a "Tray of 30" package variant; returns the tray id. */
    private String createEggTray(String tenant, String typeId) {
        String parentId = itemCatalogService.createItem(
                tenant,
                new CreateItemRequest(
                        "SKU-EGG-G", null, "Eggs", null, typeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                null
        ).body().id();
        return itemCatalogService.createVariant(
                tenant,
                parentId,
                new CreateVariantRequest(
                        "SKU-EGG-G-TRAY", "Tray of 30", null, "Eggs Tray",
                        null, null, null, null,
                        false, true, false, true,
                        "tray", new BigDecimal("30"),
                        null, null, new BigDecimal("300"),
                        null, null, null, null, null, null, null
                ),
                null
        ).id();
    }
}
