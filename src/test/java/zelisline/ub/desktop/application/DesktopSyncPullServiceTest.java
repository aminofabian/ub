package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.CategoryRepository;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.catalog.repository.ItemTypeRepository;
import zelisline.ub.desktop.api.dto.InventoryMovementSyncSnapshot;
import zelisline.ub.desktop.api.dto.CloudCustomerSyncSnapshot;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.desktop.api.dto.CloudSalesSnapshot;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.pricing.repository.TaxRateRepository;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.tenancy.repository.BusinessRepository;

/**
 * Cloud → desktop "down" sync: sales made in the web portal / other tills are
 * mirrored into the local database, idempotently (by sale id) and without
 * tripping the local NOT NULL / unique constraints (receipt numbers, shift and
 * user FKs).
 */
class DesktopSyncPullServiceTest {

    private static final String LOCAL_BUSINESS = "local-biz";
    private static final String CLOUD_ORIGIN = "https://shop.example.com";
    private static final String STAFF_ID = "staff-1";
    private static final String BRANCH_ID = "branch-1";

    private final BusinessRepository businessRepository = mock(BusinessRepository.class);
    private final BranchRepository branchRepository = mock(BranchRepository.class);
    private final CategoryRepository categoryRepository = mock(CategoryRepository.class);
    private final ItemRepository itemRepository = mock(ItemRepository.class);
    private final ItemTypeRepository itemTypeRepository = mock(ItemTypeRepository.class);
    private final TaxRateRepository taxRateRepository = mock(TaxRateRepository.class);
    private final DesktopStaffSyncService staffSyncService = mock(DesktopStaffSyncService.class);
    private final DesktopMediaSyncService mediaSyncService = mock(DesktopMediaSyncService.class);
    private final CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);
    private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
    private final DesktopSyncProgressService syncProgress = mock(DesktopSyncProgressService.class);
    private final SaleRepository saleRepository = mock(SaleRepository.class);
    private final SaleItemRepository saleItemRepository = mock(SaleItemRepository.class);
    private final SalePaymentRepository salePaymentRepository = mock(SalePaymentRepository.class);
    private final ShiftRepository shiftRepository = mock(ShiftRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final CustomerRepository customerRepository = mock(CustomerRepository.class);
    private final CustomerPhoneRepository customerPhoneRepository = mock(CustomerPhoneRepository.class);
    private final CreditAccountRepository creditAccountRepository = mock(CreditAccountRepository.class);
    private final SupplierRepository supplierRepository = mock(SupplierRepository.class);
    private final SupplierContactRepository supplierContactRepository = mock(SupplierContactRepository.class);
    private final zelisline.ub.purchasing.repository.RawPurchaseSessionRepository rawPurchaseSessionRepository =
        mock(zelisline.ub.purchasing.repository.RawPurchaseSessionRepository.class);
    private final zelisline.ub.purchasing.repository.RawPurchaseLineRepository rawPurchaseLineRepository =
        mock(zelisline.ub.purchasing.repository.RawPurchaseLineRepository.class);
    private final zelisline.ub.purchasing.repository.SupplierInvoiceRepository supplierInvoiceRepository =
        mock(zelisline.ub.purchasing.repository.SupplierInvoiceRepository.class);
    private final zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository supplierInvoiceLineRepository =
        mock(zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository.class);
    private final zelisline.ub.storefront.repository.WebOrderRepository webOrderRepository =
        mock(zelisline.ub.storefront.repository.WebOrderRepository.class);
    private final zelisline.ub.storefront.repository.WebOrderLineRepository webOrderLineRepository =
        mock(zelisline.ub.storefront.repository.WebOrderLineRepository.class);
    private final zelisline.ub.purchasing.repository.StockMovementRepository stockMovementRepository =
        mock(zelisline.ub.purchasing.repository.StockMovementRepository.class);
    private final DesktopStockCursor stockCursor = mock(DesktopStockCursor.class);
    private final zelisline.ub.wholesale.repository.SalesOrderRepository salesOrderRepository =
        mock(zelisline.ub.wholesale.repository.SalesOrderRepository.class);
    private final zelisline.ub.wholesale.repository.SalesOrderLineRepository salesOrderLineRepository =
        mock(zelisline.ub.wholesale.repository.SalesOrderLineRepository.class);
    private final DesktopTradeCursor tradeCursor = mock(DesktopTradeCursor.class);
    private final zelisline.ub.tenancy.application.FeatureFlagService featureFlagService =
        mock(zelisline.ub.tenancy.application.FeatureFlagService.class);
    private final zelisline.ub.wholesale.repository.TradeAccountRepository tradeAccountRepository =
        mock(zelisline.ub.wholesale.repository.TradeAccountRepository.class);
    private final zelisline.ub.wholesale.repository.SalesInvoiceRepository salesInvoiceRepository =
        mock(zelisline.ub.wholesale.repository.SalesInvoiceRepository.class);
    private final zelisline.ub.wholesale.repository.SalesReceiptRepository salesReceiptRepository =
        mock(zelisline.ub.wholesale.repository.SalesReceiptRepository.class);
    private final zelisline.ub.wholesale.repository.SalesCreditNoteRepository salesCreditNoteRepository =
        mock(zelisline.ub.wholesale.repository.SalesCreditNoteRepository.class);

    private final RestClient.Builder restClientBuilder = RestClient.builder();
    private final ObjectMapper objectMapper = new ObjectMapper()
        .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
    private MockRestServiceServer server;

    private DesktopSyncPullService service;

    @BeforeEach
    void setUp() {
        // The service wraps its writes in a TransactionTemplate; run the callback
        // inline so the mocked repos see the inserts.
        when(transactionTemplate.execute(org.mockito.ArgumentMatchers.any(TransactionCallback.class))).thenAnswer(inv ->
            inv.getArgument(0, TransactionCallback.class)
                .doInTransaction(mock(TransactionStatus.class)));

        when(cloudSyncSession.load()).thenReturn(Optional.of(new CloudSyncSession.Session(
            CLOUD_ORIGIN, "cloud-biz", "access-token", "refresh-token",
            "owner-id", List.of(STAFF_ID), null, null, null, null, null)));
        when(userRepository.findIdsByBusinessIdAndDeletedAtIsNull(LOCAL_BUSINESS))
            .thenReturn(List.of(STAFF_ID));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(STAFF_ID, LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(User.class)));
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull(BRANCH_ID, LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(Branch.class)));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(Item.class)));
        when(customerRepository.findByIdAndBusinessIdAndDeletedAtIsNull("customer-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(Customer.class)));
        when(mediaSyncService.restoreLocalBrandingUrls(any())).thenAnswer(inv -> inv.getArgument(0));
        when(mediaSyncService.collectPendingBranding(any())).thenReturn(List.of());
        when(mediaSyncService.upsertMetadata(any(), any())).thenReturn(List.of());

        service = new DesktopSyncPullService(
            businessRepository, branchRepository, categoryRepository, itemRepository,
            itemTypeRepository, taxRateRepository, staffSyncService, mediaSyncService,
            cloudSyncSession, transactionTemplate, syncProgress, saleRepository,
            saleItemRepository, salePaymentRepository, shiftRepository, userRepository,
            supplierRepository, supplierContactRepository, customerRepository,
            customerPhoneRepository, creditAccountRepository, rawPurchaseSessionRepository,
            rawPurchaseLineRepository, supplierInvoiceRepository, supplierInvoiceLineRepository,
            webOrderRepository, webOrderLineRepository, restClientBuilder,
            stockMovementRepository, stockCursor, salesOrderRepository, salesOrderLineRepository,
            tradeCursor, featureFlagService, tradeAccountRepository, salesInvoiceRepository,
            salesReceiptRepository, salesCreditNoteRepository);
        ReflectionTestUtils.setField(service, "desktopBusinessId", LOCAL_BUSINESS);

        server = MockRestServiceServer.bindTo(restClientBuilder).build();
    }

    private static CloudSalesSnapshot.CloudSaleData cloudSale(String id, long receiptNo) {
        return new CloudSalesSnapshot.CloudSaleData(
            id,
            BRANCH_ID,
            "cloud-shift-1",
            Instant.parse("2026-08-20T08:00:00Z"),
            "completed",
            "idem-" + id,
            new BigDecimal("1500.00"),
            new BigDecimal("206.90"),
            new BigDecimal("1500.00"),
            STAFF_ID,
            "customer-1",
            Instant.parse("2026-08-20T10:00:00Z"),
            null,
            null,
            BigDecimal.ZERO,
            receiptNo,
            List.of(new CloudSalesSnapshot.CloudSaleItemData(
                "line-1", 0, "ITEM", "Tusker 500ml", null, "item-1",
                new BigDecimal("1"), new BigDecimal("1500.00"), new BigDecimal("1500.00"),
                new BigDecimal("1200.00"), new BigDecimal("1200.00"), new BigDecimal("300.00"),
                null, null, null, null,
                "B", new BigDecimal("16.000"), new BigDecimal("206.90"))),
            List.of(new CloudSalesSnapshot.CloudSalePaymentData(
                "pay-1", "CASH", new BigDecimal("1500.00"), null, 0)),
            null
        );
    }

    private void expectSalesRequest(String since, String json) {
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/sales?since=" + since))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private String snapshotJson(List<CloudSalesSnapshot.CloudSaleData> sales) throws Exception {
        return objectMapper.writeValueAsString(new CloudSalesSnapshot(sales, null));
    }

    @Test
    void mergeBusinessSettingsKeepsLocalDesktopNodeAndAdoptsCloudSettings() throws Exception {
        String local = "{\"theme\":\"dark\",\"desktop\":{\"licenseKey\":\"tok-1\"}}";
        String cloud = "{\"theme\":\"light\",\"onboarding\":{\"done\":true}}";

        String merged = DesktopSyncPullService.mergeBusinessSettings(local, cloud);

        ObjectNode root = (ObjectNode) new ObjectMapper().readTree(merged);
        assertEquals("light", root.path("theme").asText(), "cloud settings win outside the desktop node");
        assertTrue(root.path("onboarding").path("done").asBoolean());
        assertEquals("tok-1", root.path("desktop").path("licenseKey").asText(),
            "the local desktop node (license key) must survive a master-data pull");
    }

    @Test
    void storeCloudPlanStampsTierStatusAndExpiryIntoDesktopNode() throws Exception {
        Instant ends = Instant.parse("2027-01-15T00:00:00Z");
        String merged = DesktopSyncPullService.storeCloudPlan(
            "{\"theme\":\"dark\"}", "Enterprise", "ACTIVE", ends);

        ObjectNode root = (ObjectNode) new ObjectMapper().readTree(merged);
        assertEquals("enterprise", root.path("desktop").path("cloudPlanTier").asText());
        assertEquals("ACTIVE", root.path("desktop").path("cloudPlanStatus").asText());
        assertEquals("2027-01-15T00:00:00Z", root.path("desktop").path("cloudPlanExpiresAt").asText());
        assertEquals("dark", root.path("theme").asText());
    }

    @Test
    void storeCloudPrimaryDomainRoundTripsAndClears() {
        String stored = DesktopSyncPullService.storeCloudPrimaryDomain(
            "{\"theme\":\"dark\",\"desktop\":{\"licenseKey\":\"k\"}}", " MamaShop.co.ke ");
        assertEquals("mamashop.co.ke", DesktopSyncPullService.readCloudPrimaryDomain(stored));
        assertTrue(stored.contains("\"licenseKey\":\"k\""));
        assertTrue(stored.contains("\"theme\":\"dark\""));

        // Domain removed on the cloud (or an older cloud): the stale one must go.
        String cleared = DesktopSyncPullService.storeCloudPrimaryDomain(stored, null);
        assertNull(DesktopSyncPullService.readCloudPrimaryDomain(cleared));
        assertTrue(cleared.contains("\"licenseKey\":\"k\""));

        assertNull(DesktopSyncPullService.readCloudPrimaryDomain(null));
        assertNull(DesktopSyncPullService.readCloudPrimaryDomain("not json"));
    }

    @Test
    void mirrorsCloudSalesIntoLocalDatabase() throws Exception {
        String json = snapshotJson(List.of(cloudSale("sale-1", 1L)));
        expectSalesRequest("1970-01-01T00:00:00Z", json);

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(1, inserted);

        // The sale is stamped synced so it is never pushed back up, and its tax
        // breakdown rides the feed so cloud-originated sales carry VAT on the till.
        verify(saleRepository).save(org.mockito.ArgumentMatchers.argThat(sale ->
            "sale-1".equals(sale.getId())
                && sale.getCloudSyncedAt() != null
                && sale.getTaxTotal() != null
                && sale.getTaxTotal().compareTo(new BigDecimal("206.90")) == 0));
        verify(saleItemRepository).save(org.mockito.ArgumentMatchers.argThat(item ->
            "B".equals(item.getTaxCode())
                && item.getTaxAmount() != null
                && item.getTaxAmount().compareTo(new BigDecimal("206.90")) == 0));
        verify(salePaymentRepository).save(any());

        // The placeholder shift is closed AND stamped synced so the push side
        // never uploads it (its zero cash figures must not reach the cloud).
        verify(shiftRepository).save(org.mockito.ArgumentMatchers.argThat(shift ->
            "cloud-shift-1".equals(shift.getId())
                && shift.getStatus() != null
                && shift.getCloudSyncedAt() != null
                && STAFF_ID.equals(shift.getOpenedBy())
                && "cloud:shared".equals(shift.getTillDeviceKey())));
        // Both markers are put in step with the rows' own last write, so the
        // push side never sees a pulled sale or placeholder as changed here.
        verify(saleRepository).alignUploadMarker("sale-1");
        verify(shiftRepository).alignUploadMarker("cloud-shift-1");

        // The cursor advances to the newest sale seen and is persisted.
        verify(cloudSyncSession).persistLastSalesPullAt(
            any(), org.mockito.ArgumentMatchers.eq(Instant.parse("2026-08-20T10:00:00Z")));
    }

    @Test
    void skipsSalesAlreadyPresentLocallyButStillAdvancesCursor() throws Exception {
        when(saleRepository.findByIdAndBusinessId("sale-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(Sale.class)));
        String json = snapshotJson(List.of(cloudSale("sale-1", 1L)));
        expectSalesRequest("1970-01-01T00:00:00Z", json);

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(0, inserted);
        verify(saleRepository, never()).save(any());
        verify(cloudSyncSession).persistLastSalesPullAt(
            any(), org.mockito.ArgumentMatchers.eq(Instant.parse("2026-08-20T10:00:00Z")));
    }

    @Test
    void collidingReceiptNumberLeavesReceiptBlankInsteadOfFailingTheBatch() throws Exception {
        // The till already sold receipt 1 locally; the cloud independently
        // allocated 1 too. The unique key (business_id, receipt_no) would roll
        // back the whole pull — the sale must still be mirrored, receipt-less.
        when(saleRepository.existsByBusinessIdAndReceiptNo(LOCAL_BUSINESS, 1L))
            .thenReturn(true);
        String json = snapshotJson(List.of(cloudSale("sale-1", 1L)));
        expectSalesRequest("1970-01-01T00:00:00Z", json);

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(1, inserted);
        verify(saleRepository).save(org.mockito.ArgumentMatchers.argThat(sale ->
            "sale-1".equals(sale.getId()) && sale.getReceiptNo() == null));
    }

    @Test
    void unknownCloudCashierFallsBackToAnyLocalUser() throws Exception {
        // staff-1 isn't mirrored locally yet (new hire after the last master
        // pull): the sale is attributed to another local user instead of
        // tripping the sold_by FK.
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull(STAFF_ID, LOCAL_BUSINESS))
            .thenReturn(Optional.empty());
        String json = snapshotJson(List.of(cloudSale("sale-1", 1L)));
        expectSalesRequest("1970-01-01T00:00:00Z", json);

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(1, inserted);
        verify(saleRepository).save(org.mockito.ArgumentMatchers.argThat(sale ->
            STAFF_ID.equals(sale.getSoldBy())));
    }

    @Test
    void saleAtUnsyncedBranchFailsThePageWhenMasterDataCouldNotBeRefreshed() throws Exception {
        // The refresh fails, so the till cannot tell "branch not synced yet"
        // from "branch gone": keep the cursor so the sale is retried, not lost.
        CloudSalesSnapshot.CloudSaleData gone = cloudSale("sale-1", 1L, "branch-gone",
            Instant.parse("2026-08-20T10:00:00Z"), List.of(line("line-1", 0, "item-1")));
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(List.of(gone)));
        expectMasterDataFailure();

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
            () -> service.pullCloudSales());

        server.verify();
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(cloudSyncSession, never()).persistLastSalesPullAt(any(), any());
    }

    @Test
    void saleAtUnsyncedBranchIsSkippedWhenMasterDataLoadedAfterThePageAndLaterSalesStillInsert() throws Exception {
        // A load that finished after the page was fetched still lacks the
        // branch: it is gone online. (Stands in for the refresh succeeding.)
        org.springframework.test.util.ReflectionTestUtils.setField(
            service, "lastMasterDataOkStartedAt", Instant.now().plusSeconds(60));
        CloudSalesSnapshot.CloudSaleData gone = cloudSale("sale-1", 1L, "branch-gone",
            Instant.parse("2026-08-20T10:00:00Z"), List.of(line("line-1", 0, "item-1")));
        CloudSalesSnapshot.CloudSaleData ok = cloudSale("sale-2", 2L, BRANCH_ID,
            Instant.parse("2026-08-20T11:00:00Z"), List.of(line("line-2", 0, "item-1")));
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(List.of(gone, ok)));
        expectMasterDataFailure(); // the forced refresh for a missing branch

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(1, inserted);
        verify(saleRepository, never()).save(argThat(sale -> "sale-1".equals(sale.getId())));
        verify(saleRepository).save(argThat(sale -> "sale-2".equals(sale.getId())));
        verify(cloudSyncSession).persistLastSalesPullAt(
            any(), org.mockito.ArgumentMatchers.eq(Instant.parse("2026-08-20T11:00:00Z")));
    }

    // ── Lines, repair and master refresh ──────────────────────────────────

    private static CloudSalesSnapshot.CloudSaleItemData line(String id, int index, String itemId) {
        return new CloudSalesSnapshot.CloudSaleItemData(
            id, index, "ITEM", "Line " + id, "Product " + id, itemId,
            new BigDecimal("1"), new BigDecimal("500.00"), new BigDecimal("500.00"),
            null, null, null, null, null, null, null, null, null, BigDecimal.ZERO);
    }

    private static CloudSalesSnapshot.CloudSaleData cloudSale(
            String id, long receiptNo, String branchId, Instant soldAt,
            List<CloudSalesSnapshot.CloudSaleItemData> items) {
        return new CloudSalesSnapshot.CloudSaleData(
            id, branchId, "cloud-shift-1", Instant.parse("2026-08-20T08:00:00Z"),
            "completed", "idem-" + id, new BigDecimal("1000.00"), BigDecimal.ZERO,
            new BigDecimal("1000.00"), STAFF_ID, null, soldAt, null, null,
            BigDecimal.ZERO, receiptNo, items, List.of(), null);
    }

    private void expectMasterDataFailure() {
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/master-data"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withServerError());
    }

    private static zelisline.ub.sales.domain.SaleItem saleItem(String id) {
        zelisline.ub.sales.domain.SaleItem item = new zelisline.ub.sales.domain.SaleItem();
        item.setId(id);
        return item;
    }

    @Test
    void lineWithUnknownItemIsKeptWithoutProductLink() throws Exception {
        CloudSalesSnapshot.CloudSaleData sale = cloudSale("sale-1", 1L, BRANCH_ID,
            Instant.parse("2026-08-20T10:00:00Z"),
            List.of(line("line-known", 0, "item-1"), line("line-unknown", 1, "item-new")));
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(List.of(sale)));
        expectMasterDataFailure();

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(1, inserted);
        verify(saleItemRepository).save(argThat(item ->
            "line-unknown".equals(item.getId())
                && item.getItemId() == null
                && "Product line-unknown".equals(item.getDisplayName())
                && new BigDecimal("500.00").compareTo(item.getLineTotal()) == 0));
        verify(saleItemRepository).save(argThat(item ->
            "line-known".equals(item.getId()) && "item-1".equals(item.getItemId())));
    }

    @Test
    void masterRefreshForMissingItemsIsRateLimited() throws Exception {
        String json = snapshotJson(List.of(cloudSale("sale-1", 1L, BRANCH_ID,
            Instant.parse("2026-08-20T10:00:00Z"), List.of(line("line-1", 0, "item-new")))));
        expectSalesRequest("1970-01-01T00:00:00Z", json);
        expectMasterDataFailure();
        // Second pull straight after: no second master-data request.
        expectSalesRequest("1970-01-01T00:00:00Z", json);

        service.pullCloudSales();
        service.pullCloudSales();

        server.verify();
    }

    @Test
    void aSyncedSaleStoredHoursOffTakesTheOnlineShopsTime() throws Exception {
        Instant cloudTime = Instant.parse("2026-08-20T10:00:00Z");
        Sale existing = new Sale();
        existing.setId("sale-1");
        existing.setBusinessId(LOCAL_BUSINESS);
        existing.setCloudSyncedAt(Instant.parse("2026-08-20T10:05:00Z"));
        existing.setSoldAt(cloudTime.plusSeconds(11 * 3600)); // a Pacific PC moved to Nairobi
        when(saleRepository.findByIdAndBusinessId("sale-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(existing));
        zelisline.ub.sales.domain.SaleItem linked = saleItem("line-1");
        linked.setItemId("item-1");
        when(saleItemRepository.findBySaleIdOrderByLineIndexAsc("sale-1"))
            .thenReturn(List.of(linked));
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(List.of(cloudSale("sale-1", 1L, BRANCH_ID,
            cloudTime, List.of(line("line-1", 0, "item-1"))))));

        int inserted = service.pullCloudSales();

        assertEquals(0, inserted); // a corrected time is not a new sale (no chime)
        assertEquals(cloudTime, existing.getSoldAt());
        verify(saleRepository).save(existing);
        verify(saleRepository).alignUploadMarker("sale-1");
    }

    @Test
    void mirroredSaleMissingALineGetsItOnRePull() throws Exception {
        Sale existing = new Sale();
        existing.setId("sale-1");
        existing.setBusinessId(LOCAL_BUSINESS);
        existing.setCloudSyncedAt(Instant.parse("2026-08-20T10:05:00Z"));
        existing.setSoldAt(Instant.parse("2026-08-20T10:00:00Z"));
        when(saleRepository.findByIdAndBusinessId("sale-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(existing));
        zelisline.ub.sales.domain.SaleItem linked = saleItem("line-1");
        linked.setItemId("item-1");
        when(saleItemRepository.findBySaleIdOrderByLineIndexAsc("sale-1"))
            .thenReturn(List.of(linked));
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(List.of(cloudSale("sale-1", 1L, BRANCH_ID,
            Instant.parse("2026-08-20T10:00:00Z"),
            List.of(line("line-1", 0, "item-1"), line("line-2", 1, "item-1"))))));

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(0, inserted, "an existing sale is not counted as new");
        verify(saleItemRepository).save(argThat(item ->
            "line-2".equals(item.getId()) && "sale-1".equals(item.getSaleId())
                && LOCAL_BUSINESS.equals(item.getBusinessId())));
        verify(saleItemRepository, never()).save(argThat(item -> "line-1".equals(item.getId())));
        verify(saleRepository, never()).save(any());
    }

    @Test
    void lineSavedWithoutItsProductIsRelinkedOnceTheProductArrives() throws Exception {
        Sale existing = new Sale();
        existing.setId("sale-1");
        existing.setBusinessId(LOCAL_BUSINESS);
        existing.setCloudSyncedAt(Instant.parse("2026-08-20T10:05:00Z"));
        existing.setSoldAt(Instant.parse("2026-08-20T10:00:00Z"));
        when(saleRepository.findByIdAndBusinessId("sale-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(existing));
        zelisline.ub.sales.domain.SaleItem unlinked = saleItem("line-1"); // itemId null
        when(saleItemRepository.findBySaleIdOrderByLineIndexAsc("sale-1"))
            .thenReturn(List.of(unlinked));
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(List.of(cloudSale("sale-1", 1L, BRANCH_ID,
            Instant.parse("2026-08-20T10:00:00Z"), List.of(line("line-1", 0, "item-1"))))));

        service.pullCloudSales();

        server.verify();
        verify(saleItemRepository).save(argThat(item ->
            "line-1".equals(item.getId()) && "item-1".equals(item.getItemId())));
    }

    @Test
    void tillsOwnSaleIsNotTouchedOnRePull() throws Exception {
        Sale own = new Sale();
        own.setId("sale-1");
        own.setBusinessId(LOCAL_BUSINESS);
        own.setCloudSyncedAt(null);
        when(saleRepository.findByIdAndBusinessId("sale-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(own));
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(List.of(cloudSale("sale-1", 1L, BRANCH_ID,
            Instant.parse("2026-08-20T10:00:00Z"),
            List.of(line("line-1", 0, "item-1"), line("line-2", 1, "item-1"))))));

        service.pullCloudSales();

        server.verify();
        verify(saleItemRepository, never()).findBySaleIdOrderByLineIndexAsc(anyString());
        verify(saleItemRepository, never()).save(any());
        verify(saleRepository, never()).save(any());
    }

    private void stubSavedSalesCursor(Instant saved) {
        when(cloudSyncSession.load()).thenReturn(Optional.of(new CloudSyncSession.Session(
            CLOUD_ORIGIN, "cloud-biz", "access-token", "refresh-token",
            "owner-id", List.of(STAFF_ID), saved, null, null, null, null)));
    }

    private void expectSalesSince(java.util.function.Consumer<Instant> check, String json) {
        server.expect(request -> {
                String path = request.getURI().getPath();
                assertEquals("/api/v1/desktop/sync/sales", path);
            })
            .andExpect(request -> check.accept(Instant.parse(
                org.springframework.web.util.UriComponentsBuilder.fromUri(request.getURI())
                    .build().getQueryParams().getFirst("since"))))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    @Test
    void repairRePullsTheLastThreeDaysButNeverMovesTheCursorBack() throws Exception {
        Instant saved = Instant.now().minus(java.time.Duration.ofHours(1));
        stubSavedSalesCursor(saved);
        Instant soldTwoDaysAgo = Instant.now().minus(java.time.Duration.ofDays(2));
        Instant expectedSince = Instant.now().minus(DesktopSyncPullService.REPAIR_WINDOW);
        expectSalesSince(since -> assertTrue(
                Math.abs(java.time.Duration.between(expectedSince, since).toSeconds()) < 60,
                "since should be ~now-3d, was " + since),
            snapshotJson(List.of(cloudSale("sale-late", 7L, BRANCH_ID, soldTwoDaysAgo,
                List.of(line("line-1", 0, "item-1"))))));

        int inserted = service.repairRecentCloudSales();

        server.verify();
        assertEquals(1, inserted, "a late-uploaded older sale is picked up");
        verify(cloudSyncSession, never()).persistLastSalesPullAt(any(), any());
    }

    @Test
    void repairUsesTheSavedCursorWhenItIsOlderThanTheWindow() throws Exception {
        Instant saved = Instant.parse("2026-08-01T00:00:00Z");
        stubSavedSalesCursor(saved);
        expectSalesSince(since -> assertEquals(saved, since), "{\"sales\":[],\"customers\":[]}");

        service.repairRecentCloudSales();

        server.verify();
    }

    // ── Supplies ──────────────────────────────────────────────────────────

    private static zelisline.ub.desktop.api.dto.SupplySyncSnapshot.InvoiceData invoiceData(
            String status, String grand, Instant createdAt) {
        return new zelisline.ub.desktop.api.dto.SupplySyncSnapshot.InvoiceData(
            "inv-1", "PB-0001", java.time.LocalDate.of(2026, 8, 20), java.time.LocalDate.of(2026, 9, 20),
            new BigDecimal(grand), BigDecimal.ZERO, new BigDecimal(grand), status, null, List.of(), createdAt);
    }

    private void expectSupplies(zelisline.ub.desktop.api.dto.SupplySyncSnapshot.InvoiceData invoice)
            throws Exception {
        var supply = new zelisline.ub.desktop.api.dto.SupplySyncSnapshot.SupplyData(
            "session-1", "supplier-1", BRANCH_ID, Instant.parse("2026-08-20T07:00:00Z"),
            "posted", null, Instant.parse("2026-08-21T09:00:00Z"), List.of(), invoice);
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/supplies?since=1970-01-01T00:00:00Z"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(objectMapper.writeValueAsString(
                new zelisline.ub.desktop.api.dto.SupplySyncSnapshot(List.of(supply))),
                MediaType.APPLICATION_JSON));
    }

    private zelisline.ub.purchasing.domain.SupplierInvoice mirroredInvoice(
            String businessId, String status, String grand, Instant createdAt) {
        var inv = new zelisline.ub.purchasing.domain.SupplierInvoice();
        inv.setId("inv-1");
        inv.setBusinessId(businessId);
        inv.setStatus(status);
        inv.setSubtotal(new BigDecimal(grand));
        inv.setTaxTotal(BigDecimal.ZERO);
        inv.setGrandTotal(new BigDecimal(grand));
        inv.setDueDate(java.time.LocalDate.of(2026, 9, 20));
        inv.setCreatedAt(createdAt);
        return inv;
    }

    @Test
    void insertedSupplierInvoiceKeepsTheOnlineCreationTime() throws Exception {
        Instant createdOnline = Instant.parse("2026-08-20T07:30:00Z");
        expectSupplies(invoiceData("posted", "1500.00", createdOnline));

        int inserted = service.pullSupplies();

        server.verify();
        assertEquals(1, inserted);
        verify(supplierInvoiceRepository).save(argThat(inv ->
            "inv-1".equals(inv.getId()) && createdOnline.equals(inv.getCreatedAt())));
    }

    @Test
    void mirroredInvoiceGetsStatusTotalsAndAnEarlierCreationTime() throws Exception {
        when(rawPurchaseSessionRepository.findByIdAndBusinessId("session-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(zelisline.ub.purchasing.domain.RawPurchaseSession.class)));
        Instant pulledAt = Instant.parse("2026-08-22T12:00:00Z");
        var local = mirroredInvoice(LOCAL_BUSINESS, "draft", "1000.00", pulledAt);
        when(supplierInvoiceRepository.findById("inv-1")).thenReturn(Optional.of(local));
        Instant createdOnline = Instant.parse("2026-08-20T07:30:00Z");
        expectSupplies(invoiceData("posted", "1500.00", createdOnline));

        int inserted = service.pullSupplies();

        server.verify();
        assertEquals(0, inserted);
        verify(supplierInvoiceRepository).save(argThat(inv ->
            "posted".equals(inv.getStatus())
                && new BigDecimal("1500.00").compareTo(inv.getGrandTotal()) == 0));
        verify(supplierInvoiceRepository).updateCreatedAt(LOCAL_BUSINESS, "inv-1", createdOnline);
    }

    @Test
    void mirroredInvoiceKeepsItsCreationTimeWhenTheOnlineOneIsLater() throws Exception {
        when(rawPurchaseSessionRepository.findByIdAndBusinessId("session-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(zelisline.ub.purchasing.domain.RawPurchaseSession.class)));
        Instant recordedAtTill = Instant.parse("2026-08-20T07:30:00Z");
        var local = mirroredInvoice(LOCAL_BUSINESS, "posted", "1500.00", recordedAtTill);
        when(supplierInvoiceRepository.findById("inv-1")).thenReturn(Optional.of(local));
        // Uploaded later: the online copy carries the upload time.
        expectSupplies(invoiceData("posted", "1500.00", Instant.parse("2026-08-21T09:00:00Z")));

        service.pullSupplies();

        server.verify();
        verify(supplierInvoiceRepository, never()).updateCreatedAt(any(), any(), any());
        verify(supplierInvoiceRepository, never()).save(any());
    }

    @Test
    void mirroredInvoiceOfAnotherBusinessIsNotRefreshed() throws Exception {
        when(rawPurchaseSessionRepository.findByIdAndBusinessId("session-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(zelisline.ub.purchasing.domain.RawPurchaseSession.class)));
        var foreign = mirroredInvoice("other-biz", "draft", "1000.00", Instant.parse("2026-08-22T12:00:00Z"));
        when(supplierInvoiceRepository.findById("inv-1")).thenReturn(Optional.of(foreign));
        expectSupplies(invoiceData("posted", "1500.00", Instant.parse("2026-08-20T07:30:00Z")));

        service.pullSupplies();

        server.verify();
        verify(supplierInvoiceRepository, never()).save(any());
        verify(supplierInvoiceRepository, never()).updateCreatedAt(any(), any(), any());
    }

    // ── Supplier payments ─────────────────────────────────────────────────

    @Test
    void supplierPaymentsUpdateOnlyChangedAmountsOfThisBusinessAndAreRateLimited() throws Exception {
        when(supplierInvoiceRepository.findRecentIdsForDesktopPaymentSync(
                org.mockito.ArgumentMatchers.eq(LOCAL_BUSINESS), any(), any()))
            .thenReturn(List.of("inv-changed", "inv-same", "inv-foreign"));
        var changed = mirroredInvoice(LOCAL_BUSINESS, "posted", "1000.00", Instant.EPOCH);
        changed.setId("inv-changed");
        changed.setCloudAmountPaid(new BigDecimal("200.00"));
        var same = mirroredInvoice(LOCAL_BUSINESS, "posted", "1000.00", Instant.EPOCH);
        same.setId("inv-same");
        same.setCloudAmountPaid(new BigDecimal("300.00"));
        var foreign = mirroredInvoice("other-biz", "posted", "1000.00", Instant.EPOCH);
        foreign.setId("inv-foreign");
        when(supplierInvoiceRepository.findById("inv-changed")).thenReturn(Optional.of(changed));
        when(supplierInvoiceRepository.findById("inv-same")).thenReturn(Optional.of(same));
        when(supplierInvoiceRepository.findById("inv-foreign")).thenReturn(Optional.of(foreign));
        when(supplierInvoiceRepository.updateCloudAmountPaid(
                org.mockito.ArgumentMatchers.eq(LOCAL_BUSINESS), anyString(), any()))
            .thenReturn(1);

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/supplier-invoice-payments"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                .jsonPath("$.invoiceIds.length()").value(3))
            .andRespond(withSuccess("""
                {"invoices":[
                  {"invoiceId":"inv-changed","amountPaid":1000.00},
                  {"invoiceId":"inv-same","amountPaid":300},
                  {"invoiceId":"inv-foreign","amountPaid":50.00}]}
                """, MediaType.APPLICATION_JSON));

        int updated = service.pullSupplierPayments();
        // Straight after: rate-limited, no request (the mock server would fail on one).
        int again = service.pullSupplierPayments();

        server.verify();
        assertEquals(1, updated);
        assertEquals(0, again);
        verify(supplierInvoiceRepository).updateCloudAmountPaid(
            org.mockito.ArgumentMatchers.eq(LOCAL_BUSINESS), org.mockito.ArgumentMatchers.eq("inv-changed"),
            argThat(paid -> new BigDecimal("1000.00").compareTo(paid) == 0));
        verify(supplierInvoiceRepository, never()).updateCloudAmountPaid(any(), org.mockito.ArgumentMatchers.eq("inv-same"), any());
        verify(supplierInvoiceRepository, never()).updateCloudAmountPaid(any(), org.mockito.ArgumentMatchers.eq("inv-foreign"), any());
        verify(supplierInvoiceRepository, org.mockito.Mockito.times(1))
            .findRecentIdsForDesktopPaymentSync(any(), any(), any());
    }

    // ── Online shifts (ADR 0072) ──────────────────────────────────────────

    private static zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData onlineShift(
            String id, String branchId, String status, String tillKey,
            List<zelisline.ub.desktop.api.dto.DrawoutSyncData> drawouts) {
        return onlineShift(id, branchId, status, tillKey, drawouts, false, null);
    }

    private static zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData onlineShift(
            String id, String branchId, String status, String tillKey,
            List<zelisline.ub.desktop.api.dto.DrawoutSyncData> drawouts,
            boolean autoManaged, Instant updatedAt) {
        return new zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData(
            id, branchId, tillKey, status, STAFF_ID,
            new BigDecimal("2000.00"), new BigDecimal("3500.00"),
            null, null, null, null, null, false, autoManaged,
            Instant.parse("2026-12-02T07:00:00Z"), null, null, null, drawouts, updatedAt);
    }

    private void expectShifts(java.util.function.Consumer<Instant> checkSince,
            zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData... shifts) throws Exception {
        String json = objectMapper.writeValueAsString(
            new zelisline.ub.desktop.api.dto.CloudShiftsSnapshot(List.of(shifts)));
        server.expect(request -> assertEquals("/api/v1/desktop/sync/shifts", request.getURI().getPath()))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andExpect(request -> checkSince.accept(Instant.parse(
                org.springframework.web.util.UriComponentsBuilder.fromUri(request.getURI())
                    .build().getQueryParams().getFirst("since"))))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private static java.util.function.Consumer<Instant> sinceAbout(java.time.Duration ago) {
        return since -> {
            Instant expected = Instant.now().minus(ago);
            assertTrue(Math.abs(java.time.Duration.between(expected, since).toSeconds()) < 60,
                "since should be ~now-" + ago + ", was " + since);
        };
    }

    @Test
    void onlineOpenShiftIsStoredAsARemoteCopy() throws Exception {
        expectShifts(sinceAbout(java.time.Duration.ofDays(7)),
            onlineShift("web-shift", BRANCH_ID, "open", null, null));

        int stored = service.pullCloudShifts();

        server.verify();
        assertEquals(1, stored);
        org.mockito.ArgumentCaptor<Shift> captor = org.mockito.ArgumentCaptor.forClass(Shift.class);
        verify(shiftRepository).save(captor.capture());
        Shift copy = captor.getValue();
        assertEquals("web-shift", copy.getId());
        assertEquals(LOCAL_BUSINESS, copy.getBusinessId());
        assertEquals(DesktopSyncPullService.SHIFT_STATUS_OPEN_ONLINE, copy.getStatus());
        assertEquals("cloud:shared", copy.getTillDeviceKey());
        assertFalse(copy.isAutoManaged(), "the auto-shift job must never touch a copy");
        assertEquals(0, new BigDecimal("3500.00").compareTo(copy.getExpectedClosingCash()));
        assertTrue(copy.getCloudSyncedAt() != null);
        assertTrue(DesktopSyncPushService.isOnlineShiftCopy(copy), "a copy is never uploaded back");
        verify(shiftRepository).alignUploadMarker("web-shift");
    }

    @Test
    void anotherTillsKeyIsPrefixedAndTruncatedTo64() throws Exception {
        String longKey = "k".repeat(70);
        expectShifts(since -> { }, onlineShift("till9-shift", BRANCH_ID, "closed", longKey, null));

        service.pullCloudShifts();

        server.verify();
        verify(shiftRepository).save(argThat((Shift s) ->
            s.getTillDeviceKey().length() == 64 && s.getTillDeviceKey().startsWith("cloud:k")
                && "closed".equals(s.getStatus())));
    }

    @Test
    void tillsOwnShiftIsSkipped() throws Exception {
        Shift own = new Shift();
        own.setId("own-shift");
        own.setBusinessId(LOCAL_BUSINESS);
        own.setTillDeviceKey("till-1");
        own.setStatus("open");
        when(shiftRepository.findByIdAndBusinessId("own-shift", LOCAL_BUSINESS)).thenReturn(Optional.of(own));
        expectShifts(since -> { }, onlineShift("own-shift", BRANCH_ID, "open", "till-1", null));

        int stored = service.pullCloudShifts();

        server.verify();
        assertEquals(0, stored);
        verify(shiftRepository, never()).save(any());
        verify(shiftRepository, never()).alignUploadMarker(anyString());
        assertEquals("till-1", own.getTillDeviceKey());
    }

    @Test
    void existingCopyIsUpdated() throws Exception {
        Shift copy = new Shift();
        copy.setId("web-shift");
        copy.setBusinessId(LOCAL_BUSINESS);
        copy.setTillDeviceKey("cloud:shared");
        copy.setStatus(DesktopSyncPullService.SHIFT_STATUS_OPEN_ONLINE);
        copy.setExpectedClosingCash(new BigDecimal("2000.00"));
        when(shiftRepository.findByIdAndBusinessId("web-shift", LOCAL_BUSINESS)).thenReturn(Optional.of(copy));
        var closed = new zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData(
            "web-shift", BRANCH_ID, null, "closed", STAFF_ID,
            new BigDecimal("2000.00"), new BigDecimal("3500.00"),
            new BigDecimal("3400.00"), new BigDecimal("-100.00"), null, null, null, false, false,
            Instant.parse("2026-12-02T07:00:00Z"), Instant.parse("2026-12-02T18:00:00Z"), null, null, null, null);
        expectShifts(since -> { }, closed);

        assertEquals(1, service.pullCloudShifts());

        server.verify();
        verify(shiftRepository).save(copy);
        assertEquals("closed", copy.getStatus());
        assertEquals(0, new BigDecimal("3400.00").compareTo(copy.getCountedClosingCash()));
        assertEquals(Instant.parse("2026-12-02T18:00:00Z"), copy.getClosedAt());
    }

    @Test
    void shiftAtUnknownBranchIsSkipped() throws Exception {
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-x", LOCAL_BUSINESS))
            .thenReturn(Optional.empty());
        expectShifts(since -> { }, onlineShift("web-shift", "branch-x", "open", null, null));

        assertEquals(0, service.pullCloudShifts());

        server.verify();
        verify(shiftRepository, never()).save(any());
    }

    @Test
    void secondPullUsesThe36HourWindow() throws Exception {
        expectShifts(sinceAbout(java.time.Duration.ofDays(7)));
        expectShifts(sinceAbout(java.time.Duration.ofHours(36)));

        service.pullCloudShifts();
        service.pullCloudShifts();

        server.verify();
    }

    @Test
    void drawoutsArePassedToTheWriterWhenPresent() throws Exception {
        DrawoutMirrorWriter writer = mock(DrawoutMirrorWriter.class);
        ReflectionTestUtils.setField(service, "drawoutMirrorWriter", writer);
        var drawout = new zelisline.ub.desktop.api.dto.DrawoutSyncData(
            "d-1", "EXPENSE", new BigDecimal("250.00"), "Tea", "Mama", null, null,
            "APPROVED", 1, STAFF_ID, null, null, null, null, null, Instant.parse("2026-12-02T08:00:00Z"));
        expectShifts(since -> { }, onlineShift("web-shift", BRANCH_ID, "open", null, List.of(drawout)));

        service.pullCloudShifts();

        server.verify();
        verify(writer).upsert(org.mockito.ArgumentMatchers.eq(LOCAL_BUSINESS),
            argThat((Shift s) -> "web-shift".equals(s.getId())),
            argThat(list -> list.size() == 1 && "d-1".equals(list.get(0).id())));
    }

    @Test
    void hiddenAutoManagedOnlineShiftIsSkipped() throws Exception {
        expectShifts(since -> { }, onlineShift("auto-shift", BRANCH_ID, "open", "till-9", null, true, null));

        assertEquals(0, service.pullCloudShifts());

        server.verify();
        verify(shiftRepository, never()).save(any());
    }

    @Test
    void aFullPageAsksAgainFromTheLastRowsUpdatedAt() throws Exception {
        Instant base = Instant.now().minus(java.time.Duration.ofDays(6));
        var full = new zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData[DesktopSyncPullService.SHIFTS_PAGE_SIZE];
        for (int i = 0; i < full.length; i++) {
            full[i] = onlineShift("s-" + i, BRANCH_ID, "closed", null, null, false, base.plusSeconds(i));
        }
        Instant lastUpdated = base.plusSeconds(full.length - 1);
        expectShifts(sinceAbout(java.time.Duration.ofDays(7)), full);
        expectShifts(since -> assertEquals(lastUpdated, since),
            onlineShift("s-next", BRANCH_ID, "closed", null, null, false, lastUpdated.plusSeconds(5)));

        int stored = service.pullCloudShifts();

        server.verify();
        assertEquals(DesktopSyncPullService.SHIFTS_PAGE_SIZE + 1, stored);
    }

    @Test
    void aFullPageWithoutUpdatedAtStopsPaging() throws Exception {
        var full = new zelisline.ub.desktop.api.dto.ShiftSyncRequest.ShiftData[DesktopSyncPullService.SHIFTS_PAGE_SIZE];
        for (int i = 0; i < full.length; i++) {
            full[i] = onlineShift("s-" + i, BRANCH_ID, "closed", null, null, false, null);
        }
        expectShifts(since -> { }, full);

        service.pullCloudShifts();

        server.verify(); // exactly one request: no way to move forward safely
    }

    @Test
    void noWriterMeansNoDrawoutsButTheShiftIsStillStored() throws Exception {
        var drawout = new zelisline.ub.desktop.api.dto.DrawoutSyncData(
            "d-1", "EXPENSE", new BigDecimal("250.00"), null, null, null, null,
            "APPROVED", 1, STAFF_ID, null, null, null, null, null, null);
        expectShifts(since -> { }, onlineShift("web-shift", BRANCH_ID, "open", null, List.of(drawout)));

        assertEquals(1, service.pullCloudShifts());
        server.verify();
    }

    // ── Changed online sales (payment corrections, voids) ─────────────────

    private static CloudSalesSnapshot.CloudSaleData changedSale(
            String id, String status, BigDecimal cashReceived,
            List<CloudSalesSnapshot.CloudSalePaymentData> payments, Instant updatedAt) {
        return new CloudSalesSnapshot.CloudSaleData(
            id, BRANCH_ID, "web-shift", Instant.parse("2026-12-02T07:00:00Z"),
            status, "idem-" + id, new BigDecimal("1500.00"), BigDecimal.ZERO,
            cashReceived, STAFF_ID, null, Instant.parse("2026-12-02T10:00:00Z"),
            null, null, BigDecimal.ZERO, 9L, List.of(), payments, updatedAt);
    }

    private Sale localSale(String id, String shiftId, BigDecimal cashReceived) {
        Sale sale = new Sale();
        sale.setId(id);
        sale.setBusinessId(LOCAL_BUSINESS);
        sale.setShiftId(shiftId);
        sale.setStatus("completed");
        sale.setRefundedTotal(BigDecimal.ZERO);
        sale.setCashReceived(cashReceived);
        when(saleRepository.findByIdAndBusinessId(id, LOCAL_BUSINESS)).thenReturn(Optional.of(sale));
        return sale;
    }

    private Shift localShift(String id, String key) {
        Shift shift = new Shift();
        shift.setId(id);
        shift.setBusinessId(LOCAL_BUSINESS);
        shift.setTillDeviceKey(key);
        shift.setStatus(DesktopSyncPullService.SHIFT_STATUS_OPEN_ONLINE);
        when(shiftRepository.findByIdAndBusinessId(id, LOCAL_BUSINESS)).thenReturn(Optional.of(shift));
        return shift;
    }

    private static zelisline.ub.sales.domain.SalePayment payment(String id, String method, String amount) {
        var p = new zelisline.ub.sales.domain.SalePayment();
        p.setId(id);
        p.setMethod(method);
        p.setAmount(new BigDecimal(amount));
        p.setSortOrder(0);
        return p;
    }

    private void expectChangedSales(java.util.function.Consumer<Instant> checkSince,
            CloudSalesSnapshot.CloudSaleData... sales) throws Exception {
        String json = objectMapper.writeValueAsString(new CloudSalesSnapshot(List.of(sales), null));
        server.expect(request -> assertEquals("/api/v1/desktop/sync/sales/changed", request.getURI().getPath()))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andExpect(request -> checkSince.accept(Instant.parse(
                org.springframework.web.util.UriComponentsBuilder.fromUri(request.getURI())
                    .build().getQueryParams().getFirst("since"))))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    @Test
    void copyCorrectedFromCashToMpesaOnlineGetsItsPaymentsReplaced() throws Exception {
        Sale copy = localSale("web-sale", "web-shift", new BigDecimal("1500.00"));
        localShift("web-shift", "cloud:shared");
        when(salePaymentRepository.findBySaleIdOrderBySortOrderAsc("web-sale"))
            .thenReturn(List.of(payment("pay-1", "CASH", "1500.00")));
        expectChangedSales(sinceAbout(java.time.Duration.ofHours(36)),
            changedSale("web-sale", "completed", null,
                List.of(new CloudSalesSnapshot.CloudSalePaymentData("pay-2", "MPESA", new BigDecimal("1500"), "QKX1", 0)),
                Instant.parse("2026-12-02T11:00:00Z")));

        int updated = service.pullChangedCloudSales();

        server.verify();
        assertEquals(1, updated);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(salePaymentRepository, saleRepository);
        order.verify(salePaymentRepository).deleteBySaleId("web-sale");
        order.verify(salePaymentRepository).flush();
        order.verify(salePaymentRepository).save(argThat((zelisline.ub.sales.domain.SalePayment p) ->
            "pay-2".equals(p.getId()) && "web-sale".equals(p.getSaleId()) && "MPESA".equals(p.getMethod())
                && "QKX1".equals(p.getReference())));
        order.verify(saleRepository).save(copy);
        order.verify(saleRepository).alignUploadMarker("web-sale");
        assertNull(copy.getCashReceived());
    }

    @Test
    void voidOnlineIsCarriedToTheCopy() throws Exception {
        Sale copy = localSale("web-sale", "web-shift", null);
        localShift("web-shift", "cloud:shared");
        Instant voidedAt = Instant.parse("2026-12-02T12:00:00Z");
        var d = new CloudSalesSnapshot.CloudSaleData(
            "web-sale", BRANCH_ID, "web-shift", Instant.parse("2026-12-02T07:00:00Z"),
            "voided", "idem", new BigDecimal("1500.00"), BigDecimal.ZERO, new BigDecimal("1500.00"),
            STAFF_ID, null, Instant.parse("2026-12-02T10:00:00Z"), voidedAt, "wrong", BigDecimal.ZERO,
            9L, List.of(), null, voidedAt);
        expectChangedSales(since -> { }, d);

        assertEquals(1, service.pullChangedCloudSales());

        server.verify();
        assertEquals("voided", copy.getStatus());
        assertEquals(voidedAt, copy.getVoidedAt());
        verify(salePaymentRepository, never()).deleteBySaleId(anyString());
    }

    @Test
    void tillsOwnSaleIsNotTouchedByTheChangedPull() throws Exception {
        Sale own = localSale("own-sale", "shift-1", new BigDecimal("1500.00"));
        localShift("shift-1", "till-1").setStatus("open");
        expectChangedSales(since -> { },
            changedSale("own-sale", "voided", null,
                List.of(new CloudSalesSnapshot.CloudSalePaymentData("pay-2", "MPESA", new BigDecimal("1500"), null, 0)),
                Instant.parse("2026-12-02T11:00:00Z")));

        assertEquals(0, service.pullChangedCloudSales());

        server.verify();
        assertEquals("completed", own.getStatus());
        verify(salePaymentRepository, never()).deleteBySaleId(anyString());
        verify(saleRepository, never()).save(any());
        verify(saleRepository, never()).alignUploadMarker(anyString());
    }

    @Test
    void unknownSaleIsIgnoredByTheChangedPull() throws Exception {
        expectChangedSales(since -> { },
            changedSale("not-here", "voided", null, List.of(), Instant.parse("2026-12-02T11:00:00Z")));

        assertEquals(0, service.pullChangedCloudSales());

        server.verify();
        verify(saleRepository, never()).save(any());
        verify(shiftRepository, never()).findByIdAndBusinessId(anyString(), anyString());
    }

    @Test
    void unchangedCopyIsNotSaved() throws Exception {
        localSale("web-sale", "web-shift", new BigDecimal("1500.00"));
        localShift("web-shift", "cloud:shared");
        var stored = payment("pay-1", "CASH", "1500.00");
        when(salePaymentRepository.findBySaleIdOrderBySortOrderAsc("web-sale")).thenReturn(List.of(stored));
        expectChangedSales(since -> { },
            changedSale("web-sale", "completed", new BigDecimal("1500"),
                List.of(new CloudSalesSnapshot.CloudSalePaymentData("pay-1", "CASH", new BigDecimal("1500"), null, 0)),
                Instant.parse("2026-12-02T11:00:00Z")));

        assertEquals(0, service.pullChangedCloudSales());

        server.verify();
        verify(salePaymentRepository, never()).deleteBySaleId(anyString());
        verify(saleRepository, never()).save(any());
        verify(saleRepository, never()).alignUploadMarker(anyString());
    }

    @Test
    void secondChangedPullResumesFromTheNewestUpdatedAtSeen() throws Exception {
        Instant older = Instant.now().minus(java.time.Duration.ofHours(3));
        Instant newest = Instant.now().minus(java.time.Duration.ofHours(1));
        expectChangedSales(sinceAbout(java.time.Duration.ofHours(36)),
            changedSale("a", "completed", null, List.of(), newest),
            changedSale("b", "completed", null, List.of(), older));
        expectChangedSales(since -> assertEquals(newest, since));

        service.pullChangedCloudSales();
        service.pullChangedCloudSales();

        server.verify();
    }

    @Test
    void notConnectedThrowsConflict() {
        when(cloudSyncSession.load()).thenReturn(Optional.empty());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
            () -> service.pullCloudSales());

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void pullsInPagesUntilAShortPage() throws Exception {
        // A till that was offline for a while has 501 cloud sales: the first
        // page is full (500), so the pull keeps going for a second page.
        List<CloudSalesSnapshot.CloudSaleData> pageOne = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            pageOne.add(cloudSale("sale-" + i, 1000L + i));
        }
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(pageOne));
        expectSalesRequest("2026-08-20T10:00:00Z", snapshotJson(List.of(cloudSale("sale-500", 1500L))));

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(501, inserted);
    }

    @Test
    void noCloudSalesIsAQuietNoOp() throws Exception {
        expectSalesRequest("1970-01-01T00:00:00Z", "{\"sales\":[],\"customers\":[]}");

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(0, inserted);
        verify(saleRepository, never()).save(any());
    }

    @Test
    void mirrorsCloudCustomersWithTheirCreditState() throws Exception {
        // The cloud customer directory (phones + live credit account) rides the
        // sales pull, and pulled sales keep their customer reference.
        String json = """
            {"sales":[{"id":"sale-1","branchId":"%s","shiftId":"cloud-shift-1","shiftOpenedAt":"2026-08-20T08:00:00Z","status":"completed","idempotencyKey":"idem-sale-1","grandTotal":1500.00,"cashReceived":1500.00,"soldBy":"%s","customerId":"customer-1","soldAt":"2026-08-20T10:00:00Z","voidedAt":null,"voidNotes":null,"refundedTotal":0.00,"receiptNo":1,"items":[],"payments":[{"id":"pay-1","method":"CASH","amount":1500.00,"reference":null,"sortOrder":0}]}],
             "customers":[{"id":"customer-1","name":"Jane Doe","email":"jane@example.com","notes":null,"phones":[{"id":"phone-1","phone":"254700111222","primary":true}],"creditAccount":{"balanceOwed":500.00,"walletBalance":0,"loyaltyPoints":12,"creditLimit":5000.00}}]}
            """.formatted(BRANCH_ID, STAFF_ID);
        expectSalesRequest("1970-01-01T00:00:00Z", json);
        when(customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc("customer-1"))
            .thenReturn(List.of());
        when(customerPhoneRepository.existsByBusinessIdAndPhone(LOCAL_BUSINESS, "254700111222"))
            .thenReturn(false);
        when(creditAccountRepository.findByCustomerIdAndBusinessId("customer-1", LOCAL_BUSINESS))
            .thenReturn(Optional.empty());
        // Upsert path sees no local row (creates one); the sale's FK guard runs
        // after the mirror and finds it present.
        java.util.concurrent.atomic.AtomicInteger lookups = new java.util.concurrent.atomic.AtomicInteger();
        when(customerRepository.findByIdAndBusinessIdAndDeletedAtIsNull("customer-1", LOCAL_BUSINESS))
            .thenAnswer(inv -> lookups.incrementAndGet() == 1
                ? Optional.empty()
                : Optional.of(mock(Customer.class)));

        int inserted = service.pullCloudSales();

        server.verify();
        assertEquals(1, inserted);
        // Customer is mirrored and stamped synced so it is never pushed back up.
        verify(customerRepository).saveAndFlush(org.mockito.ArgumentMatchers.argThat(c ->
            "customer-1".equals(c.getId())
                && "Jane Doe".equals(c.getName())
                && c.getCloudSyncedAt() != null));
        verify(customerPhoneRepository).save(org.mockito.ArgumentMatchers.argThat(p ->
            "254700111222".equals(p.getPhone()) && p.isPrimary()));
        // The cloud's balance is adopted as-is on the till's copy (flushed so
        // the sync stamp can cover its updated_at).
        verify(creditAccountRepository).saveAndFlush(org.mockito.ArgumentMatchers.argThat(a ->
            new BigDecimal("500.00").compareTo(a.getBalanceOwed()) == 0));
        // The pulled sale keeps its customer reference (FK resolves after mirror).
        verify(saleRepository).save(org.mockito.ArgumentMatchers.argThat(sale ->
            "customer-1".equals(sale.getCustomerId())));
    }

    private static InventoryMovementSyncSnapshot.MovementData movement(
            String id, String itemId, String delta, String referenceType, String referenceId) {
        return new InventoryMovementSyncSnapshot.MovementData(
            id, itemId, BRANCH_ID, new BigDecimal(delta), "sale",
            referenceType, referenceId, Instant.now());
    }

    @Test
    void appliesCloudOriginMovementToLocalStock() {
        Item item = new Item();
        item.setId("item-1");
        item.setBusinessId(LOCAL_BUSINESS);
        item.setCurrentStock(new BigDecimal("10"));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(item));

        // A storefront sale the till never originated must land on its count.
        boolean applied = service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-1", "item-1", "-2", "web_order", "order-1"));

        assertTrue(applied);
        assertEquals(0, item.getCurrentStock().compareTo(new BigDecimal("8")));
        verify(stockMovementRepository).save(argThat((StockMovement sm) ->
            "mv-1".equals(sm.getId())
                && "From cloud (desktop sync)".equals(sm.getNotes())
                && sm.getCloudSyncedAt() != null));
    }

    @Test
    void skipsMovementTheTillOriginated() {
        when(saleRepository.findByIdAndBusinessId("sale-9", LOCAL_BUSINESS))
            .thenReturn(Optional.of(mock(zelisline.ub.sales.domain.Sale.class)));

        // The till already deducted this sale locally — replaying the cloud's
        // mirror of it would double-count.
        boolean applied = service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-2", "item-1", "-2", "sale", "sale-9"));

        assertFalse(applied);
        verify(stockMovementRepository, never()).save(any());
        verify(itemRepository, never()).save(any());
    }

    /**
     * In-memory sales, shifts and mirrored movement ids, so a sales pull and a
     * later movements pull see each other's writes the way the real tables do.
     */
    private Item stubLocalStore(
            java.util.Map<String, Sale> sales,
            java.util.Map<String, Shift> shifts,
            java.util.Set<String> movementIds,
            String startingStock) {
        when(saleRepository.findByIdAndBusinessId(anyString(), org.mockito.ArgumentMatchers.eq(LOCAL_BUSINESS)))
            .thenAnswer(inv -> Optional.ofNullable(sales.get(inv.getArgument(0, String.class))));
        when(saleRepository.save(any(Sale.class))).thenAnswer(inv -> {
            Sale s = inv.getArgument(0);
            sales.put(s.getId(), s);
            return s;
        });
        when(shiftRepository.findByIdAndBusinessId(anyString(), org.mockito.ArgumentMatchers.eq(LOCAL_BUSINESS)))
            .thenAnswer(inv -> Optional.ofNullable(shifts.get(inv.getArgument(0, String.class))));
        when(shiftRepository.save(any(Shift.class))).thenAnswer(inv -> {
            Shift s = inv.getArgument(0);
            shifts.put(s.getId(), s);
            return s;
        });
        when(stockMovementRepository.existsById(anyString()))
            .thenAnswer(inv -> movementIds.contains(inv.getArgument(0, String.class)));
        when(stockMovementRepository.save(any(StockMovement.class))).thenAnswer(inv -> {
            StockMovement sm = inv.getArgument(0);
            movementIds.add(sm.getId());
            return sm;
        });
        Item item = new Item();
        item.setId("item-1");
        item.setBusinessId(LOCAL_BUSINESS);
        item.setCurrentStock(new BigDecimal(startingStock));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(item));
        return item;
    }

    @Test
    void cloudPosSaleIsDeductedOnceAfterTheSalesPullStoredIt() throws Exception {
        java.util.Map<String, Sale> sales = new java.util.HashMap<>();
        java.util.Map<String, Shift> shifts = new java.util.HashMap<>();
        java.util.Set<String> movementIds = new java.util.HashSet<>();
        Item item = stubLocalStore(sales, shifts, movementIds, "10");

        // The sales pull (every 20 s, and first in each flush) stores the web
        // till's sale with no stock change...
        expectSalesRequest("1970-01-01T00:00:00Z", snapshotJson(List.of(cloudSale("sale-1", 1L))));
        assertEquals(1, service.pullCloudSales());
        server.verify();
        assertTrue(sales.containsKey("sale-1"), "the sale is mirrored before its movement arrives");
        assertEquals(0, item.getCurrentStock().compareTo(new BigDecimal("10")));

        // ...so the cloud's sale movement must land on the count: it was sold
        // online, not on this till.
        assertTrue(service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-s1", "item-1", "-1", "sale", "sale-1")));
        assertEquals(0, item.getCurrentStock().compareTo(new BigDecimal("9")));

        // A replay of the same movement (cursor retry, second page) is a no-op.
        assertFalse(service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-s1", "item-1", "-1", "sale", "sale-1")));
        assertEquals(0, item.getCurrentStock().compareTo(new BigDecimal("9")));
    }

    @Test
    void cloudPosSaleIsDeductedWhenItsShiftWasPulledAsAnOpenOnlineShift() {
        java.util.Map<String, Sale> sales = new java.util.HashMap<>();
        java.util.Map<String, Shift> shifts = new java.util.HashMap<>();
        Item item = stubLocalStore(sales, shifts, new java.util.HashSet<>(), "10");

        // The shifts pull stored the web till's open shift first (ADR 0072).
        Shift online = new Shift();
        online.setId("web-shift");
        online.setTillDeviceKey(DesktopSyncPushService.ONLINE_SHIFT_KEY_PREFIX + "browser-1");
        online.setStatus(DesktopSyncPullService.SHIFT_STATUS_OPEN_ONLINE);
        online.setCloudSyncedAt(Instant.now());
        shifts.put("web-shift", online);
        Sale sale = new Sale();
        sale.setId("sale-w");
        sale.setShiftId("web-shift");
        sale.setCloudSyncedAt(Instant.now());
        sales.put("sale-w", sale);

        assertTrue(service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-w", "item-1", "-3", "sale", "sale-w")));
        assertEquals(0, item.getCurrentStock().compareTo(new BigDecimal("7")));
    }

    @Test
    void tillsOwnUploadedSaleIsNotDeductedTwice() {
        java.util.Map<String, Sale> sales = new java.util.HashMap<>();
        java.util.Map<String, Shift> shifts = new java.util.HashMap<>();
        Item item = stubLocalStore(sales, shifts, new java.util.HashSet<>(), "10");

        // Sold on this till (stock already deducted locally), then uploaded:
        // the sale and its shift both carry cloud_synced_at.
        Shift own = new Shift();
        own.setId("own-shift");
        own.setTillDeviceKey("till-abc");
        own.setStatus(zelisline.ub.sales.SalesConstants.SHIFT_STATUS_CLOSED);
        own.setCountedClosingCash(new BigDecimal("1500.00"));
        own.setCloudSyncedAt(Instant.now());
        shifts.put("own-shift", own);
        Sale sale = new Sale();
        sale.setId("sale-own");
        sale.setShiftId("own-shift");
        sale.setCloudSyncedAt(Instant.now());
        sales.put("sale-own", sale);

        assertFalse(service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-own", "item-1", "-2", "sale", "sale-own")));
        assertEquals(0, item.getCurrentStock().compareTo(new BigDecimal("10")));
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void skipsMovementAlreadyApplied() {
        when(stockMovementRepository.existsById("mv-3")).thenReturn(true);

        boolean applied = service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-3", "item-1", "-2", "web_order", "order-3"));

        assertFalse(applied);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void skipsMovementForItemNotMirroredLocally() {
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("missing", LOCAL_BUSINESS))
            .thenReturn(Optional.empty());

        boolean applied = service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-4", "missing", "-2", "web_order", "order-4"));

        assertFalse(applied);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void skipsDesktopReconcileMovement() {
        // The till pushed this reconcile; replaying it would double-count.
        boolean applied = service.applyCloudMovement(
            LOCAL_BUSINESS, movement("mv-5", "item-1", "2", "desktop_reconcile", "run-1"));

        assertFalse(applied);
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void pullsCustomerDeltaAndAdvancesTheCursor() throws Exception {
        CloudSalesSnapshot.CloudCustomerData customer = new CloudSalesSnapshot.CloudCustomerData(
            "cust-1", "Jane", null, null, List.of(), null);
        Instant next = Instant.parse("2026-08-20T10:00:00Z");
        String json = objectMapper.writeValueAsString(
            new CloudCustomerSyncSnapshot(List.of(customer), next));

        server.expect(requestTo(CLOUD_ORIGIN
                + "/api/v1/desktop/sync/customers?since=1970-01-01T00:00:00Z&limit=500"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));

        int pulled = service.pullCustomers();

        server.verify();
        assertEquals(1, pulled);
        // A customer edit with no accompanying sale now reaches the till...
        verify(customerRepository).saveAndFlush(org.mockito.ArgumentMatchers.argThat(c ->
            "cust-1".equals(c.getId())));
        // ...and the cursor advances to the page's newest activity.
        verify(cloudSyncSession).persistLastCustomersPullAt(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(next));
    }

    // --- Customer money: stop-gap of ADR 0078 ---------------------------------

    private static final Instant SYNCED_AT = Instant.parse("2026-08-20T10:00:00.250Z");

    /** A till customer last pushed at {@link #SYNCED_AT}, with a credit account. */
    private CreditAccount tillCustomer(String name, String balance, Instant accountUpdatedAt) {
        Customer customer = new Customer();
        customer.setId("cust-1");
        customer.setBusinessId(LOCAL_BUSINESS);
        customer.setName(name);
        customer.setCloudSyncedAt(SYNCED_AT);
        when(customerRepository.findByIdAndBusinessIdAndDeletedAtIsNull("cust-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(customer));
        CreditAccount acc = new CreditAccount();
        acc.setId("acc-local");
        acc.setBusinessId(LOCAL_BUSINESS);
        acc.setCustomerId("cust-1");
        acc.setBalanceOwed(new BigDecimal(balance));
        acc.setWalletBalance(BigDecimal.ZERO);
        acc.setUpdatedAt(accountUpdatedAt);
        when(creditAccountRepository.findByCustomerIdAndBusinessId("cust-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(acc));
        when(customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc("cust-1")).thenReturn(List.of());
        // Stands in for @PreUpdate: the flush stamps the account's updated_at.
        when(creditAccountRepository.saveAndFlush(org.mockito.ArgumentMatchers.any(CreditAccount.class)))
            .thenAnswer(inv -> {
                CreditAccount saved = inv.getArgument(0);
                saved.setUpdatedAt(Instant.now());
                return saved;
            });
        return acc;
    }

    private void expectCloudCustomer(String name, String balanceOwed) throws Exception {
        expectCloudCustomer(name, balanceOwed, null);
    }

    private void expectCloudCustomer(String name, String balanceOwed, Boolean suspended) throws Exception {
        CloudSalesSnapshot.CloudCustomerData data = new CloudSalesSnapshot.CloudCustomerData(
            "cust-1", name, null, null, List.of(),
            new CloudSalesSnapshot.CloudCreditAccountData(
                new BigDecimal(balanceOwed), BigDecimal.ZERO, 0, null, suspended));
        String json = objectMapper.writeValueAsString(
            new CloudCustomerSyncSnapshot(List.of(data), Instant.parse("2026-08-20T11:00:00Z")));
        server.expect(requestTo(CLOUD_ORIGIN
                + "/api/v1/desktop/sync/customers?since=1970-01-01T00:00:00Z&limit=500"))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private Customer pulledCustomer() {
        return customerRepository.findByIdAndBusinessIdAndDeletedAtIsNull("cust-1", LOCAL_BUSINESS).orElseThrow();
    }

    @Test
    void aTabSaleNotYetPushedSurvivesAPull() throws Exception {
        // Offline tab sale on the till after the last push: 500 -> 800.
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.plusSeconds(60));
        expectCloudCustomer("Jane", "500.00");

        service.pullCustomers();

        assertEquals(0, new BigDecimal("800.00").compareTo(acc.getBalanceOwed()),
            "the till's unpushed balance must not be overwritten");
        // Still dirty, so the next push sends it up.
        assertEquals(SYNCED_AT, pulledCustomer().getCloudSyncedAt());
    }

    @Test
    void aRenameFromTheCloudDoesNotHideAnUnpushedBalance() throws Exception {
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.plusSeconds(60));
        expectCloudCustomer("Jane W.", "500.00");

        service.pullCustomers();

        assertEquals("Jane W.", pulledCustomer().getName());
        assertEquals(0, new BigDecimal("800.00").compareTo(acc.getBalanceOwed()));
        // The sync stamp must not move past the account's unpushed change.
        assertEquals(SYNCED_AT, pulledCustomer().getCloudSyncedAt());
    }

    @Test
    void aCloudBalanceIsAdoptedWhenTheTillHasNothingUnpushed() throws Exception {
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.minusSeconds(60));
        expectCloudCustomer("Jane", "500.00");

        service.pullCustomers();

        assertEquals(0, new BigDecimal("500.00").compareTo(acc.getBalanceOwed()));
    }

    @Test
    void anAdoptedCloudBalanceDoesNotLookUnpushedAfterwards() throws Exception {
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.minusSeconds(60));
        // Rename too: this path used to stamp the customer before the account was saved.
        expectCloudCustomer("Jane W.", "500.00");

        service.pullCustomers();

        Instant stamp = pulledCustomer().getCloudSyncedAt();
        // updated_at is a whole-second column that MySQL rounds, so the stamp
        // must cover the account's flush time rounded up.
        assertTrue(!stamp.isBefore(acc.getUpdatedAt()), "stamp " + stamp + " before account " + acc.getUpdatedAt());
        assertEquals(0, stamp.getNano(), "stamp is a whole second");
    }

    @Test
    void aSuspensionMadeOnlineIsAdoptedEvenWhileTheTillHasUnpushedMoney() throws Exception {
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.plusSeconds(60));
        expectCloudCustomer("Jane", "500.00", Boolean.TRUE);

        service.pullCustomers();

        assertTrue(acc.isCreditSuspended(), "the online suspension must not be undone by the till's push");
        assertEquals(0, new BigDecimal("800.00").compareTo(acc.getBalanceOwed()));
        assertEquals(SYNCED_AT, pulledCustomer().getCloudSyncedAt());
    }

    @Test
    void aCustomerNeverPushedKeepsTheTillsMoney() throws Exception {
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.minusSeconds(60));
        pulledCustomer().setCloudSyncedAt(null);
        expectCloudCustomer("Jane", "500.00");

        service.pullCustomers();

        assertEquals(0, new BigDecimal("800.00").compareTo(acc.getBalanceOwed()));
        assertNull(pulledCustomer().getCloudSyncedAt());
    }

    @Test
    void anUnchangedCloudCopyIsNotRewritten() throws Exception {
        tillCustomer("Jane", "800.00", SYNCED_AT.minusSeconds(60));
        // Like Hibernate with nothing to write: no UPDATE, updated_at untouched.
        when(creditAccountRepository.saveAndFlush(org.mockito.ArgumentMatchers.any(CreditAccount.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        expectCloudCustomer("Jane", "800.00");

        service.pullCustomers();

        verify(customerRepository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any(Customer.class));
        verify(customerRepository, org.mockito.Mockito.never()).saveAndFlush(org.mockito.ArgumentMatchers.any(Customer.class));
        assertEquals(SYNCED_AT, pulledCustomer().getCloudSyncedAt());
    }

    // --- Customer money: movement sync of ADR 0078 ----------------------------

    private void inMovementMode() {
        zelisline.ub.credits.repository.CustomerMovementSyncRepository repo =
            mock(zelisline.ub.credits.repository.CustomerMovementSyncRepository.class);
        zelisline.ub.credits.domain.CustomerMovementSync state = new zelisline.ub.credits.domain.CustomerMovementSync();
        state.setBusinessId(LOCAL_BUSINESS);
        state.setStatus(zelisline.ub.credits.domain.CustomerMovementSync.ACTIVE);
        when(repo.findById(LOCAL_BUSINESS)).thenReturn(Optional.of(state));
        service.setMovementSyncRepository(repo);
    }

    private void expectCloudSettings(BigDecimal limit, Boolean suspended, Instant changedAt) throws Exception {
        CloudSalesSnapshot.CloudCustomerData data = new CloudSalesSnapshot.CloudCustomerData(
            "cust-1", "Jane", null, null, List.of(),
            new CloudSalesSnapshot.CloudCreditAccountData(
                new BigDecimal("500.00"), new BigDecimal("70.00"), 9, limit, suspended, changedAt));
        String json = objectMapper.writeValueAsString(
            new CloudCustomerSyncSnapshot(List.of(data), Instant.parse("2026-08-20T11:00:00Z")));
        server.expect(requestTo(CLOUD_ORIGIN
                + "/api/v1/desktop/sync/customers?since=1970-01-01T00:00:00Z&limit=500"))
            .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    @Test
    void withMovementSyncTheTillNeverAdoptsOnlineTotals() throws Exception {
        inMovementMode();
        // Nothing unpushed by the stop-gap's rule; the online totals still are not adopted.
        CreditAccount acc = tillCustomer("Jane W.", "800.00", SYNCED_AT.minusSeconds(60));
        expectCloudSettings(null, null, null);

        service.pullCustomers();

        assertEquals(0, new BigDecimal("800.00").compareTo(acc.getBalanceOwed()));
        assertEquals(0, BigDecimal.ZERO.compareTo(acc.getWalletBalance()));
        assertEquals(0, acc.getLoyaltyPoints());
    }

    @Test
    void withMovementSyncAChangedAccountIsNotHeldBackFromTheStamp() throws Exception {
        inMovementMode();
        // A till sale since the last push: under the stop-gap this held the stamp; with movements the
        // money travels on its own, so a rename can be stamped as usual.
        tillCustomer("Jane", "800.00", SYNCED_AT.plusSeconds(60));
        expectCloudSettings(null, null, null);
        server.reset();
        CloudSalesSnapshot.CloudCustomerData renamed = new CloudSalesSnapshot.CloudCustomerData(
            "cust-1", "Jane W.", null, null, List.of(),
            new CloudSalesSnapshot.CloudCreditAccountData(new BigDecimal("500.00"), BigDecimal.ZERO, 0, null, null, null));
        server.expect(requestTo(CLOUD_ORIGIN
                + "/api/v1/desktop/sync/customers?since=1970-01-01T00:00:00Z&limit=500"))
            .andRespond(withSuccess(objectMapper.writeValueAsString(
                new CloudCustomerSyncSnapshot(List.of(renamed), Instant.parse("2026-08-20T11:00:00Z"))),
                MediaType.APPLICATION_JSON));

        service.pullCustomers();

        assertTrue(pulledCustomer().getCloudSyncedAt().isAfter(SYNCED_AT));
    }

    @Test
    void aNewerLimitOnTheTillBeatsAnOlderOneOnline() throws Exception {
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.minusSeconds(60));
        acc.setCreditLimit(new BigDecimal("2000"));
        acc.setCreditSettingsChangedAt(Instant.parse("2026-08-20T12:00:00Z"));
        expectCloudSettings(new BigDecimal("1000"), Boolean.TRUE, Instant.parse("2026-08-20T09:00:00Z"));

        service.pullCustomers();

        assertEquals(0, new BigDecimal("2000").compareTo(acc.getCreditLimit()));
        assertTrue(!acc.isCreditSuspended());
    }

    @Test
    void aNewerSuspensionOnlineBeatsAnOlderLimitOnTheTill() throws Exception {
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.minusSeconds(60));
        acc.setCreditLimit(new BigDecimal("2000"));
        acc.setCreditSettingsChangedAt(Instant.parse("2026-08-20T09:00:00Z"));
        Instant online = Instant.parse("2026-08-20T12:00:00Z");
        expectCloudSettings(new BigDecimal("1000"), Boolean.TRUE, online);

        service.pullCustomers();

        assertEquals(0, new BigDecimal("1000").compareTo(acc.getCreditLimit()));
        assertTrue(acc.isCreditSuspended());
        assertEquals(online, acc.getCreditSettingsChangedAt());
    }

    @Test
    void anUndatedOnlineValueDoesNotUndoADatedChangeOnTheTill() throws Exception {
        CreditAccount acc = tillCustomer("Jane", "800.00", SYNCED_AT.minusSeconds(60));
        acc.setCreditSuspended(true);
        acc.setCreditSettingsChangedAt(Instant.parse("2026-08-20T12:00:00Z"));
        expectCloudSettings(null, Boolean.FALSE, null);

        service.pullCustomers();

        assertTrue(acc.isCreditSuspended());
    }
}
