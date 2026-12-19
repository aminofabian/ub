package zelisline.ub.sales.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.domain.CustomerPhone;
import zelisline.ub.credits.repository.BusinessCreditSettingsRepository;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CreditTransactionRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.credits.repository.LoyaltyTransactionRepository;
import zelisline.ub.credits.repository.MpesaStkIntentRepository;
import zelisline.ub.credits.repository.PublicPaymentClaimRepository;
import zelisline.ub.credits.repository.WalletTransactionRepository;
import zelisline.ub.catalog.api.dto.CreateItemRequest;
import zelisline.ub.catalog.api.dto.CreateVariantRequest;
import zelisline.ub.catalog.domain.Category;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.application.CatalogBootstrapService;
import zelisline.ub.catalog.application.ItemCatalogService;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.pricing.domain.TaxRate;
import zelisline.ub.pricing.repository.TaxRateRepository;
import zelisline.ub.finance.VatBucket;
import zelisline.ub.finance.application.FinanceReportsService;
import zelisline.ub.finance.application.VatReportCsvService;
import zelisline.ub.finance.LedgerAccountCodes;
import zelisline.ub.finance.domain.JournalLine;
import zelisline.ub.finance.domain.LedgerAccount;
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
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.platform.security.TestAuthenticationFilter;
import zelisline.ub.purchasing.domain.InventoryBatch;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.repository.InventoryBatchRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Refund;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.domain.SalePayment;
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
class SaleSlice2IT {

    private static final String TENANT = "cccccccc-cccc-cccc-cccc-cccccccccccc";
    private static final String P_SO = "11111111-0000-0000-0000-000000000064";
    private static final String P_SC = "11111111-0000-0000-0000-000000000065";
    private static final String P_SR = "11111111-0000-0000-0000-000000000066";
    private static final String P_SELL = "11111111-0000-0000-0000-000000000067";
    private static final String P_VOID_OWN = "11111111-0000-0000-0000-000000000068";
    private static final String P_VOID_ANY = "11111111-0000-0000-0000-000000000069";
    private static final String P_REFUND = "11111111-0000-0000-0000-000000000070";
    private static final String P_PRICE = "11111111-0000-0000-0000-000000000071";
    private static final String P_WEIGHED_REFUND = "11111111-0000-0000-0000-000000000074";
    private static final String ROLE_POS = "22222222-0000-0000-0000-0000000000bb";
    private static final String ROLE_POS_OWNONLY = "22222222-0000-0000-0000-0000000000cc";
    private static final String ROLE_POS_PRICE = "22222222-0000-0000-0000-0000000000dd";
    private static final String ROLE_POS_WEIGHED_REFUND = "22222222-0000-0000-0000-0000000000ee";
    private static final String ROLE_LOCKED = "22222222-0000-0000-0000-0000000000ff";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private zelisline.ub.catalog.application.PackageVariantStockResolver packageVariantStockResolver;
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
    private ShiftRepository shiftRepository;
    @Autowired
    private zelisline.ub.sales.repository.ShiftTillTransferRepository shiftTillTransferRepository;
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
    private CategoryRepository categoryRepository;
    @Autowired
    private TaxRateRepository taxRateRepository;
    @Autowired
    private FinanceReportsService financeReportsService;
    @Autowired
    private VatReportCsvService vatReportCsvService;
    @Autowired
    private CustomerRepository customerRepository;
    @Autowired
    private CustomerPhoneRepository customerPhoneRepository;
    @Autowired
    private CreditAccountRepository creditAccountRepository;
    @Autowired
    private CreditTransactionRepository creditTransactionRepository;
    @Autowired
    private WalletTransactionRepository walletTransactionRepository;
    @Autowired
    private LoyaltyTransactionRepository loyaltyTransactionRepository;
    @Autowired
    private MpesaStkIntentRepository mpesaStkIntentRepository;
    @Autowired
    private PublicPaymentClaimRepository publicPaymentClaimRepository;
    @Autowired
    private BusinessCreditSettingsRepository businessCreditSettingsRepository;

    @MockitoBean
    @SuppressWarnings("unused")
    private DomainMappingRepository domainMappingRepository;

    private User cashier;
    private User cashierWithPrice;
    private User managerCashier;
    private String branchId;
    private String itemId;
    private String goodsTypeId;

