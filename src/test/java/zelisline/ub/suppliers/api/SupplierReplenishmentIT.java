package zelisline.ub.suppliers.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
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
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.purchasing.PurchasingConstants;
import zelisline.ub.purchasing.domain.GoodsReceipt;
import zelisline.ub.purchasing.domain.GoodsReceiptLine;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.domain.PurchaseOrder;
import zelisline.ub.purchasing.domain.PurchaseOrderLine;
import zelisline.ub.purchasing.domain.SupplierInvoice;
import zelisline.ub.purchasing.domain.TillPrintJob;
import zelisline.ub.purchasing.domain.SupplierInvoiceLine;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.GoodsReceiptLineRepository;
import zelisline.ub.purchasing.repository.GoodsReceiptRepository;
import zelisline.ub.purchasing.repository.PurchaseOrderLineRepository;
import zelisline.ub.purchasing.repository.PurchaseOrderRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.purchasing.repository.TillPrintJobRepository;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.suppliers.domain.Supplier;
import zelisline.ub.suppliers.domain.SupplierProduct;
import zelisline.ub.suppliers.repository.SupplierOrderActivityRepository;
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
class SupplierReplenishmentIT {

    private static final String TENANT = "cccccccc-cccc-cccc-cccc-cccccccccccc";
    private static final String OTHER_TENANT = "dddddddd-dddd-dddd-dddd-dddddddddddd";

    private static final String P_ITEM_READ = "11111111-0000-0000-0000-000000000040";
    private static final String P_ITEM_WRITE = "11111111-0000-0000-0000-000000000041";
    private static final String P_PATH_A_READ = "11111111-0000-0000-0000-000000000049";
    private static final String P_PATH_A_WRITE = "11111111-0000-0000-0000-000000000050";

    private static final String ROLE_OWNER = "22222222-0000-0000-0000-000000000001";
    private static final String ROLE_CASHIER = "22222222-0000-0000-0000-000000000004";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private BusinessRepository businessRepository;
    @Autowired private BranchRepository branchRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private ItemTypeRepository itemTypeRepository;
    @Autowired private ItemRepository itemRepository;
    @Autowired private SupplierRepository supplierRepository;
    @Autowired private SupplierProductRepository supplierProductRepository;
    @Autowired private SupplierOrderActivityRepository activityRepository;
    @Autowired private CatalogBootstrapService catalogBootstrapService;
    @Autowired private ItemCatalogService itemCatalogService;
    @Autowired private PurchaseOrderRepository purchaseOrderRepository;
    @Autowired private PurchaseOrderLineRepository purchaseOrderLineRepository;
    @Autowired private InventoryBatchRepository inventoryBatchRepository;
    @Autowired private GoodsReceiptLineRepository goodsReceiptLineRepository;
    @Autowired private GoodsReceiptRepository goodsReceiptRepository;
    @Autowired private SupplierInvoiceRepository supplierInvoiceRepository;
    @Autowired private SupplierInvoiceLineRepository supplierInvoiceLineRepository;
    @Autowired private TillPrintJobRepository tillPrintJobRepository;
    @Autowired private SaleRepository saleRepository;
    @Autowired private SaleItemRepository saleItemRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User owner;
    private User cashier;
    private User otherOwner;
    private String branchId;
    private String otherBranchId;
    private String supplierId;
    private String otherSupplierId;
    private String goodsTypeId;

    @BeforeEach
    void seed() {
        jdbcTemplate.update("DELETE FROM sale_items WHERE business_id IN (?, ?)", TENANT, OTHER_TENANT);
        jdbcTemplate.update("DELETE FROM sales WHERE business_id IN (?, ?)", TENANT, OTHER_TENANT);
        jdbcTemplate.update("DELETE FROM goods_receipt_lines WHERE business_id IN (?, ?)", TENANT, OTHER_TENANT);
        jdbcTemplate.update("DELETE FROM goods_receipts WHERE business_id IN (?, ?)", TENANT, OTHER_TENANT);
        activityRepository.deleteAll();
        tillPrintJobRepository.deleteAll();
        purchaseOrderLineRepository.deleteAll();
        purchaseOrderRepository.deleteAll();
        supplierInvoiceLineRepository.deleteAll();
        supplierInvoiceRepository.deleteAll();
        inventoryBatchRepository.deleteAll();
        supplierProductRepository.deleteAll();
        supplierRepository.deleteAll();
        itemRepository.deleteAll();
        itemTypeRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        business(TENANT, "replenishment-shop");
        business(OTHER_TENANT, "other-replenishment-shop");
        branchId = branch(TENANT, "Main shop");
        otherBranchId = branch(OTHER_TENANT, "Their shop");
        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();

        permissionRepository.save(perm(P_ITEM_READ, "catalog.items.read"));
        permissionRepository.save(perm(P_ITEM_WRITE, "catalog.items.write"));
        permissionRepository.save(perm(P_PATH_A_READ, "purchasing.path_a.read"));
        permissionRepository.save(perm(P_PATH_A_WRITE, "purchasing.path_a.write"));

        role(ROLE_OWNER, "owner", List.of(P_ITEM_READ, P_ITEM_WRITE, P_PATH_A_READ, P_PATH_A_WRITE));
        // The shipped cashier role holds catalog read only: purchasing is not a cashier grant.
        role(ROLE_CASHIER, "cashier", List.of(P_ITEM_READ));

        owner = user("owner@replenish", TENANT, ROLE_OWNER, null);
        cashier = user("cashier@replenish", TENANT, ROLE_CASHIER, branchId);
        otherOwner = user("owner@other-replenish", OTHER_TENANT, ROLE_OWNER, null);

        Supplier supplier = supplier(TENANT, "Main Supplier");
        supplierId = supplier.getId();
        otherSupplierId = supplier(TENANT, "Other Supplier").getId();
    }

    // ── Tests ────────────────────────────────────────────────────────────────

