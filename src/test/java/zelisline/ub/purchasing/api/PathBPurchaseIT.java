package zelisline.ub.purchasing.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.api.dto.CreateVariantRequest;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.domain.ItemPackOption;
import zelisline.ub.catalog.repository.ItemPackOptionRepository;
import zelisline.ub.catalog.repository.IdempotencyKeyRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.finance.domain.JournalLine;
import zelisline.ub.finance.repository.JournalLineRepository;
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
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.repository.RawPurchaseLineRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.purchasing.domain.SupplierInvoiceLine;
import zelisline.ub.finance.application.LedgerBootstrapService;
import zelisline.ub.finance.repository.JournalEntryRepository;
import zelisline.ub.finance.repository.LedgerAccountRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierProduct;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierProductRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class PathBPurchaseIT {

    private static final String TENANT = "cccccccc-cccc-cccc-cccc-cccccccccccc";
    private static final String P_READ = "11111111-0000-0000-0000-000000000040";
    private static final String P_WRITE = "11111111-0000-0000-0000-000000000041";
    private static final String P_PATH_R = "11111111-0000-0000-0000-000000000047";
    private static final String P_PATH_W = "11111111-0000-0000-0000-000000000048";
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
    private ItemPackOptionRepository itemPackOptionRepository;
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
    private RawPurchaseLineRepository rawPurchaseLineRepository;
    @Autowired
    private RawPurchaseSessionRepository rawPurchaseSessionRepository;
    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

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
        inventoryBatchRepository.deleteAll();
        rawPurchaseLineRepository.deleteAll();
        rawPurchaseSessionRepository.deleteAll();
        idempotencyKeyRepository.deleteAll();

        supplierProductRepository.deleteAll();
        supplierContactRepository.deleteAll();
        supplierRepository.deleteAll();
        itemPackOptionRepository.deleteAll();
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
        b.setName("Path B Shop");
        b.setSlug("path-b-shop");
        businessRepository.save(b);

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Main");
        branchRepository.save(br);
        branchId = br.getId();

        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        ledgerBootstrapService.ensureStandardAccounts(TENANT);
        goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();

        permissionRepository.save(perm(P_READ, "catalog.items.read", "r"));
        permissionRepository.save(perm(P_WRITE, "catalog.items.write", "w"));
        permissionRepository.save(perm(P_PATH_R, "purchasing.path_b.read", "pr"));
        permissionRepository.save(perm(P_PATH_W, "purchasing.path_b.write", "pw"));

        Role ownerRole = new Role();
        ownerRole.setId(ROLE_OWNER);
        ownerRole.setBusinessId(null);
        ownerRole.setRoleKey("owner");
        ownerRole.setName("Owner");
        ownerRole.setSystem(true);
        roleRepository.save(ownerRole);
        for (String pid : List.of(P_READ, P_WRITE, P_PATH_R, P_PATH_W)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_OWNER, pid));
            rolePermissionRepository.save(rp);
        }

        owner = new User();
        owner.setBusinessId(TENANT);
        owner.setEmail("owner-pathb@test");
        owner.setName("Owner");
        owner.setRoleId(ROLE_OWNER);
        owner.setStatus(UserStatus.ACTIVE);
        owner.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(owner);

        Supplier sup = new Supplier();
        sup.setBusinessId(TENANT);
        sup.setName("Produce Ltd");
        sup.setSupplierType("distributor");
        sup.setStatus("active");
        supplierRepository.save(sup);
        supplierId = sup.getId();

        itemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-TOM", null, "Tomatoes", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                null
        ).body().id();
    }

    @Test
    void postPathBCreatesStockInvoiceAndBalancedJournal() throws Exception {
        String sessionId = createSession();
        String lineId = addLine(sessionId, "Crate tomatoes", "100.00");

        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":90,"wastageQty":10}]}
                """.formatted(lineId, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode json = objectMapper.readTree(r.getResponse().getContentAsString());
        String journalId = json.get("journalEntryId").asText();
        assertThat(json.get("invoiceNumber").asText()).isEqualTo("PB-1");
        assertThat(json.get("grandTotal").decimalValue()).isEqualByComparingTo(new BigDecimal("100.00"));

        var item = itemRepository.findById(itemId).orElseThrow();
        assertThat(item.getCurrentStock().setScale(2, RoundingMode.HALF_UP)).isEqualByComparingTo(new BigDecimal("90.00"));

        assertThat(inventoryBatchRepository.count()).isEqualTo(2);
        assertThat(stockMovementRepository.count()).isEqualTo(2);

        List<JournalLine> lines = journalLineRepository.findByJournalEntryId(journalId);
        BigDecimal dr = BigDecimal.ZERO;
        BigDecimal cr = BigDecimal.ZERO;
        for (JournalLine jl : lines) {
            dr = dr.add(jl.getDebit());
            cr = cr.add(jl.getCredit());
        }
        assertThat(dr).isEqualByComparingTo(cr);

        BigDecimal invDr = lines.stream().map(JournalLine::getDebit).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(invDr).isEqualByComparingTo(new BigDecimal("100.00"));

        assertThat(supplierInvoiceRepository.count()).isEqualTo(1);

        MvcResult list = mockMvc.perform(get("/api/v1/purchasing/supplies")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode arr = objectMapper.readTree(list.getResponse().getContentAsString());
        assertThat(arr.isArray()).isTrue();
        assertThat(arr.size()).isEqualTo(1);
        assertThat(arr.get(0).get("paymentStatus").asText()).isEqualTo("UNPAID");
        assertThat(arr.get(0).get("lineCount").asInt()).isEqualTo(1);
    }

    @Test
    void patchPathBSupplyInvoice_updatesBillHeader() throws Exception {
        String sessionId = createSession();
        String lineId = addLine(sessionId, "Beans", "33.00");
        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":33,"wastageQty":0}]}
                """.formatted(lineId, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String invId = objectMapper.readTree(r.getResponse().getContentAsString()).get("supplierInvoiceId").asText();

        String patchJson = """
                {"invoiceNumber":"INV-SUP-001","invoiceDate":"2026-05-02","dueDate":"2026-06-01","notes":"Vendor DN 99"}
                """;
        MvcResult patched = mockMvc.perform(patch("/api/v1/purchasing/supplies/" + invId)
                        .contentType(APPLICATION_JSON)
                        .content(patchJson)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = objectMapper.readTree(patched.getResponse().getContentAsString());
        assertThat(body.get("invoiceNumber").asText()).isEqualTo("INV-SUP-001");
        assertThat(body.get("invoiceDate").asText()).isEqualTo("2026-05-02");
        assertThat(body.get("dueDate").asText()).isEqualTo("2026-06-01");
        assertThat(body.get("notes").asText()).isEqualTo("Vendor DN 99");
        assertThat(body.get("lines").isArray()).isTrue();
        assertThat(body.get("lines").size()).isEqualTo(1);

        MvcResult list = mockMvc.perform(get("/api/v1/purchasing/supplies")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode arr = objectMapper.readTree(list.getResponse().getContentAsString());
        assertThat(arr.get(0).get("invoiceNumber").asText()).isEqualTo("INV-SUP-001");
    }

    @Test
    void patchPathBSupplyInvoice_rebalancesLinesWhenUnpaid() throws Exception {
        String sessionId = createSession();
        String lineId = addLine(sessionId, "Beans", "100.00");
        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":80,"wastageQty":20}]}
                """.formatted(lineId, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String invId = objectMapper.readTree(r.getResponse().getContentAsString()).get("supplierInvoiceId").asText();

        MvcResult detailRes = mockMvc.perform(get("/api/v1/purchasing/supplies/" + invId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode detail = objectMapper.readTree(detailRes.getResponse().getContentAsString());
        String silId = detail.get("lines").get(0).get("id").asText();
        JsonNode invNode = detail.get("invoiceNumber");
        String currentInvNo = invNode.isNull() ? "" : invNode.asText();

        String patchJson = """
                {"invoiceNumber":"%s","invoiceDate":"2026-05-03","dueDate":null,"notes":null,
                 "lines":[{"supplierInvoiceLineId":"%s","usableQty":70,"wastageQty":30,"lineTotal":120.00,"description":"Beans fixed"}]}
                """.formatted(currentInvNo, silId);

        mockMvc.perform(patch("/api/v1/purchasing/supplies/" + invId)
                        .contentType(APPLICATION_JSON)
                        .content(patchJson)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        var item = itemRepository.findById(itemId).orElseThrow();
        assertThat(item.getCurrentStock().setScale(2, RoundingMode.HALF_UP)).isEqualByComparingTo(new BigDecimal("70.00"));

        List<SupplierInvoiceLine> sils =
                supplierInvoiceLineRepository.findByInvoiceIdOrderBySortOrderAsc(invId);
        assertThat(sils.getFirst().getLineTotal()).isEqualByComparingTo(new BigDecimal("120.00"));
    }

    @Test
    void deletePathBSupplyInvoice_reversesStockAndRemovesInvoice() throws Exception {
        String sessionId = createSession();
        String lineId = addLine(sessionId, "Beans", "40.00");
        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":40,"wastageQty":0}]}
                """.formatted(lineId, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String invId = objectMapper.readTree(r.getResponse().getContentAsString()).get("supplierInvoiceId").asText();

        var itemAfterPost = itemRepository.findById(itemId).orElseThrow();
        assertThat(itemAfterPost.getCurrentStock().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo(new BigDecimal("40.00"));

        mockMvc.perform(delete("/api/v1/purchasing/supplies/" + invId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        assertThat(supplierInvoiceRepository.findById(invId)).isEmpty();
        var itemAfterDelete = itemRepository.findById(itemId).orElseThrow();
        assertThat(itemAfterDelete.getCurrentStock().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo(new BigDecimal("0.00"));

        // Append-only ledger: the receipt is retained (detached) and a compensating reversal booked,
        // so the two movements net to zero rather than being deleted.
        assertThat(stockMovementRepository.findAll().stream()
                .filter(m -> PurchasingConstants.MOVEMENT_RECEIPT.equals(m.getMovementType()))
                .count()).isEqualTo(1L);
        assertThat(stockMovementRepository.findAll().stream()
                .filter(m -> PurchasingConstants.MOVEMENT_PURCHASE_REVERSAL.equals(m.getMovementType()))
                .count()).isEqualTo(1L);
        assertThat(stockMovementRepository.findAll().stream()
                .map(m -> m.getQuantityDelta() == null ? BigDecimal.ZERO : m.getQuantityDelta())
                .reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(BigDecimal.ZERO);

        mockMvc.perform(get("/api/v1/purchasing/supplies")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(result -> assertThat(
                        objectMapper.readTree(result.getResponse().getContentAsString()).size()).isZero());
    }

    @Test
    void postPathBIdempotentReplayReturnsSamePayload() throws Exception {
        String sessionId = createSession();
        String lineId = addLine(sessionId, "Milk", "50.00");
        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":50,"wastageQty":0}]}
                """.formatted(lineId, itemId);

        String key = "idem-path-b-1";
        MvcResult first = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("Idempotency-Key", key)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult second = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("Idempotency-Key", key)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();

        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        assertThat(supplierInvoiceRepository.count()).isEqualTo(1);
    }

    @Test
    void postWithPurchaseUnit_validatesPackConversion() throws Exception {
        SupplierProduct link = supplierProductRepository.findBySupplierIdAndItemId(supplierId, itemId)
                .orElseGet(() -> {
                    SupplierProduct created = new SupplierProduct();
                    created.setBusinessId(TENANT);
                    created.setSupplierId(supplierId);
                    created.setItemId(itemId);
                    created.setActive(true);
                    created.setPrimaryLink(true);
                    return created;
                });
        link.setPackUnit("crate");
        link.setPackSize(new BigDecimal("25"));
        supplierProductRepository.save(link);

        String sessionId = createSession();
        String lineId = addLine(sessionId, "2 crates beef", "200.00");

        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":50,"wastageQty":0,"purchaseQty":2,"purchaseUnit":"crate"}]}
                """.formatted(lineId, itemId);

        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        var item = itemRepository.findById(itemId).orElseThrow();
        assertThat(item.getCurrentStock().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo(new BigDecimal("50.00"));
    }

    @Test
    void postWithPurchaseUnit_rejectsUsableQtyMismatch() throws Exception {
        SupplierProduct link = supplierProductRepository.findBySupplierIdAndItemId(supplierId, itemId)
                .orElseGet(() -> {
                    SupplierProduct created = new SupplierProduct();
                    created.setBusinessId(TENANT);
                    created.setSupplierId(supplierId);
                    created.setItemId(itemId);
                    created.setActive(true);
                    created.setPrimaryLink(true);
                    return created;
                });
        link.setPackUnit("crate");
        link.setPackSize(new BigDecimal("25"));
        supplierProductRepository.save(link);

        String sessionId = createSession();
        String lineId = addLine(sessionId, "2 crates beef", "200.00");

        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":40,"wastageQty":0,"purchaseQty":2,"purchaseUnit":"crate"}]}
                """.formatted(lineId, itemId);

        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void addLineWithPackOption_expandsStockQtyAndUnitCost() throws Exception {
        ItemPackOption option = new ItemPackOption();
        option.setBusinessId(TENANT);
        option.setItemId(itemId);
        option.setPackUnit("pack");
        option.setUnitsPerPack(new java.math.BigDecimal("12"));
        option.setDefaultPackPrice(new java.math.BigDecimal("120.00"));
        itemPackOptionRepository.save(option);

        String sessionId = createSession();
        String body = """
                {"description":"Mandazi (pack of 12)","amountMoney":240.00,
                 "suggestedItemId":"%s","draftQty":2,"draftUnitCost":9,"packOptionId":"%s"}
                """.formatted(itemId, option.getId());

        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.packOptionId").value(option.getId()))
                .andExpect(jsonPath("$.draftQty").value(24))
                .andExpect(jsonPath("$.draftUnitCost").value(10.0));
    }

    @Test
    void addLineWithForeignPackOption_rejects() throws Exception {
        String otherItemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-POT", null, "Potatoes", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null),
                null
        ).body().id();
        ItemPackOption foreign = new ItemPackOption();
        foreign.setBusinessId(TENANT);
        foreign.setItemId(otherItemId);
        foreign.setPackUnit("pack");
        foreign.setUnitsPerPack(new java.math.BigDecimal("24"));
        itemPackOptionRepository.save(foreign);

        String sessionId = createSession();
        String body = """
                {"description":"Tomatoes","amountMoney":50.00,
                 "suggestedItemId":"%s","draftQty":2,"draftUnitCost":25,"packOptionId":"%s"}
                """.formatted(itemId, foreign.getId());

        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listSessions_bySupplierAndDraftStatus_returnsOpenDrafts() throws Exception {
        String sessionId = createSession();
        addLine(sessionId, "Crate tomatoes", "100.00");

        MvcResult list = mockMvc.perform(get("/api/v1/purchasing/path-b/sessions")
                        .param("supplierId", supplierId)
                        .param("status", "draft")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode arr = objectMapper.readTree(list.getResponse().getContentAsString());
        assertThat(arr.isArray()).isTrue();
        assertThat(arr.size()).isEqualTo(1);
        assertThat(arr.get(0).get("id").asText()).isEqualTo(sessionId);
        assertThat(arr.get(0).get("supplierId").asText()).isEqualTo(supplierId);
        assertThat(arr.get(0).get("lineCount").asInt()).isEqualTo(1);
        assertThat(arr.get(0).get("totalAmount").decimalValue()).isEqualByComparingTo(new BigDecimal("100.00"));
    }

    @Test
    void postSession_partialReceive_postsSelectedLinesAndKeepsSessionDraft() throws Exception {
        String sessionId = createSession();
        String line1 = addLine(sessionId, "Crate tomatoes", "100.00");
        String line2 = addLine(sessionId, "Beans", "50.00");

        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":90,"wastageQty":10}]}
                """.formatted(line1, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode json = objectMapper.readTree(r.getResponse().getContentAsString());
        assertThat(json.get("sessionStatus").asText()).isEqualTo("draft");
        assertThat(json.get("linesPosted").asInt()).isEqualTo(1);
        assertThat(json.get("invoiceNumber").asText()).isEqualTo("PB-1");
        assertThat(json.get("grandTotal").decimalValue()).isEqualByComparingTo(new BigDecimal("100.00"));

        // One line posted, one still pending — session stays draft/editable.
        assertThat(rawPurchaseLineRepository.countBySessionIdAndLineStatus(sessionId, "posted")).isEqualTo(1);
        assertThat(rawPurchaseLineRepository.countBySessionIdAndLineStatus(sessionId, "pending")).isEqualTo(1);

        MvcResult detail = mockMvc.perform(get("/api/v1/purchasing/path-b/sessions/" + sessionId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(detail.getResponse().getContentAsString()).get("status").asText())
                .isEqualTo("draft");

        // Second receive on the same session gets the next sequential supply number.
        String postBody2 = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":50,"wastageQty":0}]}
                """.formatted(line2, itemId);
        MvcResult r2 = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody2)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json2 = objectMapper.readTree(r2.getResponse().getContentAsString());
        assertThat(json2.get("invoiceNumber").asText()).isEqualTo("PB-2");
        assertThat(json2.get("sessionStatus").asText()).isEqualTo("posted");
    }

    @Test
    void postPathB_makesTheSupplyUnitCostTheDefaultBuyingPrice() throws Exception {
        // Product created with a buying price of 50; its supplier link was seeded with the same default.
        var item = itemRepository.findById(itemId).orElseThrow();
        item.setBuyingPrice(new BigDecimal("50.00"));
        itemRepository.save(item);
        SupplierProduct link = new SupplierProduct();
        link.setBusinessId(TENANT);
        link.setSupplierId(supplierId);
        link.setItemId(itemId);
        link.setDefaultCostPrice(new BigDecimal("50.0000"));
        link.setActive(true);
        supplierProductRepository.save(link);

        // 10 units for 1,200 is 120 each. Neither the product nor the supplier link may stay on 50.
        postSupply(itemId, "1200.00", 10, 0);
        assertDefaultBuyingPrice("120.00");

        // The next supply, at another price, moves the defaults again.
        postSupply(itemId, "1100.00", 10, 0);
        assertDefaultBuyingPrice("110.00");
    }

    @Test
    void postPathB_withoutSupplierLink_stillUpdatesTheCatalogBuyingPrice() throws Exception {
        var item = itemRepository.findById(itemId).orElseThrow();
        item.setBuyingPrice(new BigDecimal("50.00"));
        itemRepository.save(item);

        postSupply(itemId, "600.00", 5, 0);

        assertThat(itemRepository.findById(itemId).orElseThrow().getBuyingPrice())
                .isEqualByComparingTo("120.00");
    }

    @Test
    void postPathB_wastageDoesNotInflateTheDefaultBuyingPrice() throws Exception {
        // 100 paid for 100 units received, 10 of which spoiled: 1.00 each, not 100 / 90.
        postSupply(itemId, "100.00", 90, 10);

        assertThat(itemRepository.findById(itemId).orElseThrow().getBuyingPrice())
                .isEqualByComparingTo("1.00");
    }

    @Test
    void postPathB_packageVariantDefaultsToThePricePerPackNotPerBaseUnit() throws Exception {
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

        // 2 trays for 560 is 280 a tray. The stock batch sits on the parent at about 9.33 an egg, but the
        // tray's own default buying price is per tray.
        postSupply(trayId, "560.00", 2, 0);

        assertThat(itemRepository.findById(trayId).orElseThrow().getBuyingPrice())
                .isEqualByComparingTo("280.00");
        assertThat(itemRepository.findById(parentId).orElseThrow().getBuyingPrice()).isNull();
    }

    private void postSupply(String purchasedItemId, String amount, int usableQty, int wastageQty) throws Exception {
        String sessionId = createSession();
        String lineId = addLine(sessionId, "Supply", amount);
        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":%d,"wastageQty":%d}]}
                """.formatted(lineId, purchasedItemId, usableQty, wastageQty);
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());
    }

    private void assertDefaultBuyingPrice(String expected) {
        assertThat(itemRepository.findById(itemId).orElseThrow().getBuyingPrice())
                .isEqualByComparingTo(expected);
        SupplierProduct link = supplierProductRepository.findBySupplierIdAndItemId(supplierId, itemId).orElseThrow();
        assertThat(link.getDefaultCostPrice()).isEqualByComparingTo(expected);
        assertThat(link.getLastCostPrice()).isEqualByComparingTo(expected);
    }

    @Test
    void addLineWithInlineCustomPack_expandsAndSnapshotsPackaging() throws Exception {
        String sessionId = createSession();
        String body = """
                {"description":"2 cartons of tomatoes","amountMoney":2400.00,
                 "suggestedItemId":"%s","purchaseUnit":"carton","purchaseQty":2,
                 "unitsPerPurchaseUnit":24,"packPrice":1200.00}
                """.formatted(itemId);

        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.draftQty").value(48))
                .andExpect(jsonPath("$.draftUnitCost").value(50.0))
                .andExpect(jsonPath("$.purchaseUnit").value("carton"))
                .andExpect(jsonPath("$.purchaseQty").value(2))
                .andExpect(jsonPath("$.unitsPerPurchaseUnit").value(24))
                .andExpect(jsonPath("$.packPrice").value(1200.0));
    }

    @Test
    void postPackagedLine_snapshotsInvoiceAndRejectsMismatchedQuantity() throws Exception {
        String sessionId = createSession();
        String addBody = """
                {"description":"2 cartons of tomatoes","amountMoney":2400.00,
                 "suggestedItemId":"%s","purchaseUnit":"carton","purchaseQty":2,
                 "unitsPerPurchaseUnit":24,"packPrice":1200.00}
                """.formatted(itemId);
        MvcResult added = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(addBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        String lineId = objectMapper.readTree(added.getResponse().getContentAsString()).get("id").asText();

        String mismatch = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":40,"wastageQty":0,
                 "purchaseQty":2,"purchaseUnit":"carton","unitsPerPurchaseUnit":24}]}
                """.formatted(lineId, itemId);
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(mismatch)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo("0");

        String changedSize = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":48,"wastageQty":0,
                 "purchaseQty":2,"purchaseUnit":"carton","unitsPerPurchaseUnit":20}]}
                """.formatted(lineId, itemId);
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(changedSize)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isConflict());

        String ok = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":48,"wastageQty":0,
                 "purchaseQty":2,"purchaseUnit":"carton","unitsPerPurchaseUnit":24}]}
                """.formatted(lineId, itemId);
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(ok)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo("48");
        SupplierInvoiceLine invoiceLine = supplierInvoiceLineRepository.findAll().getFirst();
        assertThat(invoiceLine.getPurchaseUnit()).isEqualTo("carton");
        assertThat(invoiceLine.getPurchaseQty()).isEqualByComparingTo("2");
        assertThat(invoiceLine.getUnitsPerPurchaseUnit()).isEqualByComparingTo("24");
        assertThat(invoiceLine.getPackPrice()).isEqualByComparingTo("1200");
    }

    @Test
    void packOptionChangeDoesNotRewritePostedHistory() throws Exception {
        ItemPackOption option = new ItemPackOption();
        option.setBusinessId(TENANT);
        option.setItemId(itemId);
        option.setPackUnit("carton");
        option.setUnitsPerPack(new java.math.BigDecimal("24"));
        option.setDefaultPackPrice(new java.math.BigDecimal("1200.00"));
        itemPackOptionRepository.save(option);

        String sessionId = createSession();
        String addBody = """
                {"description":"2 cartons of tomatoes","amountMoney":2400.00,
                 "suggestedItemId":"%s","purchaseQty":2,"packOptionId":"%s"}
                """.formatted(itemId, option.getId());
        MvcResult added = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(addBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.draftQty").value(48))
                .andExpect(jsonPath("$.purchaseUnit").value("carton"))
                .andReturn();
        String lineId = objectMapper.readTree(added.getResponse().getContentAsString()).get("id").asText();

        String ok = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":48,"wastageQty":0}]}
                """.formatted(lineId, itemId);
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(ok)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        MockHttpServletRequestBuilder patchOption = patch(
                "/api/v1/items/{id}/pack-options/{oid}", itemId, option.getId())
                .contentType(APPLICATION_JSON)
                .content("""
                        {"unitsPerPack":20,"defaultPackPrice":1000.00}
                        """);
        patchOption.header("X-Tenant-Id", TENANT)
                .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER);
        mockMvc.perform(patchOption).andExpect(status().isOk());

        SupplierInvoiceLine invoiceLine = supplierInvoiceLineRepository.findAll().getFirst();
        assertThat(invoiceLine.getUnitsPerPurchaseUnit()).isEqualByComparingTo("24");
        assertThat(invoiceLine.getPurchaseQty()).isEqualByComparingTo("2");
        assertThat(invoiceLine.getPackPrice()).isEqualByComparingTo("1200");
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo("48");

        // A new receipt uses the updated shape: 2 × 20 = 40 more units.
        String secondSession = createSession();
        MvcResult secondAdded = mockMvc.perform(post(
                        "/api/v1/purchasing/path-b/sessions/" + secondSession + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"description":"2 cartons of tomatoes","amountMoney":2000.00,
                                 "suggestedItemId":"%s","purchaseQty":2,"packOptionId":"%s"}
                                """.formatted(itemId, option.getId()))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.draftQty").value(40))
                .andReturn();
        String secondLineId = objectMapper.readTree(secondAdded.getResponse().getContentAsString())
                .get("id").asText();
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + secondSession + "/post")
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":40,"wastageQty":0}]}
                                """.formatted(secondLineId, itemId))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo("88");
    }

    private String createSession() throws Exception {
        String body = """
                {"supplierId":"%s","branchId":"%s","receivedAt":"%s","notes":"trip"}
                """.formatted(supplierId, branchId, Instant.parse("2026-05-01T10:00:00Z").toString());
        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    private String addLine(String sessionId, String description, String amount) throws Exception {
        String body = """
                {"description":"%s","amountMoney":%s}
                """.formatted(description, amount);
        MvcResult r = mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    private static Permission perm(String id, String key, String desc) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(desc);
        return p;
    }

    @Test
    void addLineWithPackOptionOnATraySku_isRejected() throws Exception {
        String trayId = createEggTray(TENANT, goodsTypeId);
        // Legacy data (V249 backfill) can carry a pack option on a pack SKU; using it must fail.
        ItemPackOption onTray = new ItemPackOption();
        onTray.setBusinessId(TENANT);
        onTray.setItemId(trayId);
        onTray.setPackUnit("tray");
        onTray.setUnitsPerPack(new BigDecimal("30"));
        itemPackOptionRepository.save(onTray);

        String sessionId = createSession();
        String body = """
                {"description":"2 trays","amountMoney":600.00,
                 "suggestedItemId":"%s","purchaseQty":2,"packOptionId":"%s"}
                """.formatted(trayId, onTray.getId());
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void addLineWithCustomPackOnATraySku_isRejected() throws Exception {
        String trayId = createEggTray(TENANT, goodsTypeId);
        String sessionId = createSession();
        String body = """
                {"description":"2 trays","amountMoney":600.00,"suggestedItemId":"%s",
                 "purchaseUnit":"tray","purchaseQty":2,"unitsPerPurchaseUnit":30}
                """.formatted(trayId);
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void postPackOnATraySku_isRejectedAndBooksNoStock() throws Exception {
        String trayId = createEggTray(TENANT, goodsTypeId);
        String parentId = itemRepository.findById(trayId).orElseThrow().getVariantOfItemId();
        String sessionId = createSession();
        String lineId = addLine(sessionId, "Eggs", "600.00");
        // 2 "packs of 30" of the tray = 60 trays' worth would land as 1,800 eggs.
        String postBody = """
                {"lines":[{"lineId":"%s","itemId":"%s","usableQty":60,"wastageQty":0,
                  "purchaseQty":2,"purchaseUnit":"tray","unitsPerPurchaseUnit":30}]}
                """.formatted(lineId, trayId);
        mockMvc.perform(post("/api/v1/purchasing/path-b/sessions/" + sessionId + "/post")
                        .contentType(APPLICATION_JSON)
                        .content(postBody)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
        BigDecimal parentStock = itemRepository.findById(parentId).orElseThrow().getCurrentStock();
        assertThat(parentStock == null ? BigDecimal.ZERO : parentStock).isEqualByComparingTo("0");
    }

    @Test
    void postTraysWithoutAPack_stillExpandsOnce() throws Exception {
        String trayId = createEggTray(TENANT, goodsTypeId);
        String parentId = itemRepository.findById(trayId).orElseThrow().getVariantOfItemId();
        postSupply(trayId, "600.00", 2, 0);
        assertThat(itemRepository.findById(parentId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo("60");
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
