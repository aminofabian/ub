package zelisline.ub.sales.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;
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
import zelisline.ub.payments.domain.GatewayType;
import zelisline.ub.payments.domain.InboundTillPayment;
import zelisline.ub.payments.domain.InboundTillPaymentStatuses;
import zelisline.ub.payments.repository.InboundTillPaymentRepository;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.pricing.domain.SellingPrice;
import zelisline.ub.pricing.repository.SellingPriceRepository;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.sales.api.dto.CaptureHealthResponse;
import zelisline.ub.sales.api.dto.CustomerSpendResponse;
import zelisline.ub.sales.api.dto.CustomerSpendRow;
import zelisline.ub.sales.api.dto.CategoryDailyRevenueRow;
import zelisline.ub.sales.api.dto.ItemVelocityRow;
import zelisline.ub.sales.api.dto.RevenueByCategoryRow;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.domain.SalePayment;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.repository.RefundLineRepository;
import zelisline.ub.sales.repository.RefundPaymentRepository;
import zelisline.ub.sales.repository.RefundRepository;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.domain.Business;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;
import zelisline.ub.tenancy.repository.DomainMappingRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class SalesIntelligenceIT {

    private static final String TENANT = "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee";
    private static final ZoneId NAIROBI = ZoneId.of("Africa/Nairobi");
    private static final String P_CAT_READ = "11111111-0000-0000-0000-000000000040";
    private static final String P_SO = "11111111-0000-0000-0000-000000000064";
    private static final String P_SC = "11111111-0000-0000-0000-000000000065";
    private static final String P_SR = "11111111-0000-0000-0000-000000000066";
    private static final String P_SELL = "11111111-0000-0000-0000-000000000067";
    private static final String P_REFUND = "11111111-0000-0000-0000-000000000070";
    private static final String P_INTEL = "11111111-0000-0000-0000-000000000073";
    private static final String ROLE_ID = "22222222-0000-0000-0000-0000000000ee";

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
    private CategoryRepository categoryRepository;

    @Autowired
    private InventoryBatchRepository inventoryBatchRepository;

    @Autowired
    private SellingPriceRepository sellingPriceRepository;

    @Autowired
    private StockMovementRepository stockMovementRepository;

    @Autowired
    private ShiftRepository shiftRepository;

    @Autowired
    private SaleRepository saleRepository;

    @Autowired
    private SaleItemRepository saleItemRepository;

    @Autowired
    private SalePaymentRepository salePaymentRepository;

    @Autowired
    private RefundPaymentRepository refundPaymentRepository;

    @Autowired
    private RefundLineRepository refundLineRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private JournalLineRepository journalLineRepository;

    @Autowired
    private JournalEntryRepository journalEntryRepository;

    @Autowired
    private LedgerAccountRepository ledgerAccountRepository;

    @Autowired
    private InboundTillPaymentRepository inboundTillPaymentRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private CustomerPhoneRepository customerPhoneRepository;

    @Autowired
    private CatalogBootstrapService catalogBootstrapService;

    @Autowired
    private ItemCatalogService itemCatalogService;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User user;
    private String branchId;
    private String goodsTypeId;
    private String categoryDrinksId;
    private String categorySnacksId;
    private String itemDrinksId;
    private String itemSnacksId;

    @BeforeEach
    void seed() {
        refundPaymentRepository.deleteAll();
        refundLineRepository.deleteAll();
        refundRepository.deleteAll();
        inboundTillPaymentRepository.deleteAll();
        customerPhoneRepository.deleteAll();
        customerRepository.deleteAll();
        salePaymentRepository.deleteAll();
        saleItemRepository.deleteAll();
        saleRepository.deleteAll();
        journalLineRepository.deleteAll();
        journalEntryRepository.deleteAll();
        ledgerAccountRepository.deleteAll();
        stockMovementRepository.deleteAll();
        shiftRepository.deleteAll();
        inventoryBatchRepository.deleteAll();
        sellingPriceRepository.deleteAll();
        itemRepository.deleteAll();
        categoryRepository.deleteAll();
        itemTypeRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT);
        b.setName("Intel Sale Shop");
        b.setSlug("intel-sale-shop");
        businessRepository.save(b);

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Main");
        branchRepository.save(br);
        branchId = br.getId();

        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();

        for (Permission p : List.of(
                perm(P_CAT_READ, "catalog.items.read", "cr"),
                perm(P_SO, "shifts.open", "so"),
                perm(P_SC, "shifts.close", "sc"),
                perm(P_SR, "shifts.read", "sr"),
                perm(P_SELL, "sales.sell", "ss"),
                perm(P_REFUND, "sales.refund.create", "srfd"),
                perm(P_INTEL, "sales.intelligence.read", "si"))) {
            permissionRepository.save(p);
        }

        Role r = new Role();
        r.setId(ROLE_ID);
        r.setBusinessId(null);
        r.setRoleKey("sales_intel_it");
        r.setName("Sales Intel IT");
        r.setSystem(true);
        roleRepository.save(r);

        for (String pid : List.of(P_CAT_READ, P_SO, P_SC, P_SR, P_SELL, P_REFUND, P_INTEL)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_ID, pid));
            rolePermissionRepository.save(rp);
        }

        user = new User();
        user.setBusinessId(TENANT);
        user.setEmail("sales-intel@test");
        user.setName("Reporter");
        user.setRoleId(ROLE_ID);
        user.setBranchId(branchId);
        user.setStatus(UserStatus.ACTIVE);
        user.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(user);

        Category drinks = new Category();
        drinks.setBusinessId(TENANT);
        drinks.setName("Drinks");
        drinks.setSlug("drinks");
        drinks.setPosition(0);
        categoryDrinksId = categoryRepository.save(drinks).getId();

        Category snacks = new Category();
        snacks.setBusinessId(TENANT);
        snacks.setName("Snacks");
        snacks.setSlug("snacks");
        snacks.setPosition(1);
        categorySnacksId = categoryRepository.save(snacks).getId();

        itemDrinksId = itemCatalogService.createItem(
                        TENANT,
                        new CreateItemRequest(
                                "SKU-DRINK", null, "Cola", null, goodsTypeId, categoryDrinksId, null, null,
                                false, true, true,
                                null, null, null, null, null, null, null, null, null, null, true, null, null, null, null),
                        null)
                .body()
                .id();

        itemSnacksId = itemCatalogService.createItem(
                        TENANT,
                        new CreateItemRequest(
                                "SKU-SNACK", null, "Chips", null, goodsTypeId, categorySnacksId, null, null,
                                false, true, true,
                                null, null, null, null, null, null, null, null, null, null, true, null, null, null, null),
                        null)
                .body()
                .id();

        Instant batchInstant = Instant.now().minusSeconds(3600);
        inventoryBatchRepository.save(batch("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa1", itemDrinksId, batchInstant));
        inventoryBatchRepository.save(batch("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaa2", itemSnacksId, batchInstant));

        var drinkRow = itemRepository.findById(itemDrinksId).orElseThrow();
        drinkRow.setCurrentStock(new BigDecimal("50"));
        itemRepository.save(drinkRow);

        var snackRow = itemRepository.findById(itemSnacksId).orElseThrow();
        snackRow.setCurrentStock(new BigDecimal("50"));
        itemRepository.save(snackRow);
    }

    @Test
    void revenueByCategory_splitsSaleLinesByCatalogCategory() throws Exception {
        openShift(new BigDecimal("500.00"));

        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        String body = """
                {"branchId":"%s","lines":[\
                {"itemId":"%s","quantity":1,"unitPrice":60},\
                {"itemId":"%s","quantity":2,"unitPrice":20}],\
                "payments":[{"method":"cash","amount":100}]}\
                """
                .formatted(branchId, itemDrinksId, itemSnacksId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "idem-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isCreated());

        MvcResult report = mockMvc.perform(get("/api/v1/sales/intelligence/revenue-by-category")
                        .param("from", today.minusDays(2).toString())
                        .param("to", today.plusDays(2).toString())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        List<RevenueByCategoryRow> rows =
                objectMapper.readValue(report.getResponse().getContentAsString(), new TypeReference<>() {});
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().categoryName()).isEqualTo("Drinks");
        assertThat(rows.getFirst().netRevenue()).isEqualByComparingTo(new BigDecimal("60.00"));
        assertThat(rows.getFirst().netProfit()).isEqualByComparingTo(new BigDecimal("57.00"));
        assertThat(rows.get(1).categoryName()).isEqualTo("Snacks");
        assertThat(rows.get(1).netRevenue()).isEqualByComparingTo(new BigDecimal("40.00"));
        assertThat(rows.get(1).netProfit()).isEqualByComparingTo(new BigDecimal("34.00"));
    }

    @Test
    void revenueByCategory_netSubtractsRefundsInWindow() throws Exception {
        openShift(new BigDecimal("200.00"));

        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":10,"unitPrice":10}],\
                "payments":[{"method":"cash","amount":100}]}\
                """
                .formatted(branchId, itemDrinksId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "idem-sale-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode saleJson = objectMapper.readTree(saleRes.getResponse().getContentAsString());
        String saleId = saleJson.get("id").asText();
        String saleItemId = saleJson.get("items").get(0).get("id").asText();

        String refundBody =
                """
                        {"lines":[{"saleItemId":"%s","quantity":4}],\
                        "payments":[{"method":"cash","amount":40}],"reason":"partial"}\
                        """
                        .formatted(saleItemId);

        mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", "idem-refund-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk());

        MvcResult report = mockMvc.perform(get("/api/v1/sales/intelligence/revenue-by-category")
                        .param("from", today.minusDays(2).toString())
                        .param("to", today.plusDays(2).toString())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        List<RevenueByCategoryRow> rows =
                objectMapper.readValue(report.getResponse().getContentAsString(), new TypeReference<>() {});
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().categoryId()).isEqualTo(categoryDrinksId);
        assertThat(rows.getFirst().netRevenue()).isEqualByComparingTo(new BigDecimal("60.00"));
        assertThat(rows.getFirst().netProfit()).isEqualByComparingTo(new BigDecimal("42.00"));
    }

    /**
     * Seeds sales rows straight through the repositories: POST /api/v1/sales needs
     * {@code SELECT MAX(receipt_no) ... FOR UPDATE}, which H2 rejects on a grouped select.
     */
    @Test
    void customerSpend_namesTillPayerAndCountsSplitTenderSaleOnce() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        String splitSaleId = seedSale(1001, new BigDecimal("100.00"));
        seedSaleItem(splitSaleId, itemDrinksId, new BigDecimal("100.00"));
        seedPayment(splitSaleId, 0, new BigDecimal("60.00"), "RCPT-A");
        seedPayment(splitSaleId, 1, new BigDecimal("40.00"), "RCPT-B");
        inboundTillPaymentRepository.save(inbound("RCPT-A", new BigDecimal("60.00")));
        inboundTillPaymentRepository.save(inbound("RCPT-B", new BigDecimal("40.00")));

        String cashSaleId = seedSale(1002, new BigDecimal("25.00"));
        seedPayment(cashSaleId, 0, new BigDecimal("25.00"), null);

        MvcResult report = mockMvc.perform(get("/api/v1/sales/intelligence/customer-spend")
                        .param("from", today.minusDays(2).toString())
                        .param("to", today.plusDays(2).toString())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        CustomerSpendResponse res = objectMapper.readValue(
                report.getResponse().getContentAsString(), CustomerSpendResponse.class);

        assertThat(res.rows()).hasSize(1);
        var row = res.rows().getFirst();
        assertThat(row.rank()).isEqualTo(1);
        assertThat(row.name()).isEqualTo("Wanjiku Kamau");
        assertThat(row.saleCount()).isEqualTo(1L);
        assertThat(row.visitDays()).isEqualTo(1);
        // Two M-Pesa receipts on one sale must not double-count the basket.
        assertThat(row.spend()).isEqualByComparingTo(new BigDecimal("100.00"));
        assertThat(row.avgBasket()).isEqualByComparingTo(new BigDecimal("100.00"));
        assertThat(row.sharePct()).isEqualByComparingTo(new BigDecimal("100.0"));
        assertThat(res.identifiedSpend()).isEqualByComparingTo(new BigDecimal("100.00"));
        assertThat(res.identifiedSaleCount()).isEqualTo(1L);
        assertThat(res.identifiedCustomerCount()).isEqualTo(1L);
        assertThat(res.walkInSaleCount()).isEqualTo(1L);
        assertThat(res.walkInSpend()).isEqualByComparingTo(new BigDecimal("25.00"));

        MvcResult recent = mockMvc.perform(get("/api/v1/sales/intelligence/recent-sales")
                        .param("from", today.minusDays(2).toString())
                        .param("to", today.plusDays(2).toString())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode lines = objectMapper.readTree(recent.getResponse().getContentAsString());
        // One sale line, not one per M-Pesa receipt.
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).get("customerName").asText()).isEqualTo("WANJIKU KAMAU");
        assertThat(lines.get(0).get("saleId").asText()).isEqualTo(splitSaleId);
    }

    @Test
    void customerSpend_flagsPinnedWholesaleTag() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        Customer pinned = new Customer();
        pinned.setBusinessId(TENANT);
        pinned.setName("Big Buyer Ltd");
        pinned.setTags("[\"wholesale\"]");
        customerRepository.save(pinned);

        Customer plain = new Customer();
        plain.setBusinessId(TENANT);
        plain.setName("Small Buyer");
        customerRepository.save(plain);

        String pinnedSaleId = seedSale(2001, new BigDecimal("500.00"));
        Sale pinnedSale = saleRepository.findById(pinnedSaleId).orElseThrow();
        pinnedSale.setCustomerId(pinned.getId());
        saleRepository.save(pinnedSale);

        String plainSaleId = seedSale(2002, new BigDecimal("50.00"));
        Sale plainSale = saleRepository.findById(plainSaleId).orElseThrow();
        plainSale.setCustomerId(plain.getId());
        saleRepository.save(plainSale);

        MvcResult report = mockMvc.perform(get("/api/v1/sales/intelligence/customer-spend")
                        .param("from", today.minusDays(2).toString())
                        .param("to", today.plusDays(2).toString())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        CustomerSpendResponse res = objectMapper.readValue(
                report.getResponse().getContentAsString(), CustomerSpendResponse.class);

        var byName = res.rows().stream()
                .collect(java.util.stream.Collectors.toMap(
                        CustomerSpendRow::name, java.util.function.Function.identity()));
        assertThat(byName.get("Big Buyer Ltd").wholesalePinned()).isTrue();
        assertThat(byName.get("Small Buyer").wholesalePinned()).isFalse();
    }

    @Test
    void captureHealth_splitsLinkedShareByTender() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        Customer named = new Customer();
        named.setBusinessId(TENANT);
        named.setName("Named Shopper");
        customerRepository.save(named);

        // Cash walk-in — anonymous on purpose.
        String cashWalkIn = seedSale(3001, new BigDecimal("50.00"));
        seedPayment(cashWalkIn, 0, new BigDecimal("50.00"), null);

        // Cash, named.
        String cashNamed = seedSale(3002, new BigDecimal("80.00"));
        seedPayment(cashNamed, 0, new BigDecimal("80.00"), null);
        linkCustomer(cashNamed, named.getId());

        // M-Pesa, named.
        String mpesaNamed = seedSale(3003, new BigDecimal("120.00"));
        seedPayment(mpesaNamed, 0, new BigDecimal("120.00"), "RCPT-CH");
        linkCustomer(mpesaNamed, named.getId());

        // Tab — always carries a customer.
        String tabSale = seedSale(3004, new BigDecimal("200.00"));
        seedTabPayment(tabSale, new BigDecimal("200.00"));
        linkCustomer(tabSale, named.getId());

        MvcResult report = mockMvc.perform(get("/api/v1/sales/intelligence/capture-health")
                        .param("from", today.minusDays(2).toString())
                        .param("to", today.plusDays(2).toString())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        CaptureHealthResponse res = objectMapper.readValue(
                report.getResponse().getContentAsString(), CaptureHealthResponse.class);

        assertThat(res.totalSales()).isEqualTo(4L);
        assertThat(res.identifiedSales()).isEqualTo(3L);
        assertThat(res.identifiedPct()).isEqualByComparingTo("75.0");

        var byTender = res.tenders().stream()
                .collect(java.util.stream.Collectors.toMap(
                        CaptureHealthResponse.TenderSplit::tender,
                        java.util.function.Function.identity()));
        assertThat(byTender.get("cash").totalSales()).isEqualTo(2L);
        assertThat(byTender.get("cash").identifiedSales()).isEqualTo(1L);
        assertThat(byTender.get("cash").identifiedPct()).isEqualByComparingTo("50.0");
        assertThat(byTender.get("mpesa").totalSales()).isEqualTo(1L);
        assertThat(byTender.get("mpesa").identifiedSales()).isEqualTo(1L);
        assertThat(byTender.get("tab").identifiedPct()).isEqualByComparingTo("100.0");
    }

    private void linkCustomer(String saleId, String customerId) {
        Sale sale = saleRepository.findById(saleId).orElseThrow();
        sale.setCustomerId(customerId);
        saleRepository.save(sale);
    }

    private void seedTabPayment(String saleId, BigDecimal amount) {
        SalePayment payment = new SalePayment();
        payment.setBusinessId(TENANT);
        payment.setSaleId(saleId);
        payment.setMethod(SalesConstants.PAYMENT_METHOD_CUSTOMER_CREDIT);
        payment.setAmount(amount);
        payment.setSortOrder(0);
        salePaymentRepository.save(payment);
    }

    private void seedSaleItem(String saleId, String itemId, BigDecimal lineTotal) {
        SaleItem line = new SaleItem();
        line.setBusinessId(TENANT);
        line.setSaleId(saleId);
        line.setItemId(itemId);
        line.setLineIndex(0);
        line.setQuantity(BigDecimal.ONE);
        line.setUnitPrice(lineTotal);
        line.setLineTotal(lineTotal);
        line.setUnitCost(BigDecimal.ZERO);
        line.setCostTotal(BigDecimal.ZERO);
        line.setProfit(lineTotal);
        saleItemRepository.save(line);
    }

    private void seedSaleItemMargin(
            String saleId, String itemId, int lineIndex, BigDecimal revenue, BigDecimal cost) {
        SaleItem line = new SaleItem();
        line.setBusinessId(TENANT);
        line.setSaleId(saleId);
        line.setItemId(itemId);
        line.setLineIndex(lineIndex);
        line.setQuantity(BigDecimal.ONE);
        line.setUnitPrice(revenue);
        line.setLineTotal(revenue);
        line.setUnitCost(cost);
        line.setCostTotal(cost);
        line.setProfit(revenue.subtract(cost));
        saleItemRepository.save(line);
    }

    private String seedProbeItem(String sku) {
        Item item = new Item();
        item.setBusinessId(TENANT);
        item.setSku(sku);
        item.setName("Probe " + sku);
        item.setItemTypeId(goodsTypeId);
        return itemRepository.save(item).getId();
    }

    private String seedSale(long receiptNo, BigDecimal grandTotal) {
        Sale sale = new Sale();
        sale.setBusinessId(TENANT);
        sale.setBranchId(branchId);
        sale.setShiftId(UUID.randomUUID().toString());
        sale.setStatus(SalesConstants.SALE_STATUS_COMPLETED);
        sale.setIdempotencyKey("seed-" + receiptNo + "-" + UUID.randomUUID());
        sale.setReceiptNo(receiptNo);
        sale.setGrandTotal(grandTotal);
        sale.setSoldBy(user.getId());
        sale.setSoldAt(Instant.now().minusSeconds(600));
        return saleRepository.save(sale).getId();
    }

    private void seedPayment(String saleId, int sortOrder, BigDecimal amount, String receipt) {
        SalePayment payment = new SalePayment();
        payment.setBusinessId(TENANT);
        payment.setSaleId(saleId);
        payment.setMethod(receipt == null
                ? SalesConstants.PAYMENT_METHOD_CASH
                : SalesConstants.PAYMENT_METHOD_MPESA_MANUAL);
        payment.setAmount(amount);
        payment.setSortOrder(sortOrder);
        if (receipt != null) {
            payment.setReference(receipt);
            payment.setGatewayTxnId(receipt);
        }
        salePaymentRepository.save(payment);
    }

    private InboundTillPayment inbound(String receipt, BigDecimal amount) {
        InboundTillPayment row = new InboundTillPayment();
        row.setBusinessId(TENANT);
        row.setGatewayType(GatewayType.KOPOKOPO);
        row.setGatewayEventId("evt-" + receipt);
        row.setMpesaReceipt(receipt);
        row.setPayerFirstName("WANJIKU");
        row.setPayerLastName("KAMAU");
        row.setMaskedMsisdn("2547XXXXX678");
        row.setAmount(amount);
        row.setStatus(InboundTillPaymentStatuses.PENDING);
        return row;
    }

    @Test
    void marginLeaks_returnsLossMakersEvenWhenTheyRankBelowTheProfitCap() throws Exception {
        String saleId = seedSale(9001, new BigDecimal("100.00"));
        // 55 healthy SKUs with the highest profit, and one loss-maker that ranks last.
        // The old capped fetch (top 50 by profit) dropped the loss-maker entirely.
        for (int i = 0; i < 55; i++) {
            String itemId = seedProbeItem("SKU-HEALTHY-" + i);
            seedSaleItemMargin(saleId, itemId, i, new BigDecimal("100.00"), new BigDecimal("10.00"));
        }
        String lossItemId = seedProbeItem("SKU-LOSS");
        seedSaleItemMargin(saleId, lossItemId, 55, new BigDecimal("10.00"), new BigDecimal("60.00"));

        String from = LocalDate.now(NAIROBI).minusDays(1).toString();
        String to = LocalDate.now(NAIROBI).plusDays(1).toString();
        MvcResult res = mockMvc.perform(get("/api/v1/sales/intelligence/margin-leaks")
                        .param("from", from)
                        .param("to", to)
                        .param("limit", "25")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode body = objectMapper.readTree(res.getResponse().getContentAsString());
        JsonNode rows = body.get("rows");
        assertThat(rows.isArray()).isTrue();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("itemId").asText()).isEqualTo(lossItemId);
        assertThat(rows.get(0).get("netProfit").decimalValue())
                .isEqualByComparingTo(new BigDecimal("-50.00"));
        assertThat(rows.get(0).get("shareOfLossPct").decimalValue())
                .isEqualByComparingTo(new BigDecimal("100.0"));
    }

    @Test
    void marginLeaks_reconcilesCardWithItemListAndExcludedLines() throws Exception {
        String saleId = seedSale(9100, new BigDecimal("100.00"));
        // 55 healthy live SKUs (highest profit) + 1 loss-maker that ranks last.
        for (int i = 0; i < 55; i++) {
            String itemId = seedProbeItem("SKU-HEALTHY-" + i);
            seedSaleItemMargin(saleId, itemId, i, new BigDecimal("100.00"), new BigDecimal("10.00"));
        }
        String lossItemId = seedProbeItem("SKU-LOSS");
        seedSaleItemMargin(saleId, lossItemId, 55, new BigDecimal("10.00"), new BigDecimal("60.00"));
        // Airtime line (no catalog item) — excluded from the item list, bridged separately.
        seedSaleItemMargin(saleId, null, 56, new BigDecimal("30.00"), BigDecimal.ZERO);
        // Line for a product that no longer exists — also excluded from the item list.
        seedSaleItemMargin(saleId, UUID.randomUUID().toString(), 57, new BigDecimal("5.00"), new BigDecimal("30.00"));

        String from = LocalDate.now(NAIROBI).minusDays(1).toString();
        String to = LocalDate.now(NAIROBI).plusDays(1).toString();
        MvcResult res = mockMvc.perform(get("/api/v1/sales/intelligence/margin-leaks")
                        .param("from", from)
                        .param("to", to)
                        .param("limit", "25")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode body = objectMapper.readTree(res.getResponse().getContentAsString());
        JsonNode rows = body.get("rows");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("itemId").asText()).isEqualTo(lossItemId);

        BigDecimal gross = body.get("grossProfit").decimalValue();
        BigDecimal listed = body.get("listedProfit").decimalValue();
        BigDecimal refunds = body.get("refundsInWindow").decimalValue();
        BigDecimal removed = body.get("removedItemsProfit").decimalValue();
        BigDecimal airtime = body.get("airtimeProfit").decimalValue();

        assertThat(airtime).isEqualByComparingTo(new BigDecimal("30.00"));
        assertThat(removed).isEqualByComparingTo(new BigDecimal("-25.00"));
        assertThat(refunds).isEqualByComparingTo(new BigDecimal("0.00"));
        // The bridge must always add up to the card figure.
        assertThat(listed.add(refunds).add(removed).add(airtime))
                .isEqualByComparingTo(gross);
    }

    @Test
    void marginLeaks_usesBusinessZoneDayBoundary() throws Exception {
        LocalDate today = LocalDate.now(NAIROBI);
        Instant localMidnight = today.atStartOfDay(NAIROBI).toInstant();

        // 23:59 local yesterday — belongs to the previous day, must be excluded.
        String beforeItemId = seedProbeItem("SKU-BEFORE-MIDNIGHT");
        String beforeSaleId = seedSale(9200, new BigDecimal("10.00"));
        pinSoldAt(beforeSaleId, localMidnight.minusSeconds(60));
        seedSaleItemMargin(beforeSaleId, beforeItemId, 0, new BigDecimal("5.00"), new BigDecimal("30.00"));

        // 00:01 local today — belongs to today, must be included.
        String afterItemId = seedProbeItem("SKU-AFTER-MIDNIGHT");
        String afterSaleId = seedSale(9201, new BigDecimal("10.00"));
        pinSoldAt(afterSaleId, localMidnight.plusSeconds(60));
        seedSaleItemMargin(afterSaleId, afterItemId, 0, new BigDecimal("5.00"), new BigDecimal("30.00"));

        MvcResult res = mockMvc.perform(get("/api/v1/sales/intelligence/margin-leaks")
                        .param("from", today.toString())
                        .param("to", today.toString())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode rows = objectMapper.readTree(res.getResponse().getContentAsString()).get("rows");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("itemId").asText()).isEqualTo(afterItemId);
    }

    private void pinSoldAt(String saleId, Instant soldAt) {
        Sale sale = saleRepository.findById(saleId).orElseThrow();
        sale.setSoldAt(soldAt);
        saleRepository.save(sale);
    }

    @Test
    void dailyRevenueByCategory_bucketsByBusinessDayNotUtcDay() throws Exception {
        LocalDate today = LocalDate.now(NAIROBI);
        LocalDate yesterday = today.minusDays(1);
        Instant localMidnight = today.atStartOfDay(NAIROBI).toInstant();

        // 23:59 local yesterday → yesterday's bucket.
        String beforeSaleId = seedSale(9300, new BigDecimal("10.00"));
        pinSoldAt(beforeSaleId, localMidnight.minusSeconds(60));
        seedSaleItemMargin(beforeSaleId, itemDrinksId, 0, new BigDecimal("20.00"), new BigDecimal("10.00"));

        // 00:01 local today → today's bucket (UTC would file it under yesterday).
        String afterSaleId = seedSale(9301, new BigDecimal("10.00"));
        pinSoldAt(afterSaleId, localMidnight.plusSeconds(60));
        seedSaleItemMargin(afterSaleId, itemDrinksId, 0, new BigDecimal("30.00"), new BigDecimal("10.00"));

        MvcResult res = mockMvc.perform(
                        get("/api/v1/sales/intelligence/revenue-by-category/{categoryId}/daily", categoryDrinksId)
                                .param("from", yesterday.toString())
                                .param("to", today.toString())
                                .header("X-Tenant-Id", TENANT)
                                .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                                .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        List<CategoryDailyRevenueRow> rows = objectMapper.readValue(
                res.getResponse().getContentAsString(), new TypeReference<>() {});
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).date()).isEqualTo(yesterday);
        assertThat(rows.get(0).grossRevenue()).isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(rows.get(1).date()).isEqualTo(today);
        assertThat(rows.get(1).grossRevenue()).isEqualByComparingTo(new BigDecimal("30.00"));
    }

    @Test
    void itemVelocity_bucketsTodayByBusinessDayNotUtcDay() throws Exception {
        LocalDate today = LocalDate.now(NAIROBI);
        Instant localMidnight = today.atStartOfDay(NAIROBI).toInstant();

        // 23:59 local yesterday — yesterday's bucket, not today's.
        String beforeItemId = seedProbeItem("SKU-VELOCITY-BEFORE");
        String beforeSaleId = seedSale(9400, new BigDecimal("10.00"));
        pinSoldAt(beforeSaleId, localMidnight.minusSeconds(60));
        seedSaleItemMargin(beforeSaleId, beforeItemId, 0, new BigDecimal("5.00"), new BigDecimal("30.00"));

        // 00:01 local today — today's bucket (UTC would file it under yesterday).
        String afterItemId = seedProbeItem("SKU-VELOCITY-AFTER");
        String afterSaleId = seedSale(9401, new BigDecimal("10.00"));
        pinSoldAt(afterSaleId, localMidnight.plusSeconds(60));
        seedSaleItemMargin(afterSaleId, afterItemId, 0, new BigDecimal("5.00"), new BigDecimal("30.00"));

        MvcResult res = mockMvc.perform(get("/api/v1/sales/intelligence/item-velocity")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        List<ItemVelocityRow> rows = objectMapper.readValue(
                res.getResponse().getContentAsString(), new TypeReference<>() {});

        ItemVelocityRow after = rows.stream()
                .filter(row -> afterItemId.equals(row.itemId()))
                .findFirst()
                .orElseThrow();
        assertThat(after.todayQty()).isEqualByComparingTo("1.0000");
        assertThat(after.yesterdayQty()).isEqualByComparingTo("0.0000");

        ItemVelocityRow before = rows.stream()
                .filter(row -> beforeItemId.equals(row.itemId()))
                .findFirst()
                .orElseThrow();
        assertThat(before.todayQty()).isEqualByComparingTo("0.0000");
        assertThat(before.yesterdayQty()).isEqualByComparingTo("1.0000");
    }

    @Test
    void itemVelocity_usesOpenSellingPriceNotBundlePrice() throws Exception {
        Item cola = itemRepository.findById(itemDrinksId).orElseThrow();
        cola.setBundlePrice(new BigDecimal("17.00"));
        itemRepository.save(cola);

        SellingPrice branchPrice = new SellingPrice();
        branchPrice.setBusinessId(TENANT);
        branchPrice.setItemId(itemDrinksId);
        branchPrice.setBranchId(branchId);
        branchPrice.setPrice(new BigDecimal("15.00"));
        branchPrice.setEffectiveFrom(LocalDate.now(NAIROBI).minusDays(1));
        sellingPriceRepository.save(branchPrice);

        String saleId = seedSale(9500, new BigDecimal("15.00"));
        seedSaleItemMargin(saleId, itemDrinksId, 0, new BigDecimal("15.00"), new BigDecimal("10.00"));

        MvcResult res = mockMvc.perform(get("/api/v1/sales/intelligence/item-velocity")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isOk())
                .andReturn();

        List<ItemVelocityRow> rows = objectMapper.readValue(
                res.getResponse().getContentAsString(), new TypeReference<>() {});
        ItemVelocityRow colaRow = rows.stream()
                .filter(row -> itemDrinksId.equals(row.itemId()))
                .findFirst()
                .orElseThrow();
        assertThat(colaRow.sellingPrice()).isEqualByComparingTo("15.00");
    }

    private void openShift(BigDecimal openingCash) throws Exception {
        mockMvc.perform(post("/api/v1/shifts/open")
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"%s\",\"openingCash\":%s}".formatted(branchId, openingCash.toPlainString()))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, user.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_ID))
                .andExpect(status().isCreated());
    }

    private InventoryBatch batch(String id, String itemId, Instant receivedAt) {
        InventoryBatch b = new InventoryBatch();
        b.setId(id);
        b.setBusinessId(TENANT);
        b.setBranchId(branchId);
        b.setItemId(itemId);
        b.setSupplierId(null);
        b.setBatchNumber("BN-" + id.substring(0, 8));
        b.setSourceType("test");
        b.setSourceId(UUID.randomUUID().toString());
        BigDecimal qty = new BigDecimal("50");
        b.setInitialQuantity(qty);
        b.setQuantityRemaining(qty);
        b.setUnitCost(new BigDecimal("3.00"));
        b.setReceivedAt(receivedAt);
        b.setExpiryDate(LocalDate.of(2027, 1, 1));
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