    @Test
    void generate_createsADraftFromSupplierHistoryAndLowStockOnly() throws Exception {
        String sugar = item("SUGAR-1KG", "Sugar 1kg", "5", "20");
        var sugarEntity = itemRepository.findById(sugar).orElseThrow();
        sugarEntity.setBarcode("692721700127");
        itemRepository.save(sugarEntity);
        link(supplierId, sugar, "12", null, null);
        stock(sugar, "4");
        history(supplierId, sugar, "20", "12");

        String soap = item("SOAP-BAR", "Soap bar", "5", null);
        link(supplierId, soap, "5", null, null);
        stock(soap, "100");

        // Never linked, but this supplier has actually sold it to the shop before.
        String oil = item("COOKING-OIL", "Cooking oil 1L", "3", null);
        stock(oil, "0");
        history(supplierId, oil, "10", "7");

        String noLevel = item("NO-LEVEL", "No reorder level", null, null);
        link(supplierId, noLevel, "2", null, null);
        stock(noLevel, "0");

        String theirs = item("THEIRS", "Another supplier's product", "5", "20");
        link(otherSupplierId, theirs, "9", null, null);
        stock(theirs, "0");

        String covered = item("COVERED", "Already on order", "5", "20");
        link(supplierId, covered, "3", null, null);
        stock(covered, "2");
        openOrder(supplierId, branchId, PurchasingConstants.PO_DRAFT, covered, "30");

        MvcResult result = mockMvc.perform(post(ordersPath())
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"" + branchId + "\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reusedExistingDraft").value(false))
                .andExpect(jsonPath("$.order.status").value("draft"))
                .andExpect(jsonPath("$.order.source").value("replenishment"))
                .andExpect(jsonPath("$.order.lineCount").value(2))
                .andExpect(jsonPath("$.order.lines.length()").value(2))
                .andExpect(jsonPath("$.consideredCount").value(5))
                .andReturn();

        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        JsonNode lines = body.get("order").get("lines");
        JsonNode sugarLine = findLine(lines, sugar);
        JsonNode oilLine = findLine(lines, oil);
        assertThat(sugarLine.get("qtyOrdered").decimalValue()).isEqualByComparingTo("16");
        assertThat(sugarLine.get("barcode").asText()).isEqualTo("692721700127");
        assertThat(sugarLine.get("unitEstimatedCost").decimalValue()).isEqualByComparingTo("12");
        assertThat(sugarLine.get("lineTotal").decimalValue()).isEqualByComparingTo("192.00");
        assertThat(sugarLine.get("stockOnHand").decimalValue()).isEqualByComparingTo("4");
        assertThat(oilLine.get("qtyOrdered").decimalValue()).isEqualByComparingTo("10");
        assertThat(oilLine.get("unitEstimatedCost").decimalValue()).isEqualByComparingTo("7");
        assertThat(body.get("order").get("total").decimalValue()).isEqualByComparingTo("262.00");

        assertThat(body.get("order").get("poNumber").asText()).startsWith("PO-");
        String poId = body.get("order").get("id").asText();
        PurchaseOrder po = purchaseOrderRepository.findById(poId).orElseThrow();
        assertThat(po.getStatus()).isEqualTo(PurchasingConstants.PO_DRAFT);
        assertThat(po.getSource()).isEqualTo(PurchasingConstants.PO_SOURCE_REPLENISHMENT);
        assertThat(po.getSentToSupplierAt()).isNull();
        assertThat(purchaseOrderLineRepository.findByPurchaseOrderIdOrderBySortOrderAscIdAsc(poId)).hasSize(2);