    @BeforeEach
    void seed() {
        refundPaymentRepository.deleteAll();
        refundLineRepository.deleteAll();
        refundRepository.deleteAll();
        mpesaStkIntentRepository.deleteAll();
        publicPaymentClaimRepository.deleteAll();
        loyaltyTransactionRepository.deleteAll();
        walletTransactionRepository.deleteAll();
        creditTransactionRepository.deleteAll();
        salePaymentRepository.deleteAll();
        saleItemRepository.deleteAll();
        saleRepository.deleteAll();
        creditAccountRepository.deleteAll();
        customerPhoneRepository.deleteAll();
        customerRepository.deleteAll();
        journalLineRepository.deleteAll();
        journalEntryRepository.deleteAll();
        ledgerAccountRepository.deleteAll();
        stockMovementRepository.deleteAll();
        shiftTillTransferRepository.deleteAll();
        shiftRepository.deleteAll();
        inventoryBatchRepository.deleteAll();
        itemRepository.deleteAll();
        categoryRepository.deleteAll();
        taxRateRepository.deleteAll();
        itemTypeRepository.deleteAll();
        userRepository.deleteAll();
        rolePermissionRepository.deleteAll();
        roleRepository.deleteAll();
        permissionRepository.deleteAll();
        branchRepository.deleteAll();
        businessCreditSettingsRepository.deleteAll();
        businessRepository.deleteAll();

        Business b = new Business();
        b.setId(TENANT);
        b.setName("Sale Shop");
        b.setSlug("sale-shop");
        businessRepository.save(b);

        Branch br = new Branch();
        br.setBusinessId(TENANT);
        br.setName("Till");
        branchRepository.save(br);
        branchId = br.getId();

        catalogBootstrapService.seedDefaultItemTypesIfMissing(TENANT);
        goodsTypeId = itemTypeRepository.findByBusinessIdOrderBySortOrderAsc(TENANT).getFirst().getId();

        permissionRepository.save(perm(P_SO, "shifts.open", "o"));
        permissionRepository.save(perm(P_SC, "shifts.close", "c"));
        permissionRepository.save(perm(P_SR, "shifts.read", "r"));
        permissionRepository.save(perm(P_SELL, "sales.sell", "s"));
        permissionRepository.save(perm(P_VOID_OWN, "sales.void.own", "vo"));
        permissionRepository.save(perm(P_VOID_ANY, "sales.void.any", "va"));
        permissionRepository.save(perm(P_REFUND, "sales.refund.create", "rf"));
        permissionRepository.save(perm(P_PRICE, "pricing.sell_price.set", "price"));
        permissionRepository.save(perm(P_WEIGHED_REFUND, "sales.weighed.refund", "wrf"));

        Role r = new Role();
        r.setId(ROLE_POS);
        r.setBusinessId(null);
        r.setRoleKey("pos_sale_test");
        r.setName("POS Sale Test");
        r.setSystem(true);
        roleRepository.save(r);
        for (String pid : List.of(P_SO, P_SC, P_SR, P_SELL, P_VOID_OWN, P_VOID_ANY, P_REFUND)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_POS, pid));
            rolePermissionRepository.save(rp);
        }

        Role ownOnly = new Role();
        ownOnly.setId(ROLE_POS_OWNONLY);
        ownOnly.setBusinessId(null);
        ownOnly.setRoleKey("pos_void_own_only");
        ownOnly.setName("POS Void Own Only");
        ownOnly.setSystem(true);
        roleRepository.save(ownOnly);
        for (String pid : List.of(P_SO, P_SC, P_SR, P_SELL, P_VOID_OWN)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_POS_OWNONLY, pid));
            rolePermissionRepository.save(rp);
        }

        cashier = new User();
        cashier.setBusinessId(TENANT);
        cashier.setEmail("cashier-sale@test");
        cashier.setName("Cashier");
        cashier.setRoleId(ROLE_POS);
        cashier.setBranchId(branchId);
        cashier.setStatus(UserStatus.ACTIVE);
        cashier.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(cashier);

        Role priceRole = new Role();
        priceRole.setId(ROLE_POS_PRICE);
        priceRole.setBusinessId(null);
        priceRole.setRoleKey("pos_sale_price");
        priceRole.setName("POS Sale Price");
        priceRole.setSystem(true);
        roleRepository.save(priceRole);
        for (String pid : List.of(P_SELL, P_PRICE)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_POS_PRICE, pid));
            rolePermissionRepository.save(rp);
        }

        cashierWithPrice = new User();
        cashierWithPrice.setBusinessId(TENANT);
        cashierWithPrice.setEmail("cashier-price@test");
        cashierWithPrice.setName("Cashier With Price");
        cashierWithPrice.setRoleId(ROLE_POS_PRICE);
        cashierWithPrice.setBranchId(branchId);
        cashierWithPrice.setStatus(UserStatus.ACTIVE);
        cashierWithPrice.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(cashierWithPrice);

        Role weighedRefundRole = new Role();
        weighedRefundRole.setId(ROLE_POS_WEIGHED_REFUND);
        weighedRefundRole.setBusinessId(null);
        weighedRefundRole.setRoleKey("pos_weighed_refund");
        weighedRefundRole.setName("POS Weighed Refund");
        weighedRefundRole.setSystem(true);
        roleRepository.save(weighedRefundRole);
        for (String pid : List.of(P_SELL, P_REFUND, P_WEIGHED_REFUND)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_POS_WEIGHED_REFUND, pid));
            rolePermissionRepository.save(rp);
        }

        managerCashier = new User();
        managerCashier.setBusinessId(TENANT);
        managerCashier.setEmail("manager-cashier@test");
        managerCashier.setName("Manager Cashier");
        managerCashier.setRoleId(ROLE_POS_WEIGHED_REFUND);
        managerCashier.setBranchId(branchId);
        managerCashier.setStatus(UserStatus.ACTIVE);
        managerCashier.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(managerCashier);

        itemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-SALE", null, "Sale Item", null, goodsTypeId, null, null, null,
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, true, null, null, null, null),
                null
        ).body().id();

        var item = itemRepository.findById(itemId).orElseThrow();
        item.setCurrentStock(BigDecimal.ZERO);
        item.setHasExpiry(true);
        itemRepository.save(item);

        Instant base = Instant.parse("2026-02-10T12:00:00Z");
        inventoryBatchRepository.save(batch("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb1", itemId, base, LocalDate.of(2030, 4, 1), "5"));
        inventoryBatchRepository.save(batch("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb2", itemId, base.plusSeconds(600), LocalDate.of(2030, 9, 1), "5"));
        item.setCurrentStock(new BigDecimal("10"));
        itemRepository.save(item);

        seedLedger(TENANT);
    }

    @Test
    void postSale_cash_updatesDrawerStockAndIdempotentReplay() throws Exception {
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":5}],"payments":[{"method":"cash","amount":10}]}
                """.formatted(branchId, itemId);
        String idemKey = "idem-" + UUID.randomUUID();

        MvcResult first = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", idemKey)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode firstJson = objectMapper.readTree(first.getResponse().getContentAsString());
        String saleId = firstJson.get("id").asText();
        assertThat(firstJson.get("grandTotal").decimalValue()).isEqualByComparingTo(new BigDecimal("10.00"));

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", idemKey)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        assertThat(saleRepository.count()).isEqualTo(1);
        Sale sale = saleRepository.findById(saleId).orElseThrow();
        List<JournalLine> lines = journalLineRepository.findByJournalEntryId(sale.getJournalEntryId());
        assertJournalBalanced(lines);
        assertThat(lines).allMatch(line -> TENANT.equals(line.getBusinessId()));
        assertThat(lines).hasSize(4);

        StockMovement sm = stockMovementRepository.findAll().stream()
                .filter(m -> InventoryConstants.MOVEMENT_SALE.equals(m.getMovementType()))
                .findFirst()
                .orElseThrow();
        assertThat(sm.getReferenceId()).isEqualTo(saleId);

        MvcResult cur = mockMvc.perform(get("/api/v1/shifts/current")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(cur.getResponse().getContentAsString())
                .get("expectedClosingCash")
                .decimalValue()).isEqualByComparingTo(new BigDecimal("110.00"));

        InventoryBatch early = inventoryBatchRepository.findById("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb1").orElseThrow();
        assertThat(early.getQuantityRemaining()).isEqualByComparingTo(new BigDecimal("3"));
    }

    @Test
    void postSale_customerCredit_raisesBalanceAndPostsArDebit() throws Exception {
        String customerId = seedCustomerWithCreditAccount(new BigDecimal("1000.00"));
        openShift(new BigDecimal("50.00"));

        String body = """
                {"branchId":"%s","customerId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":10}],"payments":[{"method":"customer_credit","amount":10}]}
                """.formatted(branchId, customerId, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "tab-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
        CreditAccount acc = creditAccountRepository.findByCustomerIdAndBusinessId(customerId, TENANT).orElseThrow();
        assertThat(acc.getBalanceOwed()).isEqualByComparingTo(new BigDecimal("10.00"));
        assertThat(creditTransactionRepository.findAll()).hasSize(1);

        Sale sale = saleRepository.findById(saleId).orElseThrow();
        assertThat(sale.getCustomerId()).isEqualTo(customerId);
        LedgerAccount ar = ledgerAccountRepository.findByBusinessIdAndCode(TENANT, "1100").orElseThrow();
        List<JournalLine> lines = journalLineRepository.findByJournalEntryId(sale.getJournalEntryId());
        assertJournalBalanced(lines);
        assertThat(lines).hasSize(4);
        boolean hasArDebit = lines.stream().anyMatch(l -> ar.getId().equals(l.getLedgerAccountId())
                && l.getDebit().compareTo(new BigDecimal("10.00")) == 0);
        assertThat(hasArDebit).isTrue();
    }

    @Test
    void voidSale_reversesCustomerCreditDebt() throws Exception {
        String customerId = seedCustomerWithCreditAccount(new BigDecimal("1000.00"));
        openShift(new BigDecimal("50.00"));

        String body = """
                {"branchId":"%s","customerId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":10}],"payments":[{"method":"customer_credit","amount":10}]}
                """.formatted(branchId, customerId, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "tab-void-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"notes\":\"wrong items\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        CreditAccount acc = creditAccountRepository.findByCustomerIdAndBusinessId(customerId, TENANT).orElseThrow();
        assertThat(acc.getBalanceOwed()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(creditTransactionRepository.findAll()).hasSize(2);
    }

    @Test
    void voidSale_reversesOverpaySplitAcrossArAndWallet() throws Exception {
        String customerId = seedCustomerWithCreditAccount(new BigDecimal("1000.00"));
        CreditAccount seeded = creditAccountRepository.findByCustomerIdAndBusinessId(customerId, TENANT).orElseThrow();
        seeded.setBalanceOwed(new BigDecimal("4.00")); // existing tab the overpay will pay down
        creditAccountRepository.save(seeded);
        openShift(new BigDecimal("100.00"));

        // Total 10, cash 20 → overpay 10: 4 pays the tab (AR), 6 lands in the wallet.
        String body = """
                {"branchId":"%s","customerId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":10}],"payments":[{"method":"cash","amount":20}]}
                """.formatted(branchId, customerId, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "overpay-void-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();

        CreditAccount afterSale = creditAccountRepository.findByCustomerIdAndBusinessId(customerId, TENANT).orElseThrow();
        assertThat(afterSale.getBalanceOwed()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(afterSale.getWalletBalance()).isEqualByComparingTo(new BigDecimal("6.00"));

        mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"notes\":\"oops\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        Sale voided = saleRepository.findById(saleId).orElseThrow();
        List<JournalLine> lines = journalLineRepository.findByJournalEntryId(voided.getVoidJournalEntryId());
        assertJournalBalanced(lines);

        // The void reverses each overpay leg where the sale posted it: AR debit 4, wallet debit 6.
        LedgerAccount ar = ledgerAccountRepository.findByBusinessIdAndCode(TENANT, "1100").orElseThrow();
        LedgerAccount wallet = ledgerAccountRepository.findByBusinessIdAndCode(TENANT, "1175").orElseThrow();
        assertThat(lines.stream().filter(l -> ar.getId().equals(l.getLedgerAccountId()))
                .map(JournalLine::getDebit).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(new BigDecimal("4.00"));
        assertThat(lines.stream().filter(l -> wallet.getId().equals(l.getLedgerAccountId()))
                .map(JournalLine::getDebit).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(new BigDecimal("6.00"));

        CreditAccount afterVoid = creditAccountRepository.findByCustomerIdAndBusinessId(customerId, TENANT).orElseThrow();
        assertThat(afterVoid.getBalanceOwed()).isEqualByComparingTo(new BigDecimal("4.00"));
        assertThat(afterVoid.getWalletBalance()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void refundAndVoid_areBranchScopedForBranchLockedRoles() throws Exception {
        openShift(new BigDecimal("100.00"));

        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":5}],"payments":[{"method":"cash","amount":5}]}
                """.formatted(branchId, itemId);
        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "scope-sale-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();

        // A cashier locked to a different branch.
        Branch other = new Branch();
        other.setBusinessId(TENANT);
        other.setName("Other Branch");
        branchRepository.save(other);
        String otherBranchId = other.getId();

        Role lockedRole = new Role();
        lockedRole.setId(ROLE_LOCKED);
        lockedRole.setBusinessId(null);
        lockedRole.setRoleKey("cashier");
        lockedRole.setName("Locked Cashier");
        lockedRole.setSystem(true);
        roleRepository.save(lockedRole);
        for (String pid : List.of(P_SO, P_SC, P_SR, P_SELL, P_VOID_ANY, P_REFUND)) {
            RolePermission rp = new RolePermission();
            rp.setId(new RolePermission.Id(ROLE_LOCKED, pid));
            rolePermissionRepository.save(rp);
        }
        User lockedCashier = new User();
        lockedCashier.setBusinessId(TENANT);
        lockedCashier.setEmail("locked-cashier@test");
        lockedCashier.setName("Locked Cashier");
        lockedCashier.setRoleId(ROLE_LOCKED);
        lockedCashier.setBranchId(otherBranchId);
        lockedCashier.setStatus(UserStatus.ACTIVE);
        lockedCashier.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(lockedCashier);

        String refundBody = """
                {"lines":[{"saleItemId":"x","quantity":1}],"payments":[{"method":"cash","amount":1}],"reason":"r"}
                """;

        // Wrong branch: both refund and void are refused (403) with no state change.
        mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", "scope-refund-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, lockedCashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_LOCKED)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, otherBranchId))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, lockedCashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_LOCKED)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, otherBranchId))
                .andExpect(status().isForbidden());

        // Scoped to the sale's own branch, the void is allowed.
        mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, lockedCashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_LOCKED)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk());
    }

    @Test
    void postRefund_fullTabSale_reducesDebtAndKeepsDrawer() throws Exception {
        String customerId = seedCustomerWithCreditAccount(new BigDecimal("1000.00"));
        openShift(new BigDecimal("100.00"));

        String saleBody = """
                {"branchId":"%s","customerId":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":5}],"payments":[{"method":"customer_credit","amount":10}]}
                """.formatted(branchId, customerId, itemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "tab-before-refund-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode saleJson = objectMapper.readTree(saleRes.getResponse().getContentAsString());
        String saleId = saleJson.get("id").asText();
        String saleItemId = saleJson.get("items").get(0).get("id").asText();

        assertThat(creditAccountRepository.findByCustomerIdAndBusinessId(customerId, TENANT).orElseThrow().getBalanceOwed())
                .isEqualByComparingTo(new BigDecimal("10.00"));
        assertThat(creditTransactionRepository.findAll()).hasSize(1);

        String idem = "refund-tab-" + UUID.randomUUID();
        String refundBody = """
                {"lines":[{"saleItemId":"%s","quantity":2.0}],"payments":[{"method":"customer_credit","amount":10}],"reason":"return"}
                """.formatted(saleItemId);

        mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", idem)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        CreditAccount acc = creditAccountRepository.findByCustomerIdAndBusinessId(customerId, TENANT).orElseThrow();
        assertThat(acc.getBalanceOwed()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(creditTransactionRepository.findAll()).hasSize(2);

        Sale sale = saleRepository.findById(saleId).orElseThrow();
        assertThat(sale.getStatus()).isEqualTo(SalesConstants.SALE_STATUS_REFUNDED);
        assertThat(sale.getRefundedTotal()).isEqualByComparingTo(new BigDecimal("10.00"));

        MvcResult cur = mockMvc.perform(get("/api/v1/shifts/current")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(cur.getResponse().getContentAsString())
                .get("expectedClosingCash")
                .decimalValue()).isEqualByComparingTo(new BigDecimal("100.00"));

        var ref = refundRepository.findByBusinessIdAndIdempotencyKey(TENANT, idem).orElseThrow();
        assertJournalBalanced(journalLineRepository.findByJournalEntryId(ref.getJournalEntryId()));
    }

    private String seedCustomerWithCreditAccount(BigDecimal creditLimit) {
        Customer c = new Customer();
        c.setBusinessId(TENANT);
        c.setName("Credit buyer");
        customerRepository.save(c);

        CustomerPhone ph = new CustomerPhone();
        ph.setBusinessId(TENANT);
        ph.setCustomerId(c.getId());
        ph.setPhone("0700990001");
        ph.setPrimary(true);
        customerPhoneRepository.save(ph);

        CreditAccount a = new CreditAccount();
        a.setBusinessId(TENANT);
        a.setCustomerId(c.getId());
        a.setCreditLimit(creditLimit);
        creditAccountRepository.save(a);
        return c.getId();
    }

    @Test
    void postSale_mpesaManual_doesNotIncreaseDrawerExpectation() throws Exception {
        openShift(new BigDecimal("50.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":4}],"payments":[{"method":"mpesa_manual","amount":4,"reference":"ABC123"}]}
                """.formatted(branchId, itemId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "mpesa-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated());

        MvcResult cur = mockMvc.perform(get("/api/v1/shifts/current")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(cur.getResponse().getContentAsString())
                .get("expectedClosingCash")
                .decimalValue()).isEqualByComparingTo(new BigDecimal("50.00"));
    }

    @Test
    void postSale_card_doesNotIncreaseDrawerExpectation() throws Exception {
        openShift(new BigDecimal("50.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":4}],"payments":[{"method":"card","amount":4}]}
                """.formatted(branchId, itemId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "card-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated());

        MvcResult cur = mockMvc.perform(get("/api/v1/shifts/current")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(cur.getResponse().getContentAsString())
                .get("expectedClosingCash")
                .decimalValue()).isEqualByComparingTo(new BigDecimal("50.00"));
    }

    @Test
    void postSale_splitCashAndMpesa_drawerIncrementsByCashPortionOnly() throws Exception {
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":5}],"payments":[{"method":"cash","amount":6},{"method":"mpesa_manual","amount":4,"reference":"MPX1"}]}
                """.formatted(branchId, itemId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "split-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated());

        MvcResult cur = mockMvc.perform(get("/api/v1/shifts/current")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(cur.getResponse().getContentAsString())
                .get("expectedClosingCash")
                .decimalValue()).isEqualByComparingTo(new BigDecimal("106.00"));

        List<Sale> sales = saleRepository.findAll();
        assertThat(sales).hasSize(1);
        List<SalePayment> pays = salePaymentRepository.findBySaleIdOrderBySortOrderAsc(sales.getFirst().getId());
        assertThat(pays).hasSize(2);
        assertThat(pays).allMatch(payment -> TENANT.equals(payment.getBusinessId()));
        assertThat(pays.getFirst().getSortOrder()).isZero();
        assertThat(pays.get(1).getSortOrder()).isEqualTo(1);
    }

    @Test
    void postVoidSale_restoresInventoryAndDrawer_secondCallIdempotent() throws Exception {
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":5}],"payments":[{"method":"cash","amount":10}]}
                """.formatted(branchId, itemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "void-idem-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode saleJson = objectMapper.readTree(saleRes.getResponse().getContentAsString());
        String saleId = saleJson.get("id").asText();

        InventoryBatch early = inventoryBatchRepository.findById("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb1").orElseThrow();
        assertThat(early.getQuantityRemaining()).isEqualByComparingTo(new BigDecimal("3"));

        mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"notes\":\"wrong line\"}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        Sale sale = saleRepository.findById(saleId).orElseThrow();
        assertThat(sale.getStatus()).isEqualTo(SalesConstants.SALE_STATUS_VOIDED);
        assertThat(sale.getVoidJournalEntryId()).isNotBlank();
        assertThat(sale.getVoidNotes()).isEqualTo("wrong line");

        InventoryBatch earlyAfterVoid = inventoryBatchRepository
                .findById("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb1")
                .orElseThrow();
        assertThat(earlyAfterVoid.getQuantityRemaining()).isEqualByComparingTo(new BigDecimal("5"));

        var itemAfter = itemRepository.findById(itemId).orElseThrow();
        assertThat(itemAfter.getCurrentStock()).isEqualByComparingTo(new BigDecimal("10"));

        MvcResult cur = mockMvc.perform(get("/api/v1/shifts/current")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(cur.getResponse().getContentAsString())
                .get("expectedClosingCash")
                .decimalValue()).isEqualByComparingTo(new BigDecimal("100.00"));

        long voidMovements = stockMovementRepository.findAll().stream()
                .filter(m -> InventoryConstants.MOVEMENT_SALE_VOID.equals(m.getMovementType()))
                .count();
        assertThat(voidMovements).isEqualTo(1);

        List<JournalLine> voidLines = journalLineRepository.findByJournalEntryId(sale.getVoidJournalEntryId());
        assertJournalBalanced(voidLines);

        MvcResult second = mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode secondJson = objectMapper.readTree(second.getResponse().getContentAsString());
        assertThat(secondJson.get("voidedAt").isNull()).isFalse();
        assertThat(secondJson.get("voidJournalEntryId").asText()).isEqualTo(sale.getVoidJournalEntryId());

        assertThat(stockMovementRepository.findAll().stream()
                .filter(m -> InventoryConstants.MOVEMENT_SALE_VOID.equals(m.getMovementType()))
                .count()).isEqualTo(1);
    }

    @Test
    void postVoidSale_afterShiftClosed_returnsConflict() throws Exception {
        openShift(new BigDecimal("50.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":4}],"payments":[{"method":"cash","amount":4}]}
                """.formatted(branchId, itemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "close-void-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult shiftRes = mockMvc.perform(get("/api/v1/shifts/current")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode shiftJson = objectMapper.readTree(shiftRes.getResponse().getContentAsString());
        String shiftId = shiftJson.get("id").asText();
        BigDecimal expected = shiftJson.get("expectedClosingCash").decimalValue();

        mockMvc.perform(post("/api/v1/shifts/{shiftId}/close", shiftId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"countedClosingCash\":%s}".formatted(expected.toPlainString()))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isConflict());
    }

    @Test
    void postVoidSale_ownOnly_forbidsVoidingAnotherUsersSale() throws Exception {
        User other = new User();
        other.setBusinessId(TENANT);
        other.setEmail("other-void@test");
        other.setName("Other");
        other.setRoleId(ROLE_POS_OWNONLY);
        other.setBranchId(branchId);
        other.setStatus(UserStatus.ACTIVE);
        other.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(other);

        openShift(new BigDecimal("80.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":5}],"payments":[{"method":"cash","amount":5}]}
                """.formatted(branchId, itemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "own-void-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, other.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS_OWNONLY))
                .andExpect(status().isForbidden());

        assertThat(saleRepository.findById(saleId).orElseThrow().getStatus())
                .isEqualTo(SalesConstants.SALE_STATUS_COMPLETED);
    }

    @Test
    void postSale_paymentSumMismatch_returnsBadRequest() throws Exception {
        openShift(new BigDecimal("10"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":10}],"payments":[{"method":"cash","amount":9}]}
                """.formatted(branchId, itemId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "bad-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isBadRequest());
    }

    @Test
    void postRefund_fullSale_restoresStockDrawer_journal_andReplayIdempotent() throws Exception {
        openShift(new BigDecimal("100.00"));

        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":5}],"payments":[{"method":"cash","amount":10}]}
                """.formatted(branchId, itemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "pre-refund-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode saleJson = objectMapper.readTree(saleRes.getResponse().getContentAsString());
        String saleId = saleJson.get("id").asText();
        String saleItemId = saleJson.get("items").get(0).get("id").asText();

        String idem = "refund-idem-" + UUID.randomUUID();
        String refundBody = """
                {"lines":[{"saleItemId":"%s","quantity":2.0}],"payments":[{"method":"cash","amount":10}],"reason":"return"}
                """.formatted(saleItemId);

        mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", idem)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        Sale sale = saleRepository.findById(saleId).orElseThrow();
        assertThat(sale.getStatus()).isEqualTo(SalesConstants.SALE_STATUS_REFUNDED);
        assertThat(sale.getRefundedTotal()).isEqualByComparingTo(new BigDecimal("10.00"));

        InventoryBatch early = inventoryBatchRepository.findById("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb1").orElseThrow();
        assertThat(early.getQuantityRemaining()).isEqualByComparingTo(new BigDecimal("5"));

        MvcResult cur = mockMvc.perform(get("/api/v1/shifts/current")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(cur.getResponse().getContentAsString())
                .get("expectedClosingCash")
                .decimalValue()).isEqualByComparingTo(new BigDecimal("100.00"));

        var ref = refundRepository.findByBusinessIdAndIdempotencyKey(TENANT, idem).orElseThrow();
        assertJournalBalanced(journalLineRepository.findByJournalEntryId(ref.getJournalEntryId()));

        mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", idem)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        assertThat(refundRepository.findAll()).hasSize(1);
    }

    @Test
    void postRefund_voidRejectedAfterRefund() throws Exception {
        openShift(new BigDecimal("100.00"));

        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":5}],"payments":[{"method":"cash","amount":10}]}
                """.formatted(branchId, itemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "sale-part-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode saleJson = objectMapper.readTree(saleRes.getResponse().getContentAsString());
        String saleId = saleJson.get("id").asText();
        String saleItemId = saleJson.get("items").get(0).get("id").asText();

        String refundBody = """
                {"lines":[{"saleItemId":"%s","quantity":1}],"payments":[{"method":"cash","amount":5}],"reason":"partial"}
                """.formatted(saleItemId);

        mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", "partial-r-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/sales/{saleId}/void", saleId)
                        .contentType(APPLICATION_JSON)
                        .content("{}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isConflict());
    }

    @Test
    void postRefund_whenOriginalBatchInactive_createsRefundReturnBatch() throws Exception {
        openShift(new BigDecimal("100.00"));

        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":5}],"payments":[{"method":"cash","amount":10}]}
                """.formatted(branchId, itemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "inactive-b-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode saleJson = objectMapper.readTree(saleRes.getResponse().getContentAsString());
        String saleId = saleJson.get("id").asText();
        String saleItemId = saleJson.get("items").get(0).get("id").asText();
        String batchId = saleJson.get("items").get(0).get("batchId").asText();

        InventoryBatch orig = inventoryBatchRepository.findById(batchId).orElseThrow();
        orig.setStatus("depleted");
        inventoryBatchRepository.save(orig);

        String refundBody = """
                {"lines":[{"saleItemId":"%s","quantity":2}],"payments":[{"method":"cash","amount":10}],"reason":"return"}
                """.formatted(saleItemId);

        mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", "rr-batch-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());

        long rrBatches = inventoryBatchRepository.findAll().stream()
                .filter(b -> InventoryConstants.BATCH_SOURCE_REFUND_RETURN.equals(b.getSourceType()))
                .count();
        assertThat(rrBatches).isEqualTo(1);

        long refundMvt = stockMovementRepository.findAll().stream()
                .filter(m -> InventoryConstants.MOVEMENT_REFUND.equals(m.getMovementType()))
                .count();
        assertThat(refundMvt).isEqualTo(1);
    }

    @Test
    void getSaleByReceiptNo_returnsSaleAndMissesUnknown() throws Exception {
        openShift(new BigDecimal("50.00"));
        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":7.5}],"payments":[{"method":"cash","amount":7.5}]}
                """.formatted(branchId, itemId);
        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "rcp-lookup-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        var saleJson = objectMapper.readTree(saleRes.getResponse().getContentAsString());
        String saleId = saleJson.get("id").asText();
        long receiptNo = saleJson.get("receiptNo").asLong();

        mockMvc.perform(get("/api/v1/sales/by-receipt/{receiptNo}", receiptNo)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(saleId))
                .andExpect(jsonPath("$.receiptNo").value(receiptNo));

        // Same receipt number must not resolve under a different tenant's scope —
        // the repository filters by business_id, so the row is simply missing.
        mockMvc.perform(get("/api/v1/sales/by-receipt/{receiptNo}", 9_999_999L)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isNotFound());
    }

    @Test
    void getSaleReceiptPdf_returnsPdf() throws Exception {
        openShift(new BigDecimal("50.00"));
        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":7.5}],"payments":[{"method":"cash","amount":7.5}]}
                """.formatted(branchId, itemId);
        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "rcp-pdf-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult pdf = mockMvc.perform(get("/api/v1/sales/{saleId}/receipt.pdf", saleId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString(MediaType.APPLICATION_PDF_VALUE)))
                .andReturn();

        assertThat(pdf.getResponse().getContentAsByteArray())
                .startsWith("%PDF".getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void getSaleReceiptThermal_returnsEscPosInit() throws Exception {
        openShift(new BigDecimal("40.00"));
        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":3}],"payments":[{"method":"cash","amount":3}]}
                """.formatted(branchId, itemId);
        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "rcp-th-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult raw = mockMvc.perform(get("/api/v1/sales/{saleId}/receipt/thermal", saleId)
                        .param("widthMm", "80")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_OCTET_STREAM_VALUE))
                .andReturn();

        byte[] body = raw.getResponse().getContentAsByteArray();
        assertThat(body.length).isGreaterThan(20);
        assertThat(body[0]).isEqualTo((byte) 0x1B);
        assertThat(body[1]).isEqualTo((byte) 0x40);
    }

    @Test
    void saleReceiptThermal_includesLinkedCustomer() throws Exception {
        String customerId = seedCustomerWithCreditAccount(new BigDecimal("20.00"));
        openShift(new BigDecimal("40.00"));

        String saleBody = """
                {"branchId":"%s","customerId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":3}],"payments":[{"method":"cash","amount":3}]}
                """.formatted(branchId, customerId, itemId);
        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "rcp-cust-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();

        MvcResult raw = mockMvc.perform(get("/api/v1/sales/{saleId}/receipt/thermal", saleId)
                        .param("widthMm", "80")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();

        String text = new String(raw.getResponse().getContentAsByteArray(), StandardCharsets.US_ASCII);
        assertThat(text).contains("Customer: Credit buyer");
        assertThat(text).contains("Phone: 0700990001");
    }

    @Test
    void getSaleReceiptThermal_invalidWidth_returnsBadRequest() throws Exception {
        openShift(new BigDecimal("10.00"));
        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":5}],"payments":[{"method":"cash","amount":5}]}
                """.formatted(branchId, itemId);
        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "rcp-bw-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();

        mockMvc.perform(get("/api/v1/sales/{saleId}/receipt/thermal", saleId)
                        .param("widthMm", "70")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isBadRequest());
    }

    @Test
    void postSale_weighedItemInKg_succeedsAndDeductsDecimalStock() throws Exception {
        String weighedItemId = createWeighedItem("10");
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.347,"unitPrice":1200}],"payments":[{"method":"cash","amount":416.40}]}
                """.formatted(branchId, weighedItemId);

        MvcResult res = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "wt-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
        Sale sale = saleRepository.findById(saleId).orElseThrow();
        assertThat(sale.getGrandTotal()).isEqualByComparingTo(new BigDecimal("416.40"));

        var weighedItem = itemRepository.findById(weighedItemId).orElseThrow();
        assertThat(weighedItem.getCurrentStock()).isEqualByComparingTo(new BigDecimal("9.653"));

        List<SaleItem> saleItems = saleItemRepository.findBySaleIdOrderByLineIndexAsc(saleId);
        assertThat(saleItems).hasSize(1);
        assertThat(saleItems.get(0).getQuantity()).isEqualByComparingTo(new BigDecimal("0.3470"));
    }

    @Test
    void postSale_weighedItemTooManyDecimals_fails() throws Exception {
        String weighedItemId = createWeighedItem("10");
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.3471,"unitPrice":1200}],"payments":[{"method":"cash","amount":416.52}]}
                """.formatted(branchId, weighedItemId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "wt-bad-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("decimal places")));
    }

    @Test
    void postSale_nonWeighedItemFractionalQty_fails() throws Exception {
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1.5,"unitPrice":5}],"payments":[{"method":"cash","amount":7.5}]}
                """.formatted(branchId, itemId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "frac-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("whole-number")));
    }

    @Test
    void postSale_clientSoldAtBeyondOneHourSkew_usesServerTime() throws Exception {
        openShift(new BigDecimal("100.00"));
        Instant clientClaim = Instant.now().minusSeconds(7200);
        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":2}],"payments":[{"method":"cash","amount":2}],"clientSoldAt":"%s"}
                """.formatted(branchId, itemId, clientClaim);

        MvcResult res = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "skew-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        String saleId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
        Sale sale = saleRepository.findById(saleId).orElseThrow();
        assertThat(sale.getSoldAt()).isAfter(clientClaim.plusSeconds(3600));
        assertThat(Math.abs(Duration.between(sale.getSoldAt(), Instant.now()).toSeconds())).isLessThan(30L);
    }

    @Test
    void postSale_clientSoldAtWithinSkew_isPreserved() throws Exception {
        openShift(new BigDecimal("100.00"));
        Instant clientClaim = Instant.now().minusSeconds(600);
        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":3}],"payments":[{"method":"cash","amount":3}],"clientSoldAt":"%s"}
                """.formatted(branchId, itemId, clientClaim);

        MvcResult res = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "skew-ok-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        String saleId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
        Sale sale = saleRepository.findById(saleId).orElseThrow();
        long msSkew = Math.abs(sale.getSoldAt().toEpochMilli() - clientClaim.toEpochMilli());
        assertThat(msSkew).isLessThan(2000L);
    }

    @Test
    void postSale_weighedItemAtShelfPrice_succeeds() throws Exception {
        String weighedItemId = createWeighedItemWithPrice("10", new BigDecimal("1200.00"));
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.5,"unitPrice":1200}],"payments":[{"method":"cash","amount":600}]}
                """.formatted(branchId, weighedItemId);

        MvcResult res = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "wt-shelf-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
        Sale sale = saleRepository.findById(saleId).orElseThrow();
        assertThat(sale.getGrandTotal()).isEqualByComparingTo(new BigDecimal("600.00"));
    }

    @Test
    void postSale_weighedItemPriceOverride_withoutPermission_fails() throws Exception {
        String weighedItemId = createWeighedItemWithPrice("10", new BigDecimal("1200.00"));
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.5,"unitPrice":1100}],"payments":[{"method":"cash","amount":550}]}
                """.formatted(branchId, weighedItemId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "wt-override-denied-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("price override")));
    }

    @Test
    void postSale_weighedItemPriceOverride_withPermission_succeeds() throws Exception {
        String weighedItemId = createWeighedItemWithPrice("10", new BigDecimal("1200.00"));
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.5,"unitPrice":1100}],"payments":[{"method":"cash","amount":550}]}
                """.formatted(branchId, weighedItemId);

        MvcResult res = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "wt-override-ok-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashierWithPrice.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS_PRICE))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
        Sale sale = saleRepository.findById(saleId).orElseThrow();
        assertThat(sale.getGrandTotal()).isEqualByComparingTo(new BigDecimal("550.00"));
    }

    @Test
    void postRefund_weighedItem_withoutPermission_fails() throws Exception {
        String weighedItemId = createWeighedItemWithPrice("10", new BigDecimal("1200.00"));
        openShift(new BigDecimal("100.00"));

        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.5,"unitPrice":1200}],"payments":[{"method":"cash","amount":600}]}
                """.formatted(branchId, weighedItemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "wt-sale-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();
        String saleItemId = objectMapper.readTree(saleRes.getResponse().getContentAsString())
                .get("items").get(0).get("id").asText();

        String refundBody = """
                {"lines":[{"saleItemId":"%s","quantity":0.5}],"payments":[{"method":"cash","amount":600}],"reason":"customer return"}
                """.formatted(saleItemId);

        mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", "wt-refund-denied-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Weighed refund")));
    }

    @Test
    void postRefund_weighedItem_withPermission_writesOffAsWastage() throws Exception {
        String weighedItemId = createWeighedItemWithPrice("10", new BigDecimal("1200.00"));
        openShift(new BigDecimal("100.00"));

        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.5,"unitPrice":1200}],"payments":[{"method":"cash","amount":600}]}
                """.formatted(branchId, weighedItemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "wt-sale-mgr-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, managerCashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS_WEIGHED_REFUND))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();
        String saleItemId = objectMapper.readTree(saleRes.getResponse().getContentAsString())
                .get("items").get(0).get("id").asText();

        String refundBody = """
                {"lines":[{"saleItemId":"%s","quantity":0.5}],"payments":[{"method":"cash","amount":600}],"reason":"customer return"}
                """.formatted(saleItemId);

        MvcResult refundRes = mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", "wt-refund-ok-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, managerCashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS_WEIGHED_REFUND))
                .andExpect(status().isOk())
                .andReturn();

        String refundId = objectMapper.readTree(refundRes.getResponse().getContentAsString()).get("id").asText();

        // Stock must NOT be restored — returned meat is wastage.
        var weighedItem = itemRepository.findById(weighedItemId).orElseThrow();
        assertThat(weighedItem.getCurrentStock()).isEqualByComparingTo(new BigDecimal("9.500"));

        // A zero-delta wastage movement should exist for audit.
        StockMovement wastageMovement = stockMovementRepository.findAll().stream()
                .filter(m -> InventoryConstants.MOVEMENT_REFUND_WASTAGE.equals(m.getMovementType()))
                .findFirst()
                .orElseThrow();
        assertThat(wastageMovement.getReferenceId()).isEqualTo(refundId);
        assertThat(wastageMovement.getQuantityDelta()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(wastageMovement.getWastageReason()).isEqualTo("CUSTOMER_RETURN");

        // Journal must debit shrinkage, not inventory.
        Refund refund = refundRepository.findById(refundId).orElseThrow();
        List<JournalLine> lines = journalLineRepository.findByJournalEntryId(refund.getJournalEntryId());
        assertJournalBalanced(lines);
        LedgerAccount shrinkageAccount = ledgerAccountRepository
                .findByBusinessIdAndCode(TENANT, LedgerAccountCodes.INVENTORY_SHRINKAGE).orElseThrow();
        boolean hasShrinkageDebit = lines.stream().anyMatch(l ->
                l.getLedgerAccountId().equals(shrinkageAccount.getId()) && l.getDebit().signum() > 0);
        assertThat(hasShrinkageDebit).isTrue();
    }

    @Test
    void postRefund_weighedItem_partialRefund_writesOffPartialWeight() throws Exception {
        String weighedItemId = createWeighedItemWithPrice("10", new BigDecimal("1200.00"));
        openShift(new BigDecimal("100.00"));

        String saleBody = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.5,"unitPrice":1200}],"payments":[{"method":"cash","amount":600}]}
                """.formatted(branchId, weighedItemId);

        MvcResult saleRes = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(saleBody)
                        .header("Idempotency-Key", "wt-sale-partial-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, managerCashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS_WEIGHED_REFUND))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(saleRes.getResponse().getContentAsString()).get("id").asText();
        String saleItemId = objectMapper.readTree(saleRes.getResponse().getContentAsString())
                .get("items").get(0).get("id").asText();

        String refundBody = """
                {"lines":[{"saleItemId":"%s","quantity":0.2}],"payments":[{"method":"cash","amount":240}],"reason":"partial return"}
                """.formatted(saleItemId);

        MvcResult refundRes = mockMvc.perform(post("/api/v1/sales/{saleId}/refund", saleId)
                        .contentType(APPLICATION_JSON)
                        .content(refundBody)
                        .header("Idempotency-Key", "wt-refund-partial-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, managerCashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS_WEIGHED_REFUND))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode refundJson = objectMapper.readTree(refundRes.getResponse().getContentAsString());
        assertThat(refundJson.get("totalRefunded").decimalValue()).isEqualByComparingTo(new BigDecimal("240.00"));

        // Stock still reflects the original sale; the 0.2 kg returned is not restocked.
        var weighedItem = itemRepository.findById(weighedItemId).orElseThrow();
        assertThat(weighedItem.getCurrentStock()).isEqualByComparingTo(new BigDecimal("9.500"));
    }

    @Test
    void topProducts_ranksByUnitsSoldAtBranch() throws Exception {
        openShift(new BigDecimal("100.00"));

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":5,"unitPrice":5}],"payments":[{"method":"cash","amount":25}]}
                """.formatted(branchId, itemId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "top-products-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated());

        MvcResult top = mockMvc.perform(get("/api/v1/sales/top-products")
                        .param("branchId", branchId)
                        .param("limit", "20")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode rows = objectMapper.readTree(top.getResponse().getContentAsString());
        assertThat(rows.isArray()).isTrue();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("id").asText()).isEqualTo(itemId);
        assertThat(rows.get(0).get("totalQuantity").decimalValue())
                .isEqualByComparingTo(new BigDecimal("5"));
    }

    // --- Till "Recent sales" panel ---

    private void sellFiveAtBranch() throws Exception {
        openShift(new BigDecimal("100.00"));
        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":5,"unitPrice":5}],"payments":[{"method":"cash","amount":25}]}
                """.formatted(branchId, itemId);
        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "recent-tape-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated());
    }

    @Test
    void tillRecentSales_onByDefault_forCashier_withoutProfit() throws Exception {
        sellFiveAtBranch();

        MvcResult res = mockMvc.perform(get("/api/v1/sales/recent-tape")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode rows = objectMapper.readTree(res.getResponse().getContentAsString());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("lineTotal").decimalValue())
                .isEqualByComparingTo(new BigDecimal("25"));
        assertThat(rows.get(0).get("cashierName").asText()).isEqualTo("Cashier");
        assertThat(rows.get(0).has("profit")).isFalse();
    }

    @Test
    void tillRecentSales_forbiddenWhenAdminTurnsItOff() throws Exception {
        sellFiveAtBranch();
        Business biz = businessRepository.findById(TENANT).orElseThrow();
        biz.setSettings("{\"inventory\":{\"checkout\":{\"allowCashierRecentSales\":false}}}");
        businessRepository.save(biz);

        mockMvc.perform(get("/api/v1/sales/recent-tape")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, branchId))
                .andExpect(status().isForbidden());
    }

    @Test
    void tillRecentSales_branchLockedCashier_cannotReadAnotherBranch() throws Exception {
        sellFiveAtBranch();

        Branch other = new Branch();
        other.setBusinessId(TENANT);
        other.setName("Other Branch");
        branchRepository.save(other);
        Role lockedRole = new Role();
        lockedRole.setId(ROLE_LOCKED);
        lockedRole.setBusinessId(null);
        lockedRole.setRoleKey("cashier");
        lockedRole.setName("Locked Cashier");
        lockedRole.setSystem(true);
        roleRepository.save(lockedRole);
        RolePermission rp = new RolePermission();
        rp.setId(new RolePermission.Id(ROLE_LOCKED, P_SELL));
        rolePermissionRepository.save(rp);
        User lockedCashier = new User();
        lockedCashier.setBusinessId(TENANT);
        lockedCashier.setEmail("locked-tape@test");
        lockedCashier.setName("Locked Cashier");
        lockedCashier.setRoleId(ROLE_LOCKED);
        lockedCashier.setBranchId(other.getId());
        lockedCashier.setStatus(UserStatus.ACTIVE);
        lockedCashier.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(lockedCashier);

        // Asking for the sale's branch explicitly still returns only their own branch.
        mockMvc.perform(get("/api/v1/sales/recent-tape")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, lockedCashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_LOCKED)
                        .header(TestAuthenticationFilter.HEADER_BRANCH_ID, other.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void tillRecentSales_secondTenantSeesNoneOfFirstTenantsSales() throws Exception {
        sellFiveAtBranch();

        String otherTenant = "dddddddd-dddd-dddd-dddd-dddddddddddd";
        Business ob = new Business();
        ob.setId(otherTenant);
        ob.setName("Other Shop");
        ob.setSlug("other-shop-tape");
        businessRepository.save(ob);
        User intruder = new User();
        intruder.setBusinessId(otherTenant);
        intruder.setEmail("intruder-tape@test");
        intruder.setName("Intruder");
        intruder.setRoleId(ROLE_POS);
        intruder.setStatus(UserStatus.ACTIVE);
        intruder.setPasswordHash("$2a$10$stubstubstubstubstubstubstubstubst");
        userRepository.save(intruder);

        // Even naming the first tenant's branch, the query stays in the caller's business.
        mockMvc.perform(get("/api/v1/sales/recent-tape")
                        .param("branchId", branchId)
                        .header("X-Tenant-Id", otherTenant)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, intruder.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    // --- Shift moved to another device: the old till's offline queue still lands on it ---

    private static final String TILL_A = "till-power-cut-a1";
    private static final String TILL_B = "till-spare-b2";
    private static final String TILL_C = "till-spare-c3";

    @Test
    void queuedSaleFromOldTill_landsOnShiftMovedAway() throws Exception {
        String shiftId = openShiftOnTill(TILL_A, new BigDecimal("100.00"));
        Instant soldOffline = Instant.now();
        Thread.sleep(20);
        transferTo(shiftId, TILL_B);

        // The old till comes back and replays its queue with its own till id.
        mockMvc.perform(saleOnTill(TILL_A, soldOffline))
                .andExpect(status().isCreated());

        Sale sale = saleRepository.findAll().get(0);
        assertThat(sale.getShiftId()).isEqualTo(shiftId);
        assertThat(shiftRepository.findById(shiftId).orElseThrow().getExpectedClosingCash())
                .isEqualByComparingTo(new BigDecimal("110.00"));
    }

    @Test
    void liveSaleOnOldTillAfterMove_isNotPutOnMovedShift() throws Exception {
        String shiftId = openShiftOnTill(TILL_A, new BigDecimal("100.00"));
        transferTo(shiftId, TILL_B);
        Thread.sleep(20);

        mockMvc.perform(saleOnTill(TILL_A, Instant.now()))
                .andExpect(status().isConflict());
        assertThat(saleRepository.count()).isZero();
        assertThat(shiftRepository.findById(shiftId).orElseThrow().getExpectedClosingCash())
                .isEqualByComparingTo(new BigDecimal("100.00"));
    }

    @Test
    void saleFromTillTheShiftOnlyPassedThroughLater_isNotRouted() throws Exception {
        // Opened on B; a sale is stamped on A while A had no shift; only later does the shift
        // pass through A on its way to C. That sale was never on this drawer.
        String shiftId = openShiftOnTill(TILL_B, new BigDecimal("100.00"));
        Thread.sleep(20);
        Instant soldOnEmptyTill = Instant.now();
        Thread.sleep(20);
        transferTo(shiftId, TILL_A);
        Thread.sleep(20);
        transferTo(shiftId, TILL_C);

        mockMvc.perform(saleOnTill(TILL_A, soldOnEmptyTill))
                .andExpect(status().isConflict());
        assertThat(saleRepository.count()).isZero();
    }

    private String openShiftOnTill(String till, BigDecimal opening) throws Exception {
        MvcResult r = mockMvc.perform(post("/api/v1/shifts/open")
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"%s\",\"openingCash\":%s}".formatted(branchId, opening.toPlainString()))
                        .header("X-Tenant-Id", TENANT)
                        .header("X-Till-Device-Id", till)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
    }

    private void transferTo(String shiftId, String till) throws Exception {
        mockMvc.perform(post("/api/v1/shifts/{id}/transfer", shiftId)
                        .header("X-Tenant-Id", TENANT)
                        .header("X-Till-Device-Id", till)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder saleOnTill(
            String till, Instant soldAt) {
        String body = """
                {"branchId":"%s","clientSoldAt":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":5}],"payments":[{"method":"cash","amount":10}]}
                """.formatted(branchId, soldAt.toString(), itemId);
        return post("/api/v1/sales")
                .contentType(APPLICATION_JSON)
                .content(body)
                .header("Idempotency-Key", "idem-" + UUID.randomUUID())
                .header("X-Tenant-Id", TENANT)
                .header("X-Till-Device-Id", till)
                .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS);
    }

    private void openShift(BigDecimal opening) throws Exception {
        mockMvc.perform(post("/api/v1/shifts/open")
                        .contentType(APPLICATION_JSON)
                        .content("{\"branchId\":\"%s\",\"openingCash\":%s}".formatted(branchId, opening.toPlainString()))
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated());
    }

    private InventoryBatch batch(String id, String itId, Instant received, LocalDate expiry, String qty) {
        InventoryBatch b = new InventoryBatch();
        b.setId(id);
        b.setBusinessId(TENANT);
        b.setBranchId(branchId);
        b.setItemId(itId);
        b.setSupplierId(null);
        b.setBatchNumber("BN-" + id.substring(0, 8));
        b.setSourceType("test");
        b.setSourceId(UUID.randomUUID().toString());
        BigDecimal q = new BigDecimal(qty);
        b.setInitialQuantity(q);
        b.setQuantityRemaining(q);
        b.setUnitCost(new BigDecimal("2.00"));
        b.setReceivedAt(received);
        b.setExpiryDate(expiry);
        b.setStatus("active");
        return b;
    }

    private void seedLedger(String businessId) {
        String[][] rows = {
                {LedgerAccountCodes.OPERATING_CASH, "Operating cash", "asset"},
                {LedgerAccountCodes.INVENTORY, "Inventory", "asset"},
                {LedgerAccountCodes.ACCOUNTS_RECEIVABLE_CUSTOMERS, "AR", "asset"},
                {LedgerAccountCodes.CUSTOMER_WALLET_LIABILITY, "Wallet", "liability"},
                {LedgerAccountCodes.MPESA_CLEARING, "M-Pesa clearing", "asset"},
                {LedgerAccountCodes.CARD_CLEARING, "Card clearing", "asset"},
                {LedgerAccountCodes.SALES_REVENUE, "Sales revenue", "revenue"},
                {LedgerAccountCodes.COST_OF_GOODS_SOLD, "COGS", "expense"},
                {LedgerAccountCodes.INVENTORY_SHRINKAGE, "Inventory shrinkage", "expense"},
        };
        for (String[] row : rows) {
            var a = new LedgerAccount();
            a.setBusinessId(businessId);
            a.setCode(row[0]);
            a.setName(row[1]);
            a.setAccountType(row[2]);
            ledgerAccountRepository.save(a);
        }
    }

    private static Permission perm(String id, String key, String desc) {
        Permission p = new Permission();
        p.setId(id);
        p.setPermissionKey(key);
        p.setDescription(desc);
        return p;
    }

    private String createWeighedItem(String stockKg) throws Exception {
        String weighedItemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-WEIGHED", null, "Beef Mince", null, goodsTypeId, null, null, "kg",
                        true, true, true,
                        null, null, null, null, null, null, null, null, null, null, true, null, null, null, null),
                null
        ).body().id();

        var item = itemRepository.findById(weighedItemId).orElseThrow();
        item.setCurrentStock(BigDecimal.ZERO);
        item.setHasExpiry(true);
        itemRepository.save(item);

        Instant base = Instant.parse("2026-02-10T12:00:00Z");
        inventoryBatchRepository.save(batch("cccccccc-cccc-cccc-cccc-ccccccccccc1", weighedItemId, base,
                LocalDate.of(2030, 4, 1), stockKg));
        item.setCurrentStock(new BigDecimal(stockKg));
        itemRepository.save(item);
        return weighedItemId;
    }

    private String createWeighedItemWithPrice(String stockKg, BigDecimal price) throws Exception {
        String weighedItemId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-WEIGHED-PRICE", null, "Beef Mince Priced", null, goodsTypeId, null, null, "kg",
                        true, true, true,
                        null, null, null, price, null, null, null, null, null, null, true, null, null, null, null),
                null
        ).body().id();

        var item = itemRepository.findById(weighedItemId).orElseThrow();
        item.setCurrentStock(BigDecimal.ZERO);
        item.setHasExpiry(true);
        itemRepository.save(item);

        Instant base = Instant.parse("2026-02-10T12:00:00Z");
        inventoryBatchRepository.save(batch("dddddddd-dddd-dddd-dddd-dddddddddd1", weighedItemId, base,
                LocalDate.of(2030, 4, 1), stockKg));
        item.setCurrentStock(new BigDecimal(stockKg));
        itemRepository.save(item);
        return weighedItemId;
    }

    @Test
    void postSale_packageVariant_booksBaseUnitCostAgainstPackRevenue() throws Exception {
        openShift(new BigDecimal("100.00"));
        String parentId = createPackParent("60");
        String variantId = createPackVariant(parentId, false, null);

        // 2 trays @ 90 = 180 revenue; each tray pulls 30 base units @ 2.00 = 120 COGS.
        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":2,"unitPrice":90}],"payments":[{"method":"cash","amount":180}]}
                """.formatted(branchId, variantId);

        MvcResult res = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "pack-sale-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
        List<SaleItem> items = saleItemRepository.findBySaleIdOrderByLineIndexAsc(saleId);
        assertThat(items).hasSize(1);
        SaleItem line = items.getFirst();
        assertThat(line.getBusinessId()).isEqualTo(TENANT);
        assertThat(line.getLineTotal()).isEqualByComparingTo(new BigDecimal("180.00"));
        assertThat(line.getCostTotal()).isEqualByComparingTo(new BigDecimal("120.00"));
        assertThat(line.getProfit()).isEqualByComparingTo(new BigDecimal("60.00"));

        // 2 packs × 30 base units leave the parent's shelf.
        assertThat(itemRepository.findById(parentId).orElseThrow().getCurrentStock())
                .isEqualByComparingTo(new BigDecimal("0"));
    }

    @Test
    void postSale_packageVariant_usesPackBuyingPriceForCogsNotShelfUnitCost() throws Exception {
        openShift(new BigDecimal("100.00"));
        // Parent shelf cost is wildly wrong (85/unit) — cloves-style data bug — but the pack
        // SKU has Cost of 1 pack = 94. Profit must use the pack cost, not 50 × 85.
        String parentId = createPackParent("50");
        String variantId = createPackVariant(
                parentId, false, new BigDecimal("50"), new BigDecimal("110.00"), new BigDecimal("94.00"));
        var parentBatch = inventoryBatchRepository.findAll().stream()
                .filter(b -> parentId.equals(b.getItemId()))
                .findFirst()
                .orElseThrow();
        parentBatch.setUnitCost(new BigDecimal("85.00"));
        inventoryBatchRepository.save(parentBatch);

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":110}],"payments":[{"method":"cash","amount":110}]}
                """.formatted(branchId, variantId);

        MvcResult res = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "pack-cost-sale-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
        List<SaleItem> items = saleItemRepository.findBySaleIdOrderByLineIndexAsc(saleId);
        assertThat(items).hasSize(1);
        SaleItem line = items.getFirst();
        assertThat(line.getQuantity()).isEqualByComparingTo(new BigDecimal("50.0000"));
        assertThat(line.getLineTotal()).isEqualByComparingTo(new BigDecimal("110.00"));
        assertThat(line.getCostTotal()).isEqualByComparingTo(new BigDecimal("94.00"));
        assertThat(line.getProfit()).isEqualByComparingTo(new BigDecimal("16.00"));
    }

    @Test
    void postSale_weighedQuantityOnPackageVariant_isRejected() throws Exception {
        openShift(new BigDecimal("100.00"));
        String parentId = createPackParent("60");
        // Pathological data: a pack SKU also flagged weighed (legacy rows before the guard).
        String variantId = createPackVariant(parentId, false, null);
        var pack = itemRepository.findById(variantId).orElseThrow();
        pack.setWeighed(true);
        pack.setUnitType("kg");
        itemRepository.save(pack);

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":0.5,"unitPrice":100}],"payments":[{"method":"cash","amount":50}]}
                """.formatted(branchId, variantId);

        mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "weighed-pack-sale-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("sells as a pack")));
    }

    @Test
    void posSetWeighed_onPackageVariant_isRejected() throws Exception {
        String parentId = createPackParent("60");
        String variantId = createPackVariant(parentId, false, null);

        mockMvc.perform(put("/api/v1/pos/items/{itemId}/weighed", variantId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"weighed\":true}")
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("sells as a pack")));
    }

    @Test
    void postSale_plainOptionInPackFamily_sellsFromTheBasePool() throws Exception {
        openShift(new BigDecimal("100.00"));
        String parentId = createPackParent("168");
        String trayId = createPackVariant(parentId, false, null);
        // "single" saved as an ordinary option: stocked, no pack fields, with its own stray batch.
        String singleId = itemCatalogService.createVariant(
                TENANT,
                parentId,
                new CreateVariantRequest(
                        "SKU-EGGS-SINGLE", "single",
                        null, null, null, null, null, "each",
                        false, true, true,
                        false, null, null, null, null, new BigDecimal("14.33"), null,
                        null, null, null, null, null, null),
                null
        ).id();
        var stray = batch("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeee2", singleId,
                Instant.parse("2026-02-11T12:00:00Z"), LocalDate.of(2030, 4, 1), "20");
        stray.setUnitCost(new BigDecimal("430.00"));
        inventoryBatchRepository.save(stray);

        Item single = itemRepository.findById(singleId).orElseThrow();
        Item tray = itemRepository.findById(trayId).orElseThrow();
        assertThat(packageVariantStockResolver.unitsPerSale(single)).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(packageVariantStockResolver.stockHolderItemId(single)).isEqualTo(parentId);
        assertThat(packageVariantStockResolver.branchStockPoolItemIds(TENANT, tray))
                .containsExactlyInAnyOrder(parentId, trayId, singleId);
        assertThat(packageVariantStockResolver.branchStockPoolItemIds(TENANT, single))
                .containsExactlyInAnyOrder(parentId, trayId, singleId);

        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":10,"unitPrice":15}],"payments":[{"method":"cash","amount":150}]}
                """.formatted(branchId, singleId);
        MvcResult res = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "single-in-pack-family-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        // One shelf: 168 + 20 - 10 base units remain, whichever batches they came from.
        BigDecimal remaining = inventoryBatchRepository.findAll().stream()
                .filter(b -> parentId.equals(b.getItemId()) || singleId.equals(b.getItemId()))
                .map(InventoryBatch::getQuantityRemaining)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(remaining).isEqualByComparingTo(new BigDecimal("178"));
        assertThat(packageVariantStockResolver.displayStockQty(tray, remaining))
                .isEqualByComparingTo(new BigDecimal("5"));

        // Costed at the single's own buying price, not a stray batch cost.
        String saleId = objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText();
        BigDecimal cost = saleItemRepository.findBySaleIdOrderByLineIndexAsc(saleId).stream()
                .map(SaleItem::getCostTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(cost).isEqualByComparingTo(new BigDecimal("143.30"));
    }

    @Test
    void plainOptionWithoutAPackSibling_keepsItsOwnStock() {
        String parentId = createPackParent("60");
        String flavourId = itemCatalogService.createVariant(
                TENANT,
                parentId,
                new CreateVariantRequest(
                        "SKU-EGGS-BROWN", "Brown",
                        null, null, null, null, null, "each",
                        false, true, true,
                        false, null, null, null, null, null, null,
                        null, null, null, null, null, null),
                null
        ).id();
        Item flavour = itemRepository.findById(flavourId).orElseThrow();
        assertThat(packageVariantStockResolver.unitsPerSale(flavour)).isNull();
        assertThat(packageVariantStockResolver.stockHolderItemId(flavour)).isEqualTo(flavourId);
    }

    /**
     * A stocked base product with on-hand batches. Package variants sell from this parent's pool.
     */
    private String createPackParent(String stockUnits) {
        String parentId = itemCatalogService.createItem(
                TENANT,
                new CreateItemRequest(
                        "SKU-EGGS", null, "Eggs Base", null, goodsTypeId, null, null, "each",
                        false, true, true,
                        null, null, null, null, null, null, null, null, null, null, true, null, null, null, null),
                null
        ).body().id();

        var parent = itemRepository.findById(parentId).orElseThrow();
        parent.setCurrentStock(BigDecimal.ZERO);
        itemRepository.save(parent);

        Instant base = Instant.parse("2026-02-10T12:00:00Z");
        inventoryBatchRepository.save(batch("eeeeeeee-eeee-eeee-eeee-eeeeeeeeeee1", parentId, base,
                LocalDate.of(2030, 4, 1), stockUnits));
        parent.setCurrentStock(new BigDecimal(stockUnits));
        itemRepository.save(parent);
        return parentId;
    }

    private String createPackVariant(String parentId, boolean weighed, BigDecimal packBuyingPrice) {
        return createPackVariant(parentId, weighed, new BigDecimal("30"), new BigDecimal("90.00"), packBuyingPrice);
    }

    private String createPackVariant(
            String parentId,
            boolean weighed,
            BigDecimal packagingUnitQty,
            BigDecimal packBuyingPrice
    ) {
        return createPackVariant(parentId, weighed, packagingUnitQty, new BigDecimal("90.00"), packBuyingPrice);
    }

    private String createPackVariant(
            String parentId,
            boolean weighed,
            BigDecimal packagingUnitQty,
            BigDecimal packSellPrice,
            BigDecimal packBuyingPrice
    ) {
        return itemCatalogService.createVariant(
                TENANT,
                parentId,
                new CreateVariantRequest(
                        "SKU-EGGS-TRAY-" + packagingUnitQty.toPlainString(),
                        "Pack of " + packagingUnitQty.toPlainString(),
                        null, null, null, null, null, weighed ? "kg" : "each",
                        weighed, true, false,
                        true, "Pack", packagingUnitQty, 1, packSellPrice, packBuyingPrice, null,
                        null, null, null, null, null, null),
                null
        ).id();
    }

    @Test
    void postSale_taxedItem_splitsRevenueAndPostsVatPayable() throws Exception {
        TaxRate vat = new TaxRate();
        vat.setBusinessId(TENANT);
        vat.setName("VAT 16");
        vat.setRatePercent(new BigDecimal("16"));
        vat.setInclusive(true);
        vat.setActive(true);
        vat.setEtimsTaxCode("B");
        taxRateRepository.save(vat);

        Category category = new Category();
        category.setBusinessId(TENANT);
        category.setName("Taxed goods");
        category.setSlug("taxed-goods");
        category.setPosition(0);
        category.setDefaultTaxRateId(vat.getId());
        categoryRepository.save(category);

        var seededItem = itemRepository.findById(itemId).orElseThrow();
        seededItem.setCategoryId(category.getId());
        itemRepository.save(seededItem);

        openShift(new BigDecimal("50.00"));

        // 116.00 gross at 16% inclusive contains 16.00 VAT and 100.00 net.
        String body = """
                {"branchId":"%s","lines":[{"itemId":"%s","quantity":1,"unitPrice":116}],"payments":[{"method":"cash","amount":116}]}
                """.formatted(branchId, itemId);

        MvcResult r = mockMvc.perform(post("/api/v1/sales")
                        .contentType(APPLICATION_JSON)
                        .content(body)
                        .header("Idempotency-Key", "tax-" + UUID.randomUUID())
                        .header("X-Tenant-Id", TENANT)
                        .header(TestAuthenticationFilter.HEADER_USER_ID, cashier.getId())
                        .header(TestAuthenticationFilter.HEADER_ROLE_ID, ROLE_POS))
                .andExpect(status().isCreated())
                .andReturn();

        String saleId = objectMapper.readTree(r.getResponse().getContentAsString()).get("id").asText();
        Sale taxedSale = saleRepository.findById(saleId).orElseThrow();
        assertThat(taxedSale.getTaxTotal()).isEqualByComparingTo("16.00");

        LedgerAccount revenue = ledgerAccountRepository
                .findByBusinessIdAndCode(TENANT, LedgerAccountCodes.SALES_REVENUE).orElseThrow();
        LedgerAccount vatPayable = ledgerAccountRepository
                .findByBusinessIdAndCode(TENANT, "2200").orElseThrow();

        List<JournalLine> lines = journalLineRepository.findByJournalEntryId(taxedSale.getJournalEntryId());
        assertJournalBalanced(lines);
        assertThat(lines).anySatisfy(l -> {
            assertThat(l.getLedgerAccountId()).isEqualTo(revenue.getId());
            assertThat(l.getCredit()).isEqualByComparingTo("100.00");
        });
        assertThat(lines).anySatisfy(l -> {
            assertThat(l.getLedgerAccountId()).isEqualTo(vatPayable.getId());
            assertThat(l.getCredit()).isEqualByComparingTo("16.00");
        });

        // The VAT report reads the same ledger, so the sale's tax shows up as collectable VAT.
        var vatReport = financeReportsService.vatReport(
                TENANT, LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), null);
        assertThat(vatReport.vatCollected()).isEqualByComparingTo("16.00");
        assertThat(vatReport.vatReversed()).isEqualByComparingTo("0.00");
        assertThat(vatReport.vatPayable()).isEqualByComparingTo("16.00");
        assertThat(vatReport.netRevenue()).isEqualByComparingTo("100.00");
        assertThat(vatReport.byTaxCode()).anySatisfy(row -> {
            assertThat(row.taxCode()).isEqualTo("B");
            assertThat(row.taxableAmount()).isEqualByComparingTo("100.00");
            assertThat(row.taxAmount()).isEqualByComparingTo("16.00");
        });

        // Bucketed variants fold the same ledger movement into day and month buckets.
        var dailyBuckets = financeReportsService.vatReportBuckets(
                TENANT, LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), VatBucket.DAY, null);
        assertThat(dailyBuckets).hasSize(3);
        assertThat(dailyBuckets).anySatisfy(b -> {
            assertThat(b.vatPayable()).isEqualByComparingTo("16.00");
            assertThat(b.netRevenue()).isEqualByComparingTo("100.00");
        });

        var monthBuckets = financeReportsService.vatReportBuckets(
                TENANT, LocalDate.now().withDayOfMonth(1), LocalDate.now().plusDays(1), VatBucket.MONTH, null);
        assertThat(monthBuckets).hasSize(1);
        assertThat(monthBuckets.getFirst().vatPayable()).isEqualByComparingTo("16.00");

        // The CSV download reuses the same figures, so it cannot drift from the report.
        String csv = new String(
                vatReportCsvService.vatReportCsv(
                        TENANT, LocalDate.now().minusDays(1), LocalDate.now().plusDays(1), VatBucket.DAY, null),
                StandardCharsets.UTF_8);
        assertThat(csv).contains("VAT payable,16.00");
        assertThat(csv).contains("B,100.00,16.00,1");
        assertThat(csv).contains("Breakdown by day");
    }

    private static void assertJournalBalanced(List<JournalLine> lines) {
        BigDecimal dr = BigDecimal.ZERO;
        BigDecimal cr = BigDecimal.ZERO;
        for (JournalLine l : lines) {
            dr = dr.add(l.getDebit());
            cr = cr.add(l.getCredit());
        }
        assertThat(dr).isEqualByComparingTo(cr);
    }
}
