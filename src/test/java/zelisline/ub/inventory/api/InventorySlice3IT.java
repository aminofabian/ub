package zelisline.ub.inventory.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.IdempotencyKeyRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.finance.LedgerAccountCodes;
import zelisline.ub.finance.application.LedgerAccountResolver;
import zelisline.ub.finance.domain.JournalEntry;
import zelisline.ub.finance.domain.JournalLine;
import zelisline.ub.finance.repository.JournalEntryRepository;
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
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.inventory.api.dto.PostStandaloneWastageRequest;
import zelisline.ub.inventory.api.dto.PostSupplierReturnRequest;
import zelisline.ub.inventory.api.dto.PostStockTransferRequest;
import zelisline.ub.inventory.api.dto.StockTransferCreatedResponse;
import zelisline.ub.inventory.application.InventoryTransferService;
import zelisline.ub.inventory.application.TransferCancelBackfillService;
import zelisline.ub.inventory.domain.StockTransfer;
import zelisline.ub.inventory.domain.SupplyBatch;
import zelisline.ub.inventory.repository.StockAdjustmentRequestRepository;
import zelisline.ub.inventory.repository.StockTakeSessionRepository;
import zelisline.ub.inventory.repository.StockTransferRepository;
import zelisline.ub.inventory.repository.SupplyBatchRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.domain.StockMovement;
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
class InventorySlice3IT {

    private static final String TENANT = "ffffffff-ffff-ffff-ffff-ffffffffffff";
    private static final String OTHER_TENANT = "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee";
    private static final String P_READ = "11111111-0000-0000-0000-000000000040";
    private static final String P_INV_T = "11111111-0000-0000-0000-000000000056";
    private static final String P_INV_W = "11111111-0000-0000-0000-000000000057";
    private static final String ROLE_OWNER = "22222222-0000-0000-0000-000000000077";
    private static final String ROLE_STAFF = "22222222-0000-0000-0000-000000000078";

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
    private SupplyBatchRepository supplyBatchRepository;
    @Autowired
    private StockMovementRepository stockMovementRepository;
    @Autowired
    private StockAdjustmentRequestRepository stockAdjustmentRequestRepository;
    @Autowired
    private StockTakeSessionRepository stockTakeSessionRepository;
    @Autowired
    private StockTransferRepository stockTransferRepository;
    @Autowired
    private InventoryTransferService inventoryTransferService;
    @Autowired
    private TransferCancelBackfillService transferCancelBackfillService;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JournalEntryRepository journalEntryRepository;
    @Autowired
    private JournalLineRepository journalLineRepository;
    @Autowired
    private LedgerAccountResolver ledgerAccountResolver;
    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User owner;
    private User branchStaff;
    private String branchAId;
    private String branchBId;
    private String itemId;
    private String sourceBatchId;