        assertThat(activityRepository.findByBusinessIdAndPurchaseOrderIdOrderByCreatedAtAscIdAsc(TENANT, poId))
                .extracting(a -> a.getEvent())
                .containsExactly("generated");
    }

    @Test
    void generateAgain_reusesTheWaitingDraftInsteadOfCreatingAnother() throws Exception {
        String sugar = item("SUGAR-REUSE", "Sugar reuse", "5", "20");
        link(supplierId, sugar, "12", null, null);
        stock(sugar, "1");

        JsonNode first = generateAs(owner, ROLE_OWNER, null);
        String poId = first.get("order").get("id").asText();

        JsonNode second = generateAs(owner, ROLE_OWNER, null);
        assertThat(second.get("reusedExistingDraft").asBoolean()).isTrue();
        assertThat(second.get("order").get("id").asText()).isEqualTo(poId);
        assertThat(second.get("message").asText()).contains(poId.isEmpty() ? "" : second.get("order").get("poNumber").asText());

        long generated = purchaseOrderRepository.findAll().stream()
                .filter(p -> PurchasingConstants.PO_SOURCE_REPLENISHMENT.equals(p.getSource()))
                .count();
        assertThat(generated).isEqualTo(1);
    }

    @Test
    void generateAgain_refreshesAnUntouchedDraftWithTheFullLatestList() throws Exception {
        String first = item("REFRESH-A", "Refresh apple", "5", "20");
        link(supplierId, first, "10", null, null);
        stock(first, "4");
        String second = item("REFRESH-B", "Refresh banana", "5", "20");
        link(supplierId, second, "10", null, null);
        stock(second, "4");

        JsonNode before = generateAs(owner, ROLE_OWNER, null);
        String poId = before.get("order").get("id").asText();
        assertThat(before.get("order").get("lines")).hasSize(2);

        // A third low product this supplier carries turns up after the first check,
        // while the second product is topped up and no longer needs ordering.
        String third = item("REFRESH-C", "Refresh cherry", "3", "10");
        link(supplierId, third, "10", null, null);
        stock(third, "0");
        stock(second, "100");

        // Pressing Generate again refreshes the waiting draft instead of hiding
        // the new suggestion behind the old one-line order.
        JsonNode refreshed = generateAs(owner, ROLE_OWNER, null);
        assertThat(refreshed.get("reusedExistingDraft").asBoolean()).isTrue();
        assertThat(refreshed.get("order").get("id").asText()).isEqualTo(poId);
        assertThat(refreshed.get("message").asText()).contains("refreshed");
        JsonNode lines = refreshed.get("order").get("lines");
        assertThat(lines).hasSize(2);
        findLine(lines, first);
        findLine(lines, third);
        boolean stillHasSecond = false;
        for (JsonNode line : lines) {
            if (second.equals(line.get("itemId").asText())) stillHasSecond = true;
        }
        assertThat(stillHasSecond).isFalse();

        // Once the reviewer has edited the draft, Generate must not clobber those
        // edits: it says so and leaves the list alone.
        String firstLineId = findLine(lines, first).get("id").asText();
        mockMvc.perform(patch(ordersPath() + "/" + poId + "/lines/" + firstLineId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"qtyOrdered\":7}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());
        String fourth = item("REFRESH-D", "Refresh date", "3", "10");
        link(supplierId, fourth, "10", null, null);
        stock(fourth, "0");

        JsonNode afterEdit = generateAs(owner, ROLE_OWNER, null);
        assertThat(afterEdit.get("reusedExistingDraft").asBoolean()).isTrue();
        assertThat(afterEdit.get("message").asText()).contains("already has your edits");
        assertThat(afterEdit.get("order").get("lines")).hasSize(2);
        assertThat(findLine(afterEdit.get("order").get("lines"), first)
                .get("qtyOrdered").decimalValue()).isEqualByComparingTo("7");
    }

    @Test
    void activityWindow_keepsOnlyProductsSoldOrBoughtInTheChosenPeriod() throws Exception {
        Instant now = Instant.now();
        String sold = item("FILTER-SOLD", "Filter sold", "5", "20");
        link(supplierId, sold, "10", null, null);
        stock(sold, "1");
        sale(sold, now.minus(2, java.time.temporal.ChronoUnit.DAYS), branchId);

        String bought = item("FILTER-BOUGHT", "Filter bought", "5", "20");
        link(supplierId, bought, "10", null, null);
        stock(bought, "1");
        purchaseReceipt(bought, now.minus(10, java.time.temporal.ChronoUnit.DAYS));

        String quiet = item("FILTER-QUIET", "Filter quiet", "5", "20");
        link(supplierId, quiet, "10", null, null);
        stock(quiet, "1");
        sale(quiet, now.minus(45, java.time.temporal.ChronoUnit.DAYS), branchId);
        purchaseReceipt(quiet, now.minus(50, java.time.temporal.ChronoUnit.DAYS));

        String otherBranchSale = item("FILTER-ELSEWHERE", "Filter elsewhere", "5", "20");
        link(supplierId, otherBranchSale, "10", null, null);
        stock(otherBranchSale, "1");
        String secondBranch = branch(TENANT, "Second shop");
        sale(otherBranchSale, now.minus(1, java.time.temporal.ChronoUnit.DAYS), secondBranch);

        String voided = item("FILTER-VOIDED", "Filter voided", "5", "20");
        link(supplierId, voided, "10", null, null);
        stock(voided, "1");
        sale(voided, now.minus(2, java.time.temporal.ChronoUnit.DAYS), branchId,
                "voided", now.minus(1, java.time.temporal.ChronoUnit.HOURS));

        JsonNode body = generateAs(owner, ROLE_OWNER, null, 30);

        assertThat(body.get("activityWindowDays").asInt()).isEqualTo(30);
        assertThat(body.get("activityFilteredCount").asInt()).isEqualTo(3);
        JsonNode lines = body.get("order").get("lines");
        assertThat(lines).hasSize(2);
        JsonNode soldLine = findLine(lines, sold);
        assertThat(soldLine.get("lastSoldAt").asText()).isNotBlank();
        assertThat(soldLine.get("lastBoughtAt").isNull()).isTrue();
        JsonNode boughtLine = findLine(lines, bought);
        assertThat(boughtLine.get("lastBoughtAt").asText()).isNotBlank();
        assertThat(boughtLine.get("lastSoldAt").isNull()).isTrue();

        JsonNode skipped = body.get("skipped");
        assertThat(hasSkippedReason(skipped, quiet, "last 30 days")).isTrue();
        assertThat(hasSkippedReason(skipped, otherBranchSale, "last 30 days")).isTrue();
        assertThat(hasSkippedReason(skipped, voided, "last 30 days")).isTrue();
        assertThat(body.get("order").get("notes").asText())
                .contains("Only products sold or bought in the last 30 days were included");
    }

    @Test
    void activityWindow_doesNotCreditASharedStockVariantWithItsParentsSale() throws Exception {
        Instant now = Instant.now();
        String parent = item("VARIANT-PARENT", "Filter mango", "5", "20");
        link(supplierId, parent, "10", null, null);
        stock(parent, "1");
        sale(parent, now.minus(2, java.time.temporal.ChronoUnit.DAYS), branchId);

        String variant = itemCatalogService.createVariant(
                TENANT,
                parent,
                new CreateVariantRequest(
                        "VARIANT-PARENT-TRAY", "Tray", null, "Filter mango tray",
                        null, null, null, null,
                        false, true, false, true,
                        "tray", new BigDecimal("2"),
                        null, null, null,
                        null, null, new BigDecimal("5"), new BigDecimal("20"),
                        null, null, null
                ),
                null
        ).id();
        link(supplierId, variant, "10", null, null);

        JsonNode body = generateAs(owner, ROLE_OWNER, null, 30);

        JsonNode lines = body.get("order").get("lines");
        assertThat(lines).hasSize(1);
        findLine(lines, parent);
        boolean variantOrdered = false;
        for (JsonNode line : lines) {
            if (variant.equals(line.get("itemId").asText())) variantOrdered = true;
        }
        assertThat(variantOrdered).isFalse();
        assertThat(body.get("activityFilteredCount").asInt()).isEqualTo(1);
        assertThat(hasSkippedReason(body.get("skipped"), variant, "last 30 days")).isTrue();
    }

    @Test
    void activitySwitch_removesQuietLinesThenRestoresThemWithoutLosingReviewerEdits() throws Exception {
        Instant now = Instant.now();
        String sold = item("SWITCH-SOLD", "Switch sold", "5", "20");
        link(supplierId, sold, "10", null, null);
        stock(sold, "1");
        sale(sold, now.minus(2, java.time.temporal.ChronoUnit.DAYS), branchId);

        String bought = item("SWITCH-BOUGHT", "Switch bought", "5", "20");
        link(supplierId, bought, "10", null, null);
        stock(bought, "1");
        purchaseReceipt(bought, now.minus(10, java.time.temporal.ChronoUnit.DAYS));

        JsonNode first = generateAs(owner, ROLE_OWNER, null, 30);
        assertThat(first.get("order").get("lines")).hasSize(2);
        String poId = first.get("order").get("id").asText();
        String soldLineId = findLine(first.get("order").get("lines"), sold).get("id").asText();
        mockMvc.perform(patch(ordersPath() + "/" + poId + "/lines/" + soldLineId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"qtyOrdered\":7}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        // A seven-day filter drops the product last bought ten days ago, but
        // leaves the reviewer's changed quantity on the product that still sold.
        JsonNode sevenDays = generateAs(owner, ROLE_OWNER, null, 7);
        assertThat(sevenDays.get("activityWindowDays").asInt()).isEqualTo(7);
        assertThat(sevenDays.get("activityFilteredCount").asInt()).isEqualTo(1);
        assertThat(sevenDays.get("order").get("lines")).hasSize(1);
        assertThat(findLine(sevenDays.get("order").get("lines"), sold)
                .get("qtyOrdered").decimalValue()).isEqualByComparingTo("7");
        assertThat(sevenDays.get("message").asText()).contains("edits were kept");
        assertThat(sevenDays.get("order").get("notes").asText()).contains("last 7 days");
        assertThat(hasSkippedReason(sevenDays.get("skipped"), bought, "last 7 days")).isTrue();

        // Choosing "All time" explicitly brings the omitted suggestion back
        // without clobbering the edited line or any other reviewer changes.
        JsonNode allTime = generateAs(owner, ROLE_OWNER, null, 0);
        assertThat(allTime.get("activityWindowDays").asInt()).isZero();
        assertThat(allTime.get("activityFilteredCount").asInt()).isZero();
        assertThat(allTime.get("order").get("lines")).hasSize(2);
        assertThat(findLine(allTime.get("order").get("lines"), sold)
                .get("qtyOrdered").decimalValue()).isEqualByComparingTo("7");
        findLine(allTime.get("order").get("lines"), bought);
        assertThat(allTime.get("message").asText()).contains("edits were kept");
        assertThat(allTime.get("order").get("notes").asText())
                .doesNotContain("Only products sold or bought");
        assertThat(activityRepository.findByBusinessIdAndPurchaseOrderIdOrderByCreatedAtAscIdAsc(
                        TENANT, poId))
                .extracting(a -> a.getEvent())
                .contains("filtered", "refreshed");
    }

    @Test
    void activityWindow_clearsQuietLinesFromAnUntouchedWaitingDraft() throws Exception {
        Instant now = Instant.now();
        String quiet = item("DRAFT-QUIET", "Draft quiet", "5", "20");
        link(supplierId, quiet, "10", null, null);
        stock(quiet, "1");
        sale(quiet, now.minus(45, java.time.temporal.ChronoUnit.DAYS), branchId);

        JsonNode before = generateAs(owner, ROLE_OWNER, null);
        assertThat(before.get("order").get("lines")).hasSize(1);
        String poId = before.get("order").get("id").asText();

        JsonNode filtered = generateAs(owner, ROLE_OWNER, null, 7);
        assertThat(filtered.get("reusedExistingDraft").asBoolean()).isTrue();
        assertThat(filtered.get("order").get("id").asText()).isEqualTo(poId);
        assertThat(filtered.get("order").get("lineCount").asInt()).isZero();
        assertThat(filtered.get("activityFilteredCount").asInt()).isEqualTo(1);
        assertThat(filtered.get("message").asText()).contains("removed");
        assertThat(filtered.get("skipped").get(0).get("reason").asText())
                .contains("last 7 days");

        // The untouched draft can be refreshed straight back to all time.
        JsonNode restored = generateAs(owner, ROLE_OWNER, null, 0);
        assertThat(restored.get("order").get("lines")).hasSize(1);
        findLine(restored.get("order").get("lines"), quiet);
    }

    @Test
    void activityWindow_rejectsWindowsOtherThanSevenOrThirtyDays() throws Exception {
        mockMvc.perform(post(ordersPath())
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"" + branchId + "\",\"activityWindowDays\":14}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
        assertThat(purchaseOrderRepository.count()).isZero();
    }

    @Test
    void noSupplyHistory_isHandledGracefullyAndCreatesNoOrder() throws Exception {
        MvcResult result = mockMvc.perform(post(ordersPath())
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"" + branchId + "\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order").doesNotExist())
                .andExpect(jsonPath("$.consideredCount").value(0))
                .andReturn();
        assertThat(objectMapper.readTree(result.getResponse().getContentAsString()).get("message").asText())
                .contains("No supply history");
        assertThat(purchaseOrderRepository.count()).isZero();
    }

    @Test
    void stockAboveTheReorderLevel_producesNoOrder() throws Exception {
        String soap = item("SOAP-FULL", "Soap full", "5", null);
        link(supplierId, soap, "5", null, null);
        stock(soap, "50");

        MvcResult result = mockMvc.perform(post(ordersPath())
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"" + branchId + "\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order").doesNotExist())
                .andReturn();
        assertThat(objectMapper.readTree(result.getResponse().getContentAsString()).get("message").asText())
                .contains("No products need replenishing");
        assertThat(purchaseOrderRepository.count()).isZero();
    }

    @Test
    void withoutConfiguredReorderLevel_estimatesFromTheUsualPurchaseAverage() throws Exception {
        // No reorder level / min level, but this shop has bought it from this supplier before.
        String bread = item("BREAD-EST", "Bread loaf", null, null);
        link(supplierId, bread, "55", null, null);
        stock(bread, "10");
        history(supplierId, bread, "20", "55");
        history(supplierId, bread, "30", "55");

        // No level and no purchase history at all — still skipped, with a truthful reason.
        String neverBought = item("NEVER-BOUGHT", "Never bought", null, null);
        link(supplierId, neverBought, "10", null, null);
        stock(neverBought, "0");

        // Estimated level exists, but the stock is well above it.
        String full = item("BREAD-FULL", "Bread full", null, null);
        link(supplierId, full, "55", null, null);
        stock(full, "100");
        history(supplierId, full, "20", "55");

        JsonNode body = generateAs(owner, ROLE_OWNER, null);
        JsonNode line = findLine(body.get("order").get("lines"), bread);
        // Average of the two usual purchases is 25: its half (rounded up) is the
        // reorder level, while the usual purchase stays the level to bring stock to.
        assertThat(line.get("reorderLevel").decimalValue()).isEqualByComparingTo("13");
        assertThat(line.get("estimatedReorderLevel").asBoolean()).isTrue();
        assertThat(line.get("qtyOrdered").decimalValue()).isEqualByComparingTo("15");
        assertThat(line.get("historicalAvgQty").decimalValue()).isEqualByComparingTo("25");
        assertThat(line.get("purchaseCount").asInt()).isEqualTo(2);
        assertThat(line.get("evidence").asText()).contains("estimated");

        JsonNode skipped = body.get("skipped");
        boolean neverBoughtSkipped = false;
        for (JsonNode row : skipped) {
            if (neverBought.equals(row.get("itemId").asText())) {
                neverBoughtSkipped = true;
                assertThat(row.get("reason").asText()).contains("No reorder level or purchase history");
            }
        }
        assertThat(neverBoughtSkipped).isTrue();
        assertThat(body.get("order").get("lines")).hasSize(1);
    }

    @Test
    void estimatedReorderLevelOnlyTriggersBelowHalfTheUsualPurchase() throws Exception {
        // Usual purchase = 6 → estimated reorder level = 3. Stock 5 and 3 do not
        // reorder (only strictly below half does); stock 2 does.
        String five = item("HALF-FIVE", "Half five", null, null);
        link(supplierId, five, "10", null, null);
        stock(five, "5");
        history(supplierId, five, "6", "10");
        String three = item("HALF-THREE", "Half three", null, null);
        link(supplierId, three, "10", null, null);
        stock(three, "3");
        history(supplierId, three, "6", "10");
        String two = item("HALF-TWO", "Half two", null, null);
        link(supplierId, two, "10", null, null);
        stock(two, "2");
        history(supplierId, two, "6", "10");

        // Averaging 5 and 6 gives 5.5, rounded up to a whole usual purchase of 6.
        String odd = item("HALF-ODD", "Half odd", null, null);
        link(supplierId, odd, "10", null, null);
        stock(odd, "2");
        history(supplierId, odd, "5", "10");
        history(supplierId, odd, "6", "10");

        JsonNode body = generateAs(owner, ROLE_OWNER, null);
        JsonNode lines = body.get("order").get("lines");
        assertThat(lines).hasSize(2);
        JsonNode twoLine = findLine(lines, two);
        assertThat(twoLine.get("reorderLevel").decimalValue()).isEqualByComparingTo("3");
        assertThat(twoLine.get("qtyOrdered").decimalValue()).isEqualByComparingTo("4");
        assertThat(twoLine.get("estimatedReorderLevel").asBoolean()).isTrue();
        JsonNode oddLine = findLine(lines, odd);
        assertThat(oddLine.get("historicalAvgQty").decimalValue()).isEqualByComparingTo("5.5");
        assertThat(oddLine.get("reorderLevel").decimalValue()).isEqualByComparingTo("3");
        assertThat(oddLine.get("qtyOrdered").decimalValue()).isEqualByComparingTo("4");

        for (String notOrdered : List.of(five, three)) {
            for (JsonNode line : lines) {
                assertThat(line.get("itemId").asText()).isNotEqualTo(notOrdered);
            }
        }
    }

    @Test
    void aSavedOrderPackRoundsTheSuggestionAndPersistsOnTheSupplierLink() throws Exception {
        String item = item("PACK-OF-6", "Ordered by the pack", "5", "20");
        link(supplierId, item, "12", null, null);
        stock(item, "4");
        String linkId = supplierProductRepository.findBySupplierIdAndItemId(supplierId, item)
                .orElseThrow().getId();

        // What the review drawer's "Order as pack" editor calls: the supplier link
        // stores the pack permanently (not on the order). A custom unit word is kept
        // exactly as typed.
        mockMvc.perform(patch("/api/v1/items/" + item + "/supplier-links/" + linkId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"packSize\":6,\"packUnit\":\"tray\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        var saved = supplierProductRepository.findBySupplierIdAndItemId(supplierId, item).orElseThrow();
        assertThat(saved.getPackSize()).isEqualByComparingTo("6");
        assertThat(saved.getPackUnit()).isEqualTo("tray");

        // 4 on hand, target 20 → 16 to order → rounded up to 3 packs of 6 = 18.
        JsonNode body = generateAs(owner, ROLE_OWNER, null);
        JsonNode line = findLine(body.get("order").get("lines"), item);
        assertThat(line.get("qtyOrdered").decimalValue()).isEqualByComparingTo("18");

        // Clearing the pack sends packUnit blank; the suggestion goes back to singles.
        mockMvc.perform(patch("/api/v1/items/" + item + "/supplier-links/" + linkId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"packUnit\":\"\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());
        var cleared = supplierProductRepository.findBySupplierIdAndItemId(supplierId, item).orElseThrow();
        assertThat(cleared.getPackSize()).isNull();
        assertThat(cleared.getPackUnit()).isNull();

        // A bare pack size without a unit is refused — the shop must name the pack.
        mockMvc.perform(patch("/api/v1/items/" + item + "/supplier-links/" + linkId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"packSize\":6}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());

        // The waiting draft is untouched; Check again refreshes it to the singles quantity.
        JsonNode refreshed = generateAs(owner, ROLE_OWNER, null);
        assertThat(findLine(refreshed.get("order").get("lines"), item)
                .get("qtyOrdered").decimalValue()).isEqualByComparingTo("16");
    }

    @Test
    void postedSupplyInvoiceWithoutAPurchaseOrderIsStillSupplierHistory() throws Exception {
        String oil = item("OIL-INVOICE", "Oil from a direct supply", "3", null);
        stock(oil, "1");
        // A direct supply (Path B) recorded only as a posted supplier invoice:
        // no supplier_products link and no purchase order.
        invoice(oil, "8", "6.5");

        JsonNode body = generateAs(owner, ROLE_OWNER, null);
        JsonNode line = findLine(body.get("order").get("lines"), oil);
        assertThat(line.get("qtyOrdered").decimalValue()).isEqualByComparingTo("7");
        assertThat(line.get("unitEstimatedCost").decimalValue()).isEqualByComparingTo("6.5");
        // The posted invoice's own quantity is the history the target was based on.
        assertThat(line.get("historicalAvgQty").decimalValue()).isEqualByComparingTo("8");
        assertThat(line.get("purchaseCount").asInt()).isEqualTo(1);
    }

    @Test
    void reviewEditsAddRemoveAndActivityTrail() throws Exception {
        String sugar = item("SUGAR-EDIT", "Sugar edit", "5", "20");
        link(supplierId, sugar, "12", null, null);
        stock(sugar, "4");
        String soap = item("SOAP-EDIT", "Soap edit", "5", "20");
        link(supplierId, soap, "5", null, null);
        stock(soap, "100");
        String theirs = item("THEIRS-EDIT", "Not this supplier's", "5", "20");
        link(otherSupplierId, theirs, "9", null, null);
        stock(theirs, "0");

        JsonNode generated = generateAs(owner, ROLE_OWNER, null);
        String poId = generated.get("order").get("id").asText();
        String sugarLineId = generated.get("order").get("lines").get(0).get("id").asText();

        // Adjust the quantity of a generated line.
        mockMvc.perform(patch(ordersPath() + "/" + poId + "/lines/" + sugarLineId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"qtyOrdered\":25}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].qtyOrdered").value(25));

        // Add another product this supplier actually supplies.
        mockMvc.perform(post(ordersPath() + "/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content("{\"itemId\":\"" + soap + "\",\"qtyOrdered\":2,\"unitEstimatedCost\":5}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.lineCount").value(2));

        // The same product cannot be added twice.
        mockMvc.perform(post(ordersPath() + "/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content("{\"itemId\":\"" + soap + "\",\"qtyOrdered\":2,\"unitEstimatedCost\":5}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isConflict());

        // A product from another supplier is refused.
        mockMvc.perform(post(ordersPath() + "/" + poId + "/lines")
                        .contentType(APPLICATION_JSON)
                        .content("{\"itemId\":\"" + theirs + "\",\"qtyOrdered\":2,\"unitEstimatedCost\":5}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());

        // Remove the added line.
        JsonNode afterAdd = getOrderAs(owner, ROLE_OWNER, poId);
        String soapLineId = findLine(afterAdd.get("lines"), soap).get("id").asText();
        mockMvc.perform(delete(ordersPath() + "/" + poId + "/lines/" + soapLineId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lineCount").value(1));

        // Client-reported trail entries, including a refusal for an unknown event.
        mockMvc.perform(post(ordersPath() + "/" + poId + "/activity")
                        .contentType(APPLICATION_JSON)
                        .content("{\"event\":\"downloaded\",\"detail\":\"PO PDF\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.event").value("downloaded"));
        mockMvc.perform(post(ordersPath() + "/" + poId + "/activity")
                        .contentType(APPLICATION_JSON)
                        .content("{\"event\":\"made-up\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(ordersPath() + "/" + poId + "/activity")
                        .contentType(APPLICATION_JSON)
                        .content("{\"event\":\"shared\",\"detail\":\"WhatsApp\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());
        mockMvc.perform(post(ordersPath() + "/" + poId + "/activity")
                        .contentType(APPLICATION_JSON)
                        .content("{\"event\":\"printed\",\"detail\":\"Receipt printed on this till\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk());

        MvcResult history = mockMvc.perform(get(ordersPath())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode rows = objectMapper.readTree(history.getResponse().getContentAsString());
        assertThat(rows).hasSize(1);
        List<String> events = new ArrayList<>();
        rows.get(0).get("activities").forEach(a -> events.add(a.get("event").asText()));
        assertThat(events).containsExactly(
                "generated", "edited", "edited", "edited", "downloaded", "shared", "printed");

        // Discarding the draft frees the supplier for a fresh generate.
        mockMvc.perform(post(ordersPath() + "/" + poId + "/discard")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("cancelled"));
        JsonNode regenerated = generateAs(owner, ROLE_OWNER, null);
        assertThat(regenerated.get("reusedExistingDraft").asBoolean()).isFalse();
        assertThat(regenerated.get("order").get("id").asText()).isNotEqualTo(poId);
    }

    @Test
    void cashierNeedsTheOwnerEnabledSetting_andThenCanGenerateReviewDownloadAndShare() throws Exception {
        String sugar = item("SUGAR-CASHIER", "Sugar cashier", "5", "20");
        link(supplierId, sugar, "12", null, null);
        stock(sugar, "4");

        // Off by default: a cashier has no purchasing grant.
        mockMvc.perform(post(ordersPath())
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"" + branchId + "\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isForbidden());

        enableCashierOrderGeneration();

        JsonNode generated = generateAs(cashier, ROLE_CASHIER, branchId);
        assertThat(generated.get("order").get("status").asText()).isEqualTo("draft");
        String poId = generated.get("order").get("id").asText();
        String lineId = generated.get("order").get("lines").get(0).get("id").asText();

        mockMvc.perform(patch(ordersPath() + "/" + poId + "/lines/" + lineId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"qtyOrdered\":9}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].qtyOrdered").value(9));

        mockMvc.perform(post(ordersPath() + "/" + poId + "/activity")
                        .contentType(APPLICATION_JSON)
                        .content("{\"event\":\"downloaded\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk());
        mockMvc.perform(post(ordersPath() + "/" + poId + "/activity")
                        .contentType(APPLICATION_JSON)
                        .content("{\"event\":\"shared\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk());
        mockMvc.perform(get(ordersPath())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(poId));

        // A cashier only sees generated orders at their own branch.
        String secondBranch = branch(TENANT, "Second shop");
        stockAt(sugar, secondBranch, "4");
        MvcResult otherBranchResult = mockMvc.perform(post(ordersPath())
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"" + secondBranch + "\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isOk())
                .andReturn();
        String otherBranchPoId = objectMapper.readTree(otherBranchResult.getResponse().getContentAsString())
                .get("order").get("id").asText();
        mockMvc.perform(get(ordersPath() + "/" + otherBranchPoId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(ordersPath())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(poId));

        // The toggle opens only this feature, not the whole Path A purchasing surface.
        mockMvc.perform(get("/api/v1/purchasing/path-a/purchase-orders")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isForbidden());

        // Cashiers still cannot send the order.
        mockMvc.perform(post("/api/v1/purchasing/path-a/purchase-orders/" + poId + "/send")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isForbidden());

        // Switching the toggle back off removes the access again.
        enableCashierOrderGeneration(false);
        mockMvc.perform(get(ordersPath())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isForbidden());
    }

    @Test
    void cashierCanPrintTheGeneratedOrderToATillWithTheItemList() throws Exception {
        String sugar = item("SUGAR-PRINT", "Sugar print", "5", "20");
        link(supplierId, sugar, "12", null, null);
        stock(sugar, "4");
        enableCashierOrderGeneration();

        JsonNode generated = generateAs(cashier, ROLE_CASHIER, branchId);
        String poId = generated.get("order").get("id").asText();
        String poNumber = generated.get("order").get("poNumber").asText();

        // The till picker lists staff through the till-prints endpoint, now open to this permission.
        mockMvc.perform(get("/api/v1/purchasing/till-prints/cashiers")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(cashier.getId()));

        mockMvc.perform(post(ordersPath() + "/" + poId + "/print")
                        .contentType(APPLICATION_JSON)
                        .content("{\"targetUserIds\":[\"" + cashier.getId() + "\"]}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobIds.length()").value(1))
                .andExpect(jsonPath("$.tills[0].userId").value(cashier.getId()));

        List<TillPrintJob> jobs = tillPrintJobRepository.findAll();
        assertThat(jobs).hasSize(1);
        TillPrintJob job = jobs.getFirst();
        assertThat(job.getKind()).isEqualTo("order");
        assertThat(job.getBranchId()).isEqualTo(branchId);
        assertThat(job.getTargetUserId()).isEqualTo(cashier.getId());
        assertThat(job.getReferenceNo()).contains(poNumber).contains("DRAFT");
        JsonNode slip = objectMapper.readTree(job.getPayloadJson());
        assertThat(slip.get("supplierName").asText()).isEqualTo("Main Supplier");
        assertThat(slip.get("businessName").asText()).isEqualTo("replenishment-shop");
        assertThat(slip.get("placedByName").asText()).isEqualTo(cashier.getName());
        assertThat(slip.get("lines")).hasSize(1);
        assertThat(slip.get("lines").get(0).get("name").asText()).isEqualTo("Sugar print");
        assertThat(slip.get("lines").get(0).get("qty").decimalValue()).isEqualByComparingTo("16");
        assertThat(slip.get("lines").get(0).get("unitCost").decimalValue()).isEqualByComparingTo("12");
        assertThat(slip.get("lines").get(0).get("lineTotal").decimalValue()).isEqualByComparingTo("192.00");

        MvcResult history = mockMvc.perform(get(ordersPath())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode activities = objectMapper.readTree(history.getResponse().getContentAsString())
                .get(0).get("activities");
        List<String> events = new ArrayList<>();
        activities.forEach(a -> events.add(a.get("event").asText()));
        assertThat(events).contains("generated", "printed");

        // Printing still needs a target till.
        mockMvc.perform(post(ordersPath() + "/" + poId + "/print")
                        .contentType(APPLICATION_JSON)
                        .content("{\"targetUserIds\":[]}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isBadRequest());

        // And without the owner toggle, printing is refused like the rest of the feature.
        enableCashierOrderGeneration(false);
        mockMvc.perform(post(ordersPath() + "/" + poId + "/print")
                        .contentType(APPLICATION_JSON)
                        .content("{\"targetUserIds\":[\"" + cashier.getId() + "\"]}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isForbidden());
    }

    @Test
    void anotherTenantCannotGenerateOrReadThisSuppliersOrders() throws Exception {
        String sugar = item("SUGAR-ISO", "Sugar isolation", "5", "20");
        link(supplierId, sugar, "12", null, null);
        stock(sugar, "4");
        JsonNode generated = generateAs(owner, ROLE_OWNER, null);
        String poId = generated.get("order").get("id").asText();

        mockMvc.perform(post(ordersPath())
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"" + otherBranchId + "\"}")
                        .header("X-Tenant-Id", OTHER_TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, otherOwner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNotFound());

        mockMvc.perform(get(ordersPath() + "/" + poId)
                        .header("X-Tenant-Id", OTHER_TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, otherOwner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNotFound());

        mockMvc.perform(patch(ordersPath() + "/" + poId + "/lines/" + generated.get("order").get("lines").get(0).get("id").asText())
                        .contentType(APPLICATION_JSON)
                        .content("{\"qtyOrdered\":1}")
                        .header("X-Tenant-Id", OTHER_TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, otherOwner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER)
                        .header("X-Test-Branch-Id", otherBranchId))
                .andExpect(status().isNotFound());
    }

    @Test
    void plainManualPurchaseOrderIsNotExposedThroughTheSupplierOrderEndpoints() throws Exception {
        String sugar = item("SUGAR-MANUAL", "Sugar manual", "5", "20");
        link(supplierId, sugar, "12", null, null);
        String manualId = openOrder(supplierId, branchId, PurchasingConstants.PO_DRAFT, sugar, "3");

        mockMvc.perform(get(ordersPath() + "/" + manualId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, owner.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_OWNER))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(ordersPath() + "/" + manualId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_CASHIER)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isForbidden());
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private String ordersPath() {
        return "/api/v1/suppliers/" + supplierId + "/replenishment-orders";
    }

    private JsonNode generateAs(User user, String roleId, String branchHeader) throws Exception {
        return generateAs(user, roleId, branchHeader, null);
    }

    private JsonNode generateAs(
            User user, String roleId, String branchHeader, Integer activityWindowDays
    ) throws Exception {
        String body = "{\"branchId\":\"" + branchId + "\""
                + (activityWindowDays == null
                        ? ""
                        : ",\"activityWindowDays\":" + activityWindowDays)
                + "}";
        var builder = post(ordersPath())
                .contentType(APPLICATION_JSON)
                .content(body)
                .header("X-Tenant-Id", TENANT)
                .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, roleId);
        if (branchHeader != null) {
            builder.header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchHeader);
        }
        MvcResult result = mockMvc.perform(builder)
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static boolean hasSkippedReason(JsonNode skipped, String itemId, String reasonPart) {
        for (JsonNode row : skipped) {
            if (itemId.equals(row.get("itemId").asText())
                    && row.get("reason").asText().contains(reasonPart)) {
                return true;
            }
        }
        return false;
    }

    private JsonNode getOrderAs(User user, String roleId, String poId) throws Exception {
        MvcResult result = mockMvc.perform(get(ordersPath() + "/" + poId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, roleId))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private void enableCashierOrderGeneration() {
        enableCashierOrderGeneration(true);
    }

    private void enableCashierOrderGeneration(boolean enabled) {
        Business business = businessRepository.findById(TENANT).orElseThrow();
        business.setSettings("{\"inventory\":{\"suppliers\":{\"allowSupplierOrderGenerationForCashier\":"
                + enabled + "}}}");
        businessRepository.save(business);
    }

    private static JsonNode findLine(JsonNode lines, String itemId) {
        for (JsonNode line : lines) {
            if (itemId.equals(line.get("itemId").asText())) {
                return line;
            }
        }
        throw new AssertionError("No line for item " + itemId);
    }

    private void business(String id, String slug) {
        Business b = new Business();
        b.setId(id);
        b.setName(slug);
        b.setSlug(slug);
        b.setSettings("{}");
        businessRepository.save(b);
    }

    private String branch(String businessId, String name) {
        Branch branch = new Branch();
        branch.setBusinessId(businessId);
        branch.setName(name);
        branchRepository.save(branch);
        return branch.getId();
    }

    private static Permission perm(String id, String key) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(key);
        return p;
    }

    private void role(String id, String key, List<String> permissionIds) {
        Role role = new Role();
        role.setId(id);
        role.setBusinessId(null);
        role.setRoleKey(key);
        role.setName(key);
        role.setSystem(true);
        roleRepository.save(role);
        for (String permissionId : permissionIds) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(id, permissionId));
            rolePermissionRepository.save(rp);
        }
    }

    private User user(String email, String businessId, String roleId, String assignedBranch) {
        User u = new User();
        u.setBusinessId(businessId);
        u.setEmail(email);
        u.setName(email);
        u.setRoleId(roleId);
        u.setBranchId(assignedBranch);
        u.setStatus(UserStatus.ACTIVE);
        u.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        return userRepository.save(u);
    }

    private Supplier supplier(String businessId, String name) {
        Supplier s = new Supplier();
        s.setBusinessId(businessId);
        s.setName(name);
        s.setSupplierType("distributor");
        s.setStatus("active");
        return supplierRepository.save(s);
    }

    private String item(String sku, String name, String reorderLevel, String reorderQty) {
        BigDecimal reorder = reorderLevel == null ? null : new BigDecimal(reorderLevel);
        BigDecimal orderQty = reorderQty == null ? null : new BigDecimal(reorderQty);
        return itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        sku, null, name, null, goodsTypeId, null, null, "each",
                        false, true, true,
                        null, null, null, null, null,
                        null, null, reorder, orderQty,
                        null, null, null, null, null, null),
                null
        ).body().id();
    }

    private void link(String supplierId, String itemId, String defaultCost, String packSize, String minOrderQty) {
        SupplierProduct link = new SupplierProduct();
        link.setBusinessId(TENANT);
        link.setSupplierId(supplierId);
        link.setItemId(itemId);
        link.setPrimaryLink(true);
        link.setActive(true);
        link.setDefaultCostPrice(new BigDecimal(defaultCost));
        link.setLastCostPrice(new BigDecimal(defaultCost));
        if (packSize != null) {
            link.setPackSize(new BigDecimal(packSize));
        }
        if (minOrderQty != null) {
            link.setMinOrderQty(new BigDecimal(minOrderQty));
        }
        supplierProductRepository.save(link);
    }

    private void stock(String itemId, String quantity) {
        stockAt(itemId, branchId, quantity);
    }

    private void stockAt(String itemId, String atBranchId, String quantity) {
        InventoryBatch batch = new InventoryBatch();
        batch.setBusinessId(TENANT);
        batch.setBranchId(atBranchId);
        batch.setItemId(itemId);
        batch.setBatchNumber("B-" + UUID.randomUUID().toString().substring(0, 8));
        batch.setSourceType("opening");
        batch.setSourceId("test");
        batch.setInitialQuantity(new BigDecimal(quantity));
        batch.setQuantityRemaining(new BigDecimal(quantity));
        batch.setUnitCost(BigDecimal.ONE);
        batch.setReceivedAt(Instant.now());
        batch.setStatus("active");
        inventoryBatchRepository.save(batch);
    }

    /** A completed sale with one line, optionally voided. */
    private void sale(String itemId, Instant soldAt, String atBranchId) {
        sale(itemId, soldAt, atBranchId, "completed", null);
    }

    private void sale(
            String itemId, Instant soldAt, String atBranchId, String status, Instant voidedAt
    ) {
        Sale sale = new Sale();
        sale.setBusinessId(TENANT);
        sale.setBranchId(atBranchId);
        sale.setShiftId("test-shift");
        sale.setStatus(status);
        sale.setIdempotencyKey(UUID.randomUUID().toString());
        sale.setGrandTotal(new BigDecimal("10"));
        sale.setSoldBy(owner.getId());
        sale.setSoldAt(soldAt);
        sale.setVoidedAt(voidedAt);
        saleRepository.save(sale);

        SaleItem line = new SaleItem();
        line.setBusinessId(TENANT);
        line.setSaleId(sale.getId());
        line.setItemId(itemId);
        line.setQuantity(BigDecimal.ONE);
        line.setUnitPrice(BigDecimal.TEN);
        line.setLineTotal(BigDecimal.TEN);
        line.setUnitCost(BigDecimal.ONE);
        line.setCostTotal(BigDecimal.ONE);
        line.setProfit(new BigDecimal("9"));
        saleItemRepository.save(line);
    }

    /** A posted goods receipt for one ordered SKU (which is not the same as stock on hand). */
    private void purchaseReceipt(String itemId, Instant receivedAt) {
        PurchaseOrder po = new PurchaseOrder();
        po.setBusinessId(TENANT);
        po.setSupplierId(supplierId);
        po.setBranchId(branchId);
        po.setPoNumber("R-" + UUID.randomUUID().toString().substring(0, 8));
        po.setStatus(PurchasingConstants.PO_RECEIVED);
        po.setSource(PurchasingConstants.PO_SOURCE_MANUAL);
        po.setSentToSupplierAt(receivedAt);
        purchaseOrderRepository.save(po);
        PurchaseOrderLine line = new PurchaseOrderLine();
        line.setBusinessId(TENANT);
        line.setPurchaseOrderId(po.getId());
        line.setSortOrder(0);
        line.setItemId(itemId);
        line.setQtyOrdered(BigDecimal.ONE);
        line.setQtyReceived(BigDecimal.ONE);
        line.setUnitEstimatedCost(BigDecimal.ONE);
        purchaseOrderLineRepository.save(line);

        GoodsReceipt receipt = new GoodsReceipt();
        receipt.setBusinessId(TENANT);
        receipt.setPurchaseOrderId(po.getId());
        receipt.setBranchId(branchId);
        receipt.setReceivedAt(receivedAt);
        receipt.setStatus(PurchasingConstants.GRN_POSTED);
        goodsReceiptRepository.save(receipt);
        GoodsReceiptLine receiptLine = new GoodsReceiptLine();
        receiptLine.setBusinessId(TENANT);
        receiptLine.setGoodsReceiptId(receipt.getId());
        receiptLine.setPurchaseOrderLineId(line.getId());
        receiptLine.setQtyReceived(BigDecimal.ONE);
        goodsReceiptLineRepository.save(receiptLine);
    }

    private void history(String supplierId, String itemId, String qty, String unitCost) {
        PurchaseOrder po = new PurchaseOrder();
        po.setBusinessId(TENANT);
        po.setSupplierId(supplierId);
        po.setBranchId(branchId);
        po.setPoNumber("H-" + UUID.randomUUID().toString().substring(0, 8));
        po.setStatus(PurchasingConstants.PO_RECEIVED);
        po.setSource(PurchasingConstants.PO_SOURCE_MANUAL);
        po.setSentToSupplierAt(Instant.now());
        purchaseOrderRepository.save(po);
        PurchaseOrderLine line = new PurchaseOrderLine();
        line.setBusinessId(po.getBusinessId());
        line.setPurchaseOrderId(po.getId());
        line.setSortOrder(0);
        line.setItemId(itemId);
        line.setQtyOrdered(new BigDecimal(qty));
        line.setQtyReceived(new BigDecimal(qty));
        line.setUnitEstimatedCost(new BigDecimal(unitCost));
        purchaseOrderLineRepository.save(line);
    }

    private void invoice(String itemId, String qty, String unitCost) {
        SupplierInvoice invoice = new SupplierInvoice();
        invoice.setBusinessId(TENANT);
        invoice.setSupplierId(supplierId);
        invoice.setInvoiceNumber("INV-" + UUID.randomUUID().toString().substring(0, 8));
        invoice.setInvoiceDate(LocalDate.now());
        invoice.setSubtotal(new BigDecimal(qty).multiply(new BigDecimal(unitCost)));
        invoice.setTaxTotal(BigDecimal.ZERO);
        invoice.setGrandTotal(new BigDecimal(qty).multiply(new BigDecimal(unitCost)));
        invoice.setStatus(PurchasingConstants.INVOICE_POSTED);
        supplierInvoiceRepository.save(invoice);
        SupplierInvoiceLine line = new SupplierInvoiceLine();
        line.setBusinessId(invoice.getBusinessId());
        line.setInvoiceId(invoice.getId());
        line.setDescription("Direct supply");
        line.setItemId(itemId);
        line.setQty(new BigDecimal(qty));
        line.setUnitCost(new BigDecimal(unitCost));
        line.setLineTotal(new BigDecimal(qty).multiply(new BigDecimal(unitCost)));
        line.setSortOrder(0);
        supplierInvoiceLineRepository.save(line);
    }

    private String openOrder(String supplierId, String branchId, String status, String itemId, String qty) {
        PurchaseOrder po = new PurchaseOrder();
        po.setBusinessId(TENANT);
        po.setSupplierId(supplierId);
        po.setBranchId(branchId);
        po.setPoNumber("O-" + UUID.randomUUID().toString().substring(0, 8));
        po.setStatus(status);
        po.setSource(PurchasingConstants.PO_SOURCE_MANUAL);
        purchaseOrderRepository.save(po);
        PurchaseOrderLine line = new PurchaseOrderLine();
        line.setBusinessId(po.getBusinessId());
        line.setPurchaseOrderId(po.getId());
        line.setSortOrder(0);
        line.setItemId(itemId);
        line.setQtyOrdered(new BigDecimal(qty));
        line.setQtyReceived(BigDecimal.ZERO);
        line.setUnitEstimatedCost(new BigDecimal("5"));
        purchaseOrderLineRepository.save(line);
        return po.getId();
    }
}