    @BeforeEach
    void seed() {
        idempotencyKeyRepository.deleteAll();
        journalLineRepository.deleteAll();
        journalEntryRepository.deleteAll();
        stockMovementRepository.deleteAll();
        inventoryBatchRepository.deleteAll();
        supplyBatchRepository.deleteAll();
        stockAdjustmentRequestRepository.deleteAll();
        stockTakeSessionRepository.deleteAll();
        stockTransferRepository.deleteAll();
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
        b.setName("Transfer Shop");
        b.setSlug("transfer-shop");
        b.setSettings("{}");
        businessRepository.save(b);

        Branch a = new Branch();
        a.setBusinessId(TENANT);
        a.setName("Warehouse A");
        branchRepository.save(a);
        branchAId = a.getId();

        Branch brB = new Branch();
        brB.setBusinessId(TENANT);
        brB.setName("Store B");
        branchRepository.save(brB);
        branchBId = brB.getId();

        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        String goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();

        permissionRepository.save(perm(P_READ, "catalog.items.read", "r"));
        permissionRepository.save(perm(P_INV_T, "inventory.transfer", "xfer"));
        permissionRepository.save(perm(P_INV_W, "inventory.write", "w"));

        Role ownerRole = new Role();
        ownerRole.setId(ROLE_OWNER);
        ownerRole.setBusinessId(null);
        ownerRole.setRoleKey("owner");
        ownerRole.setName("Owner");
        ownerRole.setSystem(true);
        roleRepository.save(ownerRole);
        for (String pid : List.of(P_READ, P_INV_T, P_INV_W)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_OWNER, pid));
            rolePermissionRepository.save(rp);
        }

        owner = new User();
        owner.setBusinessId(TENANT);
        owner.setEmail("owner-xfer@test");
        owner.setName("Owner");
        owner.setRoleId(ROLE_OWNER);
        owner.setStatus(UserStatus.ACTIVE);
        owner.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(owner);

        // Branch-scoped staff at the SENDING branch — must not be able to
        // confirm receipt for transfers addressed elsewhere.
        Role staffRole = new Role();
        staffRole.setId(ROLE_STAFF);
        staffRole.setBusinessId(null);
        staffRole.setRoleKey("manager");
        staffRole.setName("Manager");
        staffRole.setSystem(true);
        roleRepository.save(staffRole);
        for (String pid : List.of(P_READ, P_INV_T)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_STAFF, pid));
            rolePermissionRepository.save(rp);
        }
        branchStaff = new User();
        branchStaff.setBusinessId(TENANT);
        branchStaff.setEmail("staff-a-xfer@test");
        branchStaff.setName("Branch A Staff");
        branchStaff.setRoleId(ROLE_STAFF);
        branchStaff.setBranchId(branchAId);
        branchStaff.setStatus(UserStatus.ACTIVE);
        branchStaff.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(branchStaff);

        itemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-XFER", null, "Xfer Item", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, false, null, null, null, null),
                null
        ).body().id();

        Item item = itemRepository.findById(itemId).orElseThrow();
        item.setCurrentStock(new BigDecimal("10"));
        itemRepository.save(item);

        sourceBatchId = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
        inventoryBatchRepository.save(sourceBatch(sourceBatchId, branchAId, new BigDecimal("10")));
    }

    @Test
    void transfer_movesStockWithoutChangingItemTotal() throws Exception {
        String tid = createTransferViaApi(new BigDecimal("4"));

        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/complete")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        InventoryBatch src = inventoryBatchRepository.findById(sourceBatchId).orElseThrow();
        assertThat(src.getQuantityRemaining().setScale(2, RoundingMode.HALF_UP)).isEqualByComparingTo("6");

        List<InventoryBatch> atB = inventoryBatchRepository
                .findActiveBatchesForPreview(
                        TENANT,
                        itemId,
                        branchBId,
                        InventoryConstants.BATCH_STATUS_ACTIVE,
                        BigDecimal.ZERO
                );
        assertThat(atB).hasSize(1);
        assertThat(atB.getFirst().getQuantityRemaining().setScale(2, RoundingMode.HALF_UP)).isEqualByComparingTo("4");

        Item item = itemRepository.findById(itemId).orElseThrow();
        assertThat(item.getCurrentStock().setScale(2, RoundingMode.HALF_UP)).isEqualByComparingTo("10");

        List<StockMovement> moves = stockMovementRepository.findAll();
        assertThat(moves.stream().filter(m -> InventoryConstants.MOVEMENT_TRANSFER_OUT.equals(m.getMovementType())))
                .hasSize(1);
        assertThat(moves.stream().filter(m -> InventoryConstants.MOVEMENT_TRANSFER_IN.equals(m.getMovementType())))
                .hasSize(1);
    }

    @Test
    void transfer_staysInTransitUntilReceivingBranchConfirms() throws Exception {
        String tid = createTransferViaApi(new BigDecimal("4"));

        // Sending flips the transfer (and its destination batches) to in_transit;
        // goods are NOT sellable at the destination yet.
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/send")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("6");
        assertThat(inventoryBatchRepository.findActiveBatchesForPreview(
                        TENANT, itemId, branchBId,
                        InventoryConstants.BATCH_STATUS_ACTIVE, BigDecimal.ZERO))
                .as("destination stock must stay unsellable until receipt is confirmed")
                .isEmpty();

        // The list shows the pending transfer with item names resolved.
        mockMvc.perform(get("/api/v1/inventory/transfers")
                        .param("status", "in_transit")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(tid))
                .andExpect(jsonPath("$[0].status").value("in_transit"))
                .andExpect(jsonPath("$[0].lines[0].itemName").value("Xfer Item"))
                .andExpect(jsonPath("$[0].lines[0].quantity").value(4));

        // The receiving shop confirms physical receipt — only now does the
        // stock activate (become sellable) at the destination.
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/receive")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        List<InventoryBatch> atB = inventoryBatchRepository.findActiveBatchesForPreview(
                TENANT, itemId, branchBId,
                InventoryConstants.BATCH_STATUS_ACTIVE, BigDecimal.ZERO);
        assertThat(atB).hasSize(1);
        assertThat(atB.getFirst().getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("4");

        // Receiving is terminal for this transfer — it no longer lists as pending.
        mockMvc.perform(get("/api/v1/inventory/transfers")
                        .param("status", "in_transit")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void confirmReceipt_isRestrictedToReceivingBranchStaff() throws Exception {
        String tid = createTransferViaApi(new BigDecimal("2"));
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/send")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        // Branch-scoped staff at the SENDING branch cannot confirm receipt for
        // a transfer addressed to branch B.
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/receive")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, branchStaff.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_STAFF)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchAId))
                .andExpect(status().isForbidden());

        // Same for cancelling a delivery they didn't receive.
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/cancel")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, branchStaff.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_STAFF)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchAId))
                .andExpect(status().isForbidden());

        // Transfer is untouched — still in transit for the real receiver.
        assertThat(stockTransferRepository.findById(tid).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.TRANSFER_STATUS_IN_TRANSIT);

        // Unscoped owner (no branch header) confirms on behalf of branch B.
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/receive")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());
    }

    @Test
    void wastage_consumesAcrossBatchesWhenFirstBatchIsShort() throws Exception {
        // Item stock split across two batches: 1 (older) + 10. A single-batch
        // write-off rejected a spoil of 3 even though the item had 11 total.
        String olderBatchId = "cccccccc-cccc-cccc-cccc-cccccccccccc";
        InventoryBatch older = sourceBatch(olderBatchId, branchAId, new BigDecimal("1"));
        older.setReceivedAt(Instant.parse("2026-02-01T12:00:00Z")); // FIFO-first
        inventoryBatchRepository.save(older);

        PostStandaloneWastageRequest body = new PostStandaloneWastageRequest(
                branchAId, itemId, new BigDecimal("3"), new BigDecimal("1.00"),
                null, null, "SPOILAGE");
        mockMvc.perform(post("/api/v1/inventory/wastage")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated());

        // Cross-batch depletion: 1 from the older batch, 2 from the newer.
        assertThat(inventoryBatchRepository.findById(olderBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("0");
        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("8");

        // One wastage movement per depleted batch, same operation reference.
        List<StockMovement> wastage = stockMovementRepository.findAll().stream()
                .filter(m -> PurchasingConstants.MOVEMENT_WASTAGE.equals(m.getMovementType()))
                .toList();
        assertThat(wastage).hasSize(2);
        assertThat(wastage.get(0).getReferenceId())
                .isEqualTo(wastage.get(1).getReferenceId());
        // Item total reduced by the full spoil quantity.
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock()
                .setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("7");
    }

    @Test
    void wastage_supplierScopeWritesOffOnlyThatSuppliersBatch() throws Exception {
        String supplierA = "aaaaaaaa-0000-0000-0000-0000000000a1";
        String supplierB = "bbbbbbbb-0000-0000-0000-0000000000b1";
        String batchA = "dddddddd-0000-0000-0000-0000000000a1";
        String batchB = "eeeeeeee-0000-0000-0000-0000000000b1";

        InventoryBatch a = sourceBatch(batchA, branchAId, new BigDecimal("4"));
        a.setSupplierId(supplierA);
        inventoryBatchRepository.save(a);
        InventoryBatch b = sourceBatch(batchB, branchAId, new BigDecimal("6"));
        b.setSupplierId(supplierB);
        inventoryBatchRepository.save(b);

        PostStandaloneWastageRequest body = new PostStandaloneWastageRequest(
                branchAId, itemId, new BigDecimal("3"), new BigDecimal("1.00"),
                "crushed carton", null, "BREAKAGE", supplierA);
        MvcResult result = mockMvc.perform(post("/api/v1/inventory/wastage")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();

        assertThat(inventoryBatchRepository.findById(batchA).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("1");
        // Another supplier's batch — and the un-supplied opening lot — are untouched.
        assertThat(inventoryBatchRepository.findById(batchB).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("6");
        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("10");
        // The cached item count moves with the batch deduction as well.
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock()
                .setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("7");

        // The write-off is a real loss: bought stock debits inventory shrinkage at
        // the batch cost (not the client's unitCost), credits inventory, and is
        // tagged to the branch so branch P&L sees it.
        String jeId = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("journalEntryId").asText();
        JournalEntry je = journalEntryRepository.findById(jeId).orElseThrow();
        assertThat(je.getBranchId()).isEqualTo(branchAId);
        assertThat(je.getSourceType()).isEqualTo(InventoryConstants.JOURNAL_STANDALONE_WASTAGE);
        List<JournalLine> lines = journalLineRepository.findByJournalEntryId(jeId);
        String shrinkAccount = ledgerAccountResolver.resolveId(
                TENANT, LedgerAccountCodes.INVENTORY_SHRINKAGE);
        String inventoryAccount = ledgerAccountResolver.resolveId(
                TENANT, LedgerAccountCodes.INVENTORY);
        BigDecimal shrinkDebit = lines.stream()
                .filter(l -> shrinkAccount.equals(l.getLedgerAccountId()))
                .map(JournalLine::getDebit)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal inventoryCredit = lines.stream()
                .filter(l -> inventoryAccount.equals(l.getLedgerAccountId()))
                .map(JournalLine::getCredit)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(shrinkDebit).isEqualByComparingTo("10.50");
        assertThat(inventoryCredit).isEqualByComparingTo("10.50");
        BigDecimal debits = lines.stream().map(JournalLine::getDebit)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal credits = lines.stream().map(JournalLine::getCredit)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(debits).isEqualByComparingTo(credits);

        // The item timeline reads `reason`; the note and wastage category are visible.
        StockMovement stored = stockMovementRepository.findAll().stream()
                .filter(m -> PurchasingConstants.MOVEMENT_WASTAGE.equals(m.getMovementType()))
                .findFirst()
                .orElseThrow();
        assertThat(stored.getReason()).isEqualTo("BREAKAGE — crushed carton");
        assertThat(stored.getWastageReason()).isEqualTo("BREAKAGE");
        assertThat(stored.getQuantityDelta()).isEqualByComparingTo("-3");
    }

    @Test
    void wastage_supplierScopeRefusesWhenThatSupplierHasNoStock() throws Exception {
        String supplierA = "aaaaaaaa-0000-0000-0000-0000000000a2";

        PostStandaloneWastageRequest body = new PostStandaloneWastageRequest(
                branchAId, itemId, new BigDecimal("1"), new BigDecimal("1.00"),
                null, null, "SPOILAGE", supplierA);
        mockMvc.perform(post("/api/v1/inventory/wastage")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());

        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("10");
        assertThat(stockMovementRepository.findAll().stream()
                .filter(m -> PurchasingConstants.MOVEMENT_WASTAGE.equals(m.getMovementType())))
                .isEmpty();
    }

    @Test
    void wastage_sameIdempotencyKeyReplaysWithoutWritingOffTwice() throws Exception {
        String key = "spoil-" + UUID.randomUUID();
        PostStandaloneWastageRequest body = new PostStandaloneWastageRequest(
                branchAId, itemId, new BigDecimal("2"), new BigDecimal("1.00"),
                "paid retry", null, "SPOILAGE");
        String json = objectMapper.writeValueAsString(body);

        MvcResult first = mockMvc.perform(post("/api/v1/inventory/wastage")
                        .contentType(APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", key)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        MvcResult replay = mockMvc.perform(post("/api/v1/inventory/wastage")
                        .contentType(APPLICATION_JSON)
                        .content(json)
                        .header("Idempotency-Key", key)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn();
        assertThat(replay.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());

        // One deduction and one loss journal, not two.
        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("8");
        assertThat(stockMovementRepository.findAll().stream()
                .filter(m -> PurchasingConstants.MOVEMENT_WASTAGE.equals(m.getMovementType())))
                .hasSize(1);
        assertThat(journalEntryRepository.findAll().stream()
                .filter(je -> InventoryConstants.JOURNAL_STANDALONE_WASTAGE.equals(je.getSourceType())))
                .hasSize(1);

        // The same key with a different body is a conflict, not a second write-off.
        PostStandaloneWastageRequest changed = new PostStandaloneWastageRequest(
                branchAId, itemId, new BigDecimal("1"), new BigDecimal("1.00"),
                "paid retry", null, "SPOILAGE");
        mockMvc.perform(post("/api/v1/inventory/wastage")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(changed))
                        .header("Idempotency-Key", key)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isConflict());
        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("8");
    }

    @Test
    void transferCancel_restoresSourceBatch() throws Exception {
        String tid = createTransferViaApi(new BigDecimal("4"));
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/send")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("6");

        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/cancel")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        // Source batch restored to its pre-send quantity, transfer cancelled, dest discarded.
        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("10");
        assertThat(stockTransferRepository.findById(tid).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.TRANSFER_STATUS_CANCELLED);
        assertThat(inventoryBatchRepository.findActiveBatchesForPreview(
                        TENANT, itemId, branchBId,
                        InventoryConstants.BATCH_STATUS_ACTIVE, BigDecimal.ZERO))
                .isEmpty();
    }

    @Test
    void transferCancel_draftDiscardsWithoutMovingStock() throws Exception {
        String tid = createTransferViaApi(new BigDecimal("4"));
        assertThat(stockTransferRepository.findById(tid).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.TRANSFER_STATUS_DRAFT);

        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/cancel")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, branchStaff.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_STAFF)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchAId))
                .andExpect(status().isNoContent());

        assertThat(stockTransferRepository.findById(tid).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.TRANSFER_STATUS_CANCELLED);
        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("10");
        assertThat(stockMovementRepository.count()).isZero();

        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/send")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isConflict());
    }

    @Test
    void transferCancel_draftFromUnrelatedBranchIsForbidden() throws Exception {
        String tid = createTransferViaApi(new BigDecimal("1"));

        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/cancel")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, branchStaff.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_STAFF)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, "99999999-9999-9999-9999-999999999999"))
                .andExpect(status().isForbidden());

        assertThat(stockTransferRepository.findById(tid).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.TRANSFER_STATUS_DRAFT);
    }

    @Test
    void transferCancel_reopensSupplyBatchClosedBySend() throws Exception {
        String supplyId = "dddddddd-dddd-dddd-dddd-dddddddddddd";
        SupplyBatch sb = new SupplyBatch();
        sb.setId(supplyId);
        sb.setBusinessId(TENANT);
        sb.setBranchId(branchAId);
        sb.setBatchNumber("SB-CANCEL1");
        sb.setSourceType("test");
        sb.setSourceId(UUID.randomUUID().toString());
        sb.setItemCount(1);
        sb.setTotalInitialQuantity(new BigDecimal("10"));
        sb.setTotalRemainingQuantity(new BigDecimal("10"));
        sb.setReceivedAt(Instant.parse("2026-03-01T12:00:00Z"));
        sb.setStatus(InventoryConstants.SUPPLY_BATCH_STATUS_ACTIVE);
        supplyBatchRepository.save(sb);
        InventoryBatch line = inventoryBatchRepository.findById(sourceBatchId).orElseThrow();
        line.setSupplyBatchId(supplyId);
        inventoryBatchRepository.save(line);

        String tid = createTransferViaApi(new BigDecimal("10"));
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/send")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        // Sending the whole batch depleted the line and auto-closed the supply batch.
        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.BATCH_STATUS_DEPLETED);
        assertThat(supplyBatchRepository.findById(supplyId).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.SUPPLY_BATCH_STATUS_CLOSED);

        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/cancel")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        // Source line restored and sellable again; supply batch reopened.
        InventoryBatch restored = inventoryBatchRepository.findById(sourceBatchId).orElseThrow();
        assertThat(restored.getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("10");
        assertThat(restored.getStatus()).isEqualTo(InventoryConstants.BATCH_STATUS_ACTIVE);
        assertThat(supplyBatchRepository.findById(supplyId).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.SUPPLY_BATCH_STATUS_ACTIVE);
        assertThat(inventoryBatchRepository.findActiveBatchesForPreview(
                        TENANT, itemId, branchAId,
                        InventoryConstants.BATCH_STATUS_ACTIVE, BigDecimal.ZERO))
                .hasSize(1);
    }

    @Test
    void transferCancelBackfill_restoresSourceAndReopensSupplyBatch() throws Exception {
        String supplyId = "dddddddd-dddd-dddd-dddd-dddddddddddd";
        SupplyBatch sb = new SupplyBatch();
        sb.setId(supplyId);
        sb.setBusinessId(TENANT);
        sb.setBranchId(branchAId);
        sb.setBatchNumber("SB-BACKFILL1");
        sb.setSourceType("test");
        sb.setSourceId(UUID.randomUUID().toString());
        sb.setItemCount(1);
        sb.setTotalInitialQuantity(new BigDecimal("10"));
        sb.setTotalRemainingQuantity(new BigDecimal("10"));
        sb.setReceivedAt(Instant.parse("2026-03-01T12:00:00Z"));
        sb.setStatus(InventoryConstants.SUPPLY_BATCH_STATUS_ACTIVE);
        supplyBatchRepository.save(sb);
        InventoryBatch line = inventoryBatchRepository.findById(sourceBatchId).orElseThrow();
        line.setSupplyBatchId(supplyId);
        inventoryBatchRepository.save(line);

        String tid = createTransferViaApi(new BigDecimal("10"));
        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/send")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        // Simulate a cancel from before the fix: transfer marked cancelled, source never restored.
        StockTransfer t = stockTransferRepository.findById(tid).orElseThrow();
        t.setStatus(InventoryConstants.TRANSFER_STATUS_CANCELLED);
        stockTransferRepository.save(t);

        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("0");
        assertThat(supplyBatchRepository.findById(supplyId).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.SUPPLY_BATCH_STATUS_CLOSED);

        TransferCancelBackfillService.BackfillSummary summary =
                transferCancelBackfillService.run(TENANT, null);
        assertThat(summary.sourceBatchesRestored()).isEqualTo(1);
        assertThat(summary.totalRestored()).isEqualByComparingTo("10");

        InventoryBatch restored = inventoryBatchRepository.findById(sourceBatchId).orElseThrow();
        assertThat(restored.getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("10");
        assertThat(restored.getStatus()).isEqualTo(InventoryConstants.BATCH_STATUS_ACTIVE);
        assertThat(supplyBatchRepository.findById(supplyId).orElseThrow().getStatus())
                .isEqualTo(InventoryConstants.SUPPLY_BATCH_STATUS_ACTIVE);

        // Idempotent: a second run finds nothing left to restore.
        assertThat(transferCancelBackfillService.run(TENANT, null).sourceBatchesRestored()).isZero();
    }

    @Test
    void returnToSupplier_depletesStockAndNetsOnHand() throws Exception {
        PostSupplierReturnRequest body = new PostSupplierReturnRequest(
                branchAId, itemId, new BigDecimal("3"), "sup-1", null, "damaged crate");
        mockMvc.perform(post("/api/v1/inventory/return-to-supplier")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated());

        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("7");
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock()
                .setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("7");
        assertThat(stockMovementRepository.findAll().stream()
                .filter(m -> InventoryConstants.MOVEMENT_RETURN_TO_SUPPLIER.equals(m.getMovementType()))
                .toList())
                .hasSize(1);
    }

    @Test
    void wastage_writesOffStockEvenWhenSupplyBatchHeaderIsClosed() throws Exception {
        // Grocery on-hand sums active inventory lines; sale picks exclude closed
        // supply headers. Spoils must still write off physical remaining qty.
        String supplyId = "dddddddd-dddd-dddd-dddd-dddddddddddd";
        SupplyBatch closed = new SupplyBatch();
        closed.setId(supplyId);
        closed.setBusinessId(TENANT);
        closed.setBranchId(branchAId);
        closed.setBatchNumber("SB-CLOSED1");
        closed.setSourceType("test");
        closed.setSourceId(UUID.randomUUID().toString());
        closed.setItemCount(1);
        closed.setTotalInitialQuantity(new BigDecimal("10"));
        closed.setTotalRemainingQuantity(new BigDecimal("4"));
        closed.setReceivedAt(Instant.parse("2026-03-01T12:00:00Z"));
        closed.setStatus(InventoryConstants.SUPPLY_BATCH_STATUS_CLOSED);
        closed.setClosedAt(Instant.parse("2026-03-02T12:00:00Z"));
        supplyBatchRepository.save(closed);

        InventoryBatch line = inventoryBatchRepository.findById(sourceBatchId).orElseThrow();
        line.setSupplyBatchId(supplyId);
        line.setQuantityRemaining(new BigDecimal("4"));
        inventoryBatchRepository.save(line);
        Item item = itemRepository.findById(itemId).orElseThrow();
        item.setCurrentStock(new BigDecimal("4"));
        itemRepository.save(item);

        // Sale-style preview pool is empty (closed supply excluded)…
        assertThat(inventoryBatchRepository.findActiveBatchesForPreview(
                        TENANT, itemId, branchAId,
                        InventoryConstants.BATCH_STATUS_ACTIVE, BigDecimal.ZERO))
                .isEmpty();

        PostStandaloneWastageRequest body = new PostStandaloneWastageRequest(
                branchAId, itemId, new BigDecimal("2"), new BigDecimal("1.00"),
                null, null, "SPOILAGE");
        mockMvc.perform(post("/api/v1/inventory/wastage")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated());

        assertThat(inventoryBatchRepository.findById(sourceBatchId).orElseThrow()
                .getQuantityRemaining().setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("2");
        assertThat(itemRepository.findById(itemId).orElseThrow().getCurrentStock()
                .setScale(2, RoundingMode.HALF_UP))
                .isEqualByComparingTo("2");
    }

    @Test
    void create_rejectsBranchFromAnotherTenant() throws Exception {
        Business other = new Business();
        other.setId(OTHER_TENANT);
        other.setName("Other");
        other.setSlug("other-shop");
        other.setSettings("{}");
        businessRepository.save(other);
        Branch foreign = new Branch();
        foreign.setBusinessId(OTHER_TENANT);
        foreign.setName("Elsewhere");
        branchRepository.save(foreign);

        PostStockTransferRequest body = new PostStockTransferRequest(
                branchAId,
                foreign.getId(),
                null,
                List.of(new PostStockTransferRequest.Line(itemId, new BigDecimal("1")))
        );

        mockMvc.perform(post("/api/v1/inventory/transfers")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
    }

    @Test
    void completeRollsBackWhenLaterLineHasInsufficientStock() {
        String transferId = transactionTemplate.execute(status -> {
            StockTransferCreatedResponse r = inventoryTransferService.createDraft(
                    TENANT,
                    new PostStockTransferRequest(
                            branchAId,
                            branchBId,
                            null,
                            List.of(
                                    new PostStockTransferRequest.Line(itemId, new BigDecimal("10")),
                                    new PostStockTransferRequest.Line(itemId, new BigDecimal("1"))
                            )
                    ),
                    owner.getId()
            );
            return r.id();
        });

        Throwable thrown = catchThrowable(() ->
                transactionTemplate.executeWithoutResult(st ->
                        inventoryTransferService.completeTransfer(TENANT, transferId, owner.getId())
                ));

        assertThat(thrown).isNotNull();
        boolean found = false;
        for (Throwable c = thrown; c != null; c = c.getCause()) {
            if (c instanceof ResponseStatusException) {
                found = true;
                break;
            }
        }
        assertThat(found).isTrue();

        InventoryBatch src = inventoryBatchRepository.findById(sourceBatchId).orElseThrow();
        assertThat(src.getQuantityRemaining().setScale(2, RoundingMode.HALF_UP)).isEqualByComparingTo("10");
        assertThat(stockMovementRepository.count()).isZero();
    }

    @Test
    void secondCompleteReturnsConflict() throws Exception {
        String tid = createTransferViaApi(new BigDecimal("1"));

        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/complete")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/v1/inventory/transfers/" + tid + "/complete")
                        .contentType(APPLICATION_JSON)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isConflict());
    }

    private String createTransferViaApi(BigDecimal qty) throws Exception {
        PostStockTransferRequest body = new PostStockTransferRequest(
                branchAId,
                branchBId,
                null,
                List.of(new PostStockTransferRequest.Line(itemId, qty))
        );
        String json = mockMvc.perform(post("/api/v1/inventory/transfers")
                        .contentType(APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return objectMapper.readValue(json, StockTransferCreatedResponse.class).id();
    }

    private InventoryBatch sourceBatch(String id, String branchId, BigDecimal qty) {
        InventoryBatch b = new InventoryBatch();
        b.setId(id);
        b.setBusinessId(TENANT);
        b.setBranchId(branchId);
        b.setItemId(itemId);
        b.setSupplierId(null);
        b.setBatchNumber("SRC-" + id.substring(0, 8));
        b.setSourceType("test");
        b.setSourceId(UUID.randomUUID().toString());
        b.setInitialQuantity(qty);
        b.setQuantityRemaining(qty);
        b.setUnitCost(new BigDecimal("3.5000"));
        b.setReceivedAt(Instant.parse("2026-03-01T12:00:00Z"));
        b.setStatus(InventoryConstants.BATCH_STATUS_ACTIVE);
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
