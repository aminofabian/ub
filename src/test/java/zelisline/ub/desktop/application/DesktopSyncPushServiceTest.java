package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.desktop.api.dto.ShiftSyncAck;
import zelisline.ub.desktop.application.DesktopSyncPushService.SyncPushResult;
import zelisline.ub.credits.domain.CreditAccount;
import zelisline.ub.credits.domain.Customer;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.purchasing.repository.RawPurchaseLineRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.domain.Sale;
import zelisline.ub.sales.domain.Shift;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.storefront.domain.WebOrder;

/**
 * Desktop → cloud "up" sync: pending sales (including sales made in the
 * still-open shift) are uploaded the moment they complete, and the per-sale
 * {@code cloud_synced_at} marker is only stamped after the cloud acknowledges.
 */
class DesktopSyncPushServiceTest {

    private static final String LOCAL_BUSINESS = "local-biz";
    private static final String CLOUD_ORIGIN = "https://shop.example.com";

    private final ShiftRepository shiftRepository = mock(ShiftRepository.class);
    private final SaleRepository saleRepository = mock(SaleRepository.class);
    private final SaleItemRepository saleItemRepository = mock(SaleItemRepository.class);
    private final SalePaymentRepository salePaymentRepository = mock(SalePaymentRepository.class);
    private final CustomerRepository customerRepository = mock(CustomerRepository.class);
    private final CustomerPhoneRepository customerPhoneRepository = mock(CustomerPhoneRepository.class);
    private final CreditAccountRepository creditAccountRepository = mock(CreditAccountRepository.class);
    private final SupplierRepository supplierRepository = mock(SupplierRepository.class);
    private final SupplierContactRepository supplierContactRepository = mock(SupplierContactRepository.class);
    private final RawPurchaseSessionRepository rawPurchaseSessionRepository = mock(RawPurchaseSessionRepository.class);
    private final RawPurchaseLineRepository rawPurchaseLineRepository = mock(RawPurchaseLineRepository.class);
    private final SupplierInvoiceRepository supplierInvoiceRepository = mock(SupplierInvoiceRepository.class);
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository = mock(SupplierInvoiceLineRepository.class);
    private final zelisline.ub.storefront.repository.WebOrderRepository webOrderRepository =
        mock(zelisline.ub.storefront.repository.WebOrderRepository.class);
    private final zelisline.ub.storefront.repository.WebOrderLineRepository webOrderLineRepository =
        mock(zelisline.ub.storefront.repository.WebOrderLineRepository.class);
    private final CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);

    private final RestClient.Builder restClientBuilder = RestClient.builder();
    private MockRestServiceServer server;

    private DesktopSyncPushService service;

    @BeforeEach
    void setUp() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(new CloudSyncSession.Session(
            CLOUD_ORIGIN, "cloud-biz", "access-token", "refresh-token",
            "owner-id", List.of("staff-1"), Instant.EPOCH, null, null, null, null)));
        when(saleItemRepository.findBySaleIdOrderByLineIndexAsc(anyString())).thenReturn(List.of());
        when(salePaymentRepository.findBySaleIdOrderBySortOrderAsc(anyString())).thenReturn(List.of());
        when(saleRepository.markUploaded(anyString(), anyLong(), any())).thenReturn(1);
        when(shiftRepository.markUploaded(anyString(), anyLong(), any())).thenReturn(1);

        service = new DesktopSyncPushService(
            shiftRepository, saleRepository, saleItemRepository,
            salePaymentRepository, customerRepository, customerPhoneRepository,
            creditAccountRepository, supplierRepository, supplierContactRepository,
            rawPurchaseSessionRepository, rawPurchaseLineRepository,
            supplierInvoiceRepository, supplierInvoiceLineRepository,
            webOrderRepository, webOrderLineRepository,
            cloudSyncSession, restClientBuilder);
        ReflectionTestUtils.setField(service, "desktopBusinessId", LOCAL_BUSINESS);

        server = MockRestServiceServer.bindTo(restClientBuilder).build();
    }

    private static Shift shift(String id, String status) {
        Shift s = new Shift();
        s.setId(id);
        s.setBusinessId(LOCAL_BUSINESS);
        s.setBranchId("branch-1");
        s.setTillDeviceKey("till-1");
        s.setStatus(status);
        s.setOpeningCash(new BigDecimal("5000.00"));
        s.setExpectedClosingCash(new BigDecimal("5000.00"));
        s.setOpenedAt(Instant.parse("2026-08-20T08:00:00Z"));
        if (SalesConstants.SHIFT_STATUS_CLOSED.equals(status)) {
            s.setClosedAt(Instant.parse("2026-08-20T18:00:00Z"));
        }
        return s;
    }

    private static Sale sale(String id, String shiftId, String status) {
        Sale s = new Sale();
        s.setId(id);
        s.setBusinessId(LOCAL_BUSINESS);
        s.setBranchId("branch-1");
        s.setShiftId(shiftId);
        s.setStatus(status);
        s.setIdempotencyKey("idem-" + id);
        s.setGrandTotal(new BigDecimal("1500.00"));
        s.setSoldBy("staff-1");
        s.setSoldAt(Instant.parse("2026-08-20T10:00:00Z"));
        return s;
    }

    @Test
    void pushesCompletedSaleFromOpenShiftImmediately() {
        Shift openShift = shift("shift-1", SalesConstants.SHIFT_STATUS_OPEN);
        Sale completed = sale("sale-1", "shift-1", SalesConstants.SALE_STATUS_COMPLETED);

        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(List.of(completed));
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of());
        when(shiftRepository.findAllById(Set.of("shift-1"))).thenReturn(List.of(openShift));

        // The regression: sales have status "completed" — the old code queried
        // sales by shift status "closed" and silently uploaded zero sales.
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andRespond(withSuccess(
                "{\"shiftsIngested\":1,\"salesIngested\":1,\"salesSkipped\":0,\"suppliersIngested\":0}",
                MediaType.APPLICATION_JSON));

        SyncPushResult result = service.pushPending();

        server.verify();
        assertEquals(1, result.salesPushed());
        assertEquals(0, result.shiftsPushed(), "open shift is not stamped synced");
        // Stamped with a version-checked bulk update, not a save (updated_at must not move).
        verify(saleRepository).markUploaded(eq("sale-1"), eq(completed.getVersion()), any());
        verify(saleRepository, never()).saveAll(any());
    }

    @Test
    void closedShiftIsStampedOnlyAfterAllItsSalesAreSynced() {
        Shift closedShift = shift("shift-2", SalesConstants.SHIFT_STATUS_CLOSED);
        Sale completed = sale("sale-2", "shift-2", SalesConstants.SALE_STATUS_COMPLETED);

        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(List.of(completed));
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of(closedShift));
        when(shiftRepository.findAllById(Set.of("shift-2"))).thenReturn(List.of(closedShift));
        when(saleRepository.countByShiftIdAndCloudSyncedAtIsNull("shift-2")).thenReturn(0L);

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andRespond(withSuccess(
                "{\"shiftsIngested\":1,\"salesIngested\":1,\"salesSkipped\":0,\"suppliersIngested\":0}",
                MediaType.APPLICATION_JSON));

        SyncPushResult result = service.pushPending();

        server.verify();
        assertEquals(1, result.shiftsPushed());
        verify(shiftRepository).markUploaded(eq("shift-2"), anyLong(), any());
        verify(shiftRepository, never()).saveAll(any());
    }

    @Test
    void legacyShiftWithoutTillDeviceKeyPushesNullKey() throws Exception {
        // Shifts opened before X-Till-Device-Id existed (or via a headerless
        // client) carry a null till_device_key. The cloud treats that as the
        // shared branch drawer — the batch must upload null, never blank, or
        // the ingest 400s with "tillDeviceKey must not be blank".
        Shift legacy = shift("shift-legacy", SalesConstants.SHIFT_STATUS_CLOSED);
        legacy.setTillDeviceKey(null);
        Sale completed = sale("sale-legacy", "shift-legacy", SalesConstants.SALE_STATUS_COMPLETED);

        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(List.of(completed));
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of(legacy));
        when(shiftRepository.findAllById(Set.of("shift-legacy"))).thenReturn(List.of(legacy));
        when(saleRepository.countByShiftIdAndCloudSyncedAtIsNull("shift-legacy")).thenReturn(0L);

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(request -> {
                String body = ((MockClientHttpRequest) request).getBodyAsString();
                JsonNode tillKey = new ObjectMapper()
                    .readTree(body).path("shifts").path(0).path("tillDeviceKey");
                assertTrue(tillKey.isNull(),
                    "legacy shift must upload null tillDeviceKey, got: " + tillKey);
            })
            .andRespond(withSuccess(
                "{\"shiftsIngested\":1,\"salesIngested\":1,\"salesSkipped\":0,\"suppliersIngested\":0}",
                MediaType.APPLICATION_JSON));

        SyncPushResult result = service.pushPending();

        server.verify();
        assertEquals(1, result.shiftsPushed());
    }

    @Test
    void noCloudMappingSkipsPush() {
        when(cloudSyncSession.load()).thenReturn(Optional.empty());

        SyncPushResult result = service.pushPending();

        assertFalse(result.configured());
        assertEquals(0, result.salesPushed());
        verify(saleRepository, never()).findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(anyString());
    }

    @Test
    void pushesDirtyCustomersWithTheirCreditState() {
        // A customer created on the till (or whose balance changed locally) is
        // uploaded even with no pending sales, and stamped synced after ack.
        Customer jane = new Customer();
        jane.setId("c-1");
        jane.setBusinessId(LOCAL_BUSINESS);
        jane.setName("Jane Doe");
        when(customerRepository.findDirtyForDesktopSync(LOCAL_BUSINESS))
            .thenReturn(List.of(jane));
        when(customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc("c-1"))
            .thenReturn(List.of());
        CreditAccount acc = new CreditAccount();
        acc.setBalanceOwed(new BigDecimal("500.00"));
        when(creditAccountRepository.findByCustomerIdAndBusinessId("c-1", LOCAL_BUSINESS))
            .thenReturn(Optional.of(acc));
        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(List.of());
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of());

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess(
                "{\"shiftsIngested\":0,\"salesIngested\":0,\"salesSkipped\":0,\"suppliersIngested\":0}",
                MediaType.APPLICATION_JSON));

        SyncPushResult result = service.pushPending();

        server.verify();
        assertTrue(result.configured());
        verify(customerRepository).saveAll(org.mockito.ArgumentMatchers.argThat(list -> {
            Customer stamped = ((java.util.List<Customer>) list).get(0);
            return stamped.getCloudSyncedAt() != null;
        }));
    }

    @Test
    void withMovementSyncACustomerGoesUpWithoutItsTotals() {
        // ADR 0078: once this till's cut-over snapshot is taken, the money travels as movements; the
        // customer push carries only the limit and suspension, and says so.
        zelisline.ub.credits.repository.CustomerMovementSyncRepository repo =
            org.mockito.Mockito.mock(zelisline.ub.credits.repository.CustomerMovementSyncRepository.class);
        zelisline.ub.credits.domain.CustomerMovementSync state = new zelisline.ub.credits.domain.CustomerMovementSync();
        state.setStatus(zelisline.ub.credits.domain.CustomerMovementSync.COMPARED);
        when(repo.findById(LOCAL_BUSINESS)).thenReturn(Optional.of(state));
        service.setMovementSyncRepository(repo);

        Customer jane = new Customer();
        jane.setId("c-1");
        jane.setBusinessId(LOCAL_BUSINESS);
        jane.setName("Jane Doe");
        when(customerRepository.findDirtyForDesktopSync(LOCAL_BUSINESS)).thenReturn(List.of(jane));
        when(customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc("c-1")).thenReturn(List.of());
        CreditAccount acc = new CreditAccount();
        acc.setBalanceOwed(new BigDecimal("500.00"));
        acc.setCreditLimit(new BigDecimal("1000.00"));
        acc.setCreditSettingsChangedAt(java.time.Instant.parse("2026-12-01T08:00:00Z"));
        when(creditAccountRepository.findByCustomerIdAndBusinessId("c-1", LOCAL_BUSINESS)).thenReturn(Optional.of(acc));
        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(List.of());
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of());

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                .jsonPath("$.capabilities[0]").value("customer-movements"))
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                .jsonPath("$.customers[0].creditAccount.balanceOwed").doesNotExist())
            .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers
                .jsonPath("$.customers[0].creditAccount.creditLimit").value(1000.0))
            .andRespond(withSuccess(
                "{\"shiftsIngested\":0,\"salesIngested\":0,\"salesSkipped\":0,\"suppliersIngested\":0}",
                MediaType.APPLICATION_JSON));

        service.pushPending();

        server.verify();
    }

    @Test
    void nothingPendingIsAnEmptySuccess() {
        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(List.of());
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of());

        SyncPushResult result = service.pushPending();

        assertTrue(result.configured());
        assertEquals(0, result.salesPushed());
        assertNotNull(result);
    }

    private static WebOrder webOrder(String id) {
        WebOrder o = new WebOrder();
        o.setId(id);
        o.setBusinessId(LOCAL_BUSINESS);
        o.setChannel("online");
        o.setCatalogBranchId("branch-1");
        o.setStatus("paid");
        o.setFulfillmentStatus("confirmed");
        o.setCurrency("KES");
        o.setGrandTotal(new BigDecimal("1500.00"));
        o.setCustomerName("Jane");
        o.setCustomerPhone("254700111222");
        return o;
    }

    @Test
    void stampsOnlyWebOrderConfirmationsTheCloudProcessed() {
        WebOrder ok = webOrder("order-ok");
        WebOrder retry = webOrder("order-retry");
        when(webOrderRepository.findDirtyForDesktopSync(LOCAL_BUSINESS))
            .thenReturn(new java.util.ArrayList<>(List.of(ok, retry)));

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/web-orders"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-token"))
            .andRespond(withSuccess(
                "{\"ordersIngested\":0,\"confirmationsApplied\":1,\"confirmationsSkipped\":0,"
                    + "\"processedOrderIds\":[\"order-ok\"]}",
                MediaType.APPLICATION_JSON));

        SyncPushResult result = service.pushPending();

        server.verify();
        assertEquals(1, result.orderConfirmationsPushed());
        assertNotNull(ok.getCloudSyncedAt());
        // The un-acknowledged confirmation must stay dirty so the next flush retries it.
        assertNull(retry.getCloudSyncedAt());
        verify(webOrderRepository).saveAll(org.mockito.ArgumentMatchers.argThat(list -> {
            java.util.List<WebOrder> stamped = castWebOrders(list);
            return stamped.size() == 1 && "order-ok".equals(stamped.get(0).getId());
        }));
    }

    @Test
    void capsTheSalesBatchAndLeavesTheRemainderPending() {
        Shift openShift = shift("shift-1", SalesConstants.SHIFT_STATUS_OPEN);
        java.util.List<Sale> sales = new java.util.ArrayList<>();
        for (int i = 0; i < 201; i++) {
            sales.add(sale("sale-" + i, "shift-1", SalesConstants.SALE_STATUS_COMPLETED));
        }
        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(sales);
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of());
        when(shiftRepository.findAllById(Set.of("shift-1"))).thenReturn(List.of(openShift));

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andRespond(withSuccess(
                "{\"shiftsIngested\":0,\"salesIngested\":200,\"salesSkipped\":0,\"suppliersIngested\":0}",
                MediaType.APPLICATION_JSON));

        service.pushPending();

        server.verify();
        // Only the first 200 are sent and stamped; the 201st stays pending for
        // the next flush rather than riding in one enormous request.
        verify(saleRepository, org.mockito.Mockito.times(200)).markUploaded(anyString(), anyLong(), any());
        verify(saleRepository).markUploaded(eq("sale-0"), anyLong(), any());
        verify(saleRepository, never()).markUploaded(eq("sale-200"), anyLong(), any());
    }

    // ── Refused batches: isolate the bad row ───────────────────────────────

    private static final String ACK_ONE =
        "{\"shiftsIngested\":0,\"salesIngested\":1,\"salesSkipped\":0,\"suppliersIngested\":0}";

    /** Matches a shifts POST whose body mentions {@code mustContain} and none of {@code mustNotContain}. */
    private static org.springframework.test.web.client.RequestMatcher bodyMentions(
            String mustContain, String... mustNotContain) {
        return request -> {
            String body = ((MockClientHttpRequest) request).getBodyAsString();
            assertTrue(body.contains("\"" + mustContain + "\""),
                "expected " + mustContain + " in body: " + body);
            for (String absent : mustNotContain) {
                assertFalse(body.contains("\"" + absent + "\""),
                    "did not expect " + absent + " in body: " + body);
            }
        };
    }

    private void stubPendingSales(List<Sale> sales, Shift shift) {
        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(sales);
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of());
        when(shiftRepository.findAllById(Set.of(shift.getId()))).thenReturn(List.of(shift));
    }

    @Test
    void refusedBatchHoldsBackTheBadSaleAndStampsTheRest() {
        Shift openShift = shift("shift-1", SalesConstants.SHIFT_STATUS_OPEN);
        Sale ok1 = sale("sale-ok-1", "shift-1", SalesConstants.SALE_STATUS_COMPLETED);
        Sale bad = sale("sale-bad", "shift-1", SalesConstants.SALE_STATUS_COMPLETED);
        Sale ok2 = sale("sale-ok-2", "shift-1", SalesConstants.SALE_STATUS_COMPLETED);
        stubPendingSales(List.of(ok1, bad, ok2), openShift);

        // The whole batch is refused (the cloud ingests all-or-nothing)…
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withBadRequest().body("item item-gone is not in this shop")
                .contentType(MediaType.TEXT_PLAIN));
        // …then each sale is re-sent on its own.
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(bodyMentions("sale-ok-1", "sale-bad", "sale-ok-2"))
            .andRespond(withSuccess(ACK_ONE, MediaType.APPLICATION_JSON));
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(bodyMentions("sale-bad", "sale-ok-1", "sale-ok-2"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withBadRequest().body("item item-gone is not in this shop")
                .contentType(MediaType.TEXT_PLAIN));
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(bodyMentions("sale-ok-2", "sale-ok-1", "sale-bad"))
            .andRespond(withSuccess(ACK_ONE, MediaType.APPLICATION_JSON));

        SyncPushResult result = service.pushPending();

        server.verify();
        assertEquals(2, result.salesPushed());
        verify(saleRepository).markUploaded(eq("sale-ok-1"), anyLong(), any());
        verify(saleRepository).markUploaded(eq("sale-ok-2"), anyLong(), any());
        verify(saleRepository, never()).markUploaded(eq("sale-bad"), anyLong(), any());

        List<DesktopSyncPushService.HeldBack> held = service.heldBack();
        assertEquals(1, held.size());
        assertEquals("sale", held.get(0).kind());
        assertEquals("sale-bad", held.get(0).id());
        assertEquals(bad.getSoldAt(), held.get(0).soldAt());
        assertTrue(held.get(0).reason().contains("item item-gone is not in this shop"),
            "the shop's reason is kept: " + held.get(0).reason());

        // Next flush within the hold-back window: the bad sale is not sent again,
        // so it cannot block the sale made after it.
        server.reset();
        Sale later = sale("sale-later", "shift-1", SalesConstants.SALE_STATUS_COMPLETED);
        stubPendingSales(List.of(bad, later), openShift);
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(bodyMentions("sale-later", "sale-bad"))
            .andRespond(withSuccess(ACK_ONE, MediaType.APPLICATION_JSON));

        SyncPushResult second = service.pushPending();

        server.verify();
        assertEquals(1, second.salesPushed());
        verify(saleRepository).markUploaded(eq("sale-later"), anyLong(), any());
        verify(saleRepository, never()).markUploaded(eq("sale-bad"), anyLong(), any());
    }

    @Test
    void unavailableCloudPropagatesAndStampsOrHoldsNothing() {
        Shift openShift = shift("shift-1", SalesConstants.SHIFT_STATUS_OPEN);
        Sale s1 = sale("sale-1", "shift-1", SalesConstants.SALE_STATUS_COMPLETED);
        Sale s2 = sale("sale-2", "shift-1", SalesConstants.SALE_STATUS_COMPLETED);
        stubPendingSales(List.of(s1, s2), openShift);

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                .withStatus(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));

        org.junit.jupiter.api.Assertions.assertThrows(
            org.springframework.web.server.ResponseStatusException.class,
            () -> service.pushPending());

        // No row-by-row retry against an overloaded shop.
        server.verify();
        assertNull(s1.getCloudSyncedAt());
        assertNull(s2.getCloudSyncedAt());
        verify(saleRepository, never()).save(any());
        verify(saleRepository, never()).saveAll(any());
        verify(saleRepository, never()).markUploaded(anyString(), anyLong(), any());
        assertTrue(service.heldBack().isEmpty());
    }

    @Test
    void onlyContentRefusalsCountAsRejections() {
        for (int code : new int[] {400, 409, 422}) {
            assertTrue(DesktopSyncPushService.isRejection(wrapped(code)), "status " + code);
        }
        // 404 / 500 are what a proxy or a down database answer during a
        // deploy: the shop is unavailable, not refusing the row.
        for (int code : new int[] {401, 403, 404, 408, 429, 500, 502, 503, 504}) {
            assertFalse(DesktopSyncPushService.isRejection(wrapped(code)), "status " + code);
        }
        assertFalse(DesktopSyncPushService.isRejection(
            new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_GATEWAY, "connect timed out",
                new java.net.ConnectException("refused"))),
            "a network failure is not a refusal");
    }

    private static Throwable wrapped(int code) {
        return new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.BAD_GATEWAY, "upload failed",
            new org.springframework.web.client.RestClientResponseException(
                "status " + code, org.springframework.http.HttpStatusCode.valueOf(code), "x",
                org.springframework.http.HttpHeaders.EMPTY, new byte[0], null));
    }

    // ── ADR 0072: change tracking for shifts and uploaded sales ────────────

    private static final String ACK_NONE =
        "{\"shiftsIngested\":1,\"salesIngested\":0,\"salesSkipped\":0,\"suppliersIngested\":0}";

    private void stubCandidates(List<Shift> candidates) {
        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(List.of());
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of());
        when(shiftRepository.findDesktopUploadCandidates(LOCAL_BUSINESS)).thenReturn(candidates);
    }

    private void expectShiftUpload(String mustContain, String... mustNotContain) {
        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(bodyMentions(mustContain, mustNotContain))
            .andRespond(withSuccess(ACK_NONE, MediaType.APPLICATION_JSON));
    }

    @Test
    void openShiftWithNoSalesIsUploadedAndStamped() {
        Shift open = shift("shift-open", SalesConstants.SHIFT_STATUS_OPEN);
        open.setVersion(7L);
        stubCandidates(List.of(open));
        when(shiftRepository.findAllById(Set.of("shift-open"))).thenReturn(List.of(open));
        expectShiftUpload("shift-open");

        service.pushPending();

        server.verify();
        verify(shiftRepository).markUploaded(eq("shift-open"), eq(7L), any());
        verify(shiftRepository, never()).save(any());
    }

    @Test
    void whateverTheCandidateQueryReturnsIsUploadedWithNoTimeGrace() {
        // No Java-side grace any more: a shift changed 1 s after its upload
        // (the marker no longer moves updated_at) is a real change.
        Shift s = shift("shift-1", SalesConstants.SHIFT_STATUS_OPEN);
        Instant synced = Instant.parse("2026-12-01T10:00:00Z");
        s.setCloudSyncedAt(synced);
        s.setUpdatedAt(synced.plusSeconds(1));
        stubCandidates(List.of(s));
        when(shiftRepository.findAllById(Set.of("shift-1"))).thenReturn(List.of(s));
        expectShiftUpload("shift-1");

        service.pushPending();

        server.verify();
        verify(shiftRepository).markUploaded(eq("shift-1"), anyLong(), any());
    }

    @Test
    void noCandidatesMeansNoShiftUpload() {
        stubCandidates(List.of());

        service.pushPending();

        server.verify(); // any POST would fail here
        verify(shiftRepository, never()).markUploaded(anyString(), anyLong(), any());
    }

    @Test
    void shiftChangedDuringTheUploadIsLeftForTheNextFlush() {
        Shift open = shift("shift-open", SalesConstants.SHIFT_STATUS_OPEN);
        stubCandidates(List.of(open));
        when(shiftRepository.findAllById(Set.of("shift-open"))).thenReturn(List.of(open));
        when(shiftRepository.markUploaded(eq("shift-open"), anyLong(), any())).thenReturn(0);
        expectShiftUpload("shift-open");

        // A version mismatch (0 rows) is not an error.
        service.pushPending();

        server.verify();
    }

    @Test
    void closedChangedShiftWithUnsentSalesIsNotStamped() {
        Shift closed = shift("shift-c", SalesConstants.SHIFT_STATUS_CLOSED);
        closed.setCountedClosingCash(new BigDecimal("5000.00"));
        closed.setCloudSyncedAt(Instant.parse("2026-12-01T10:00:00Z"));
        stubCandidates(List.of(closed));
        when(shiftRepository.findAllById(Set.of("shift-c"))).thenReturn(List.of(closed));
        when(saleRepository.countByShiftIdAndCloudSyncedAtIsNull("shift-c")).thenReturn(2L);
        expectShiftUpload("shift-c");

        service.pushPending();

        server.verify();
        verify(shiftRepository, never()).markUploaded(eq("shift-c"), anyLong(), any());
    }

    @Test
    void copyOfAnOnlineShiftIsNeverUploaded() {
        Shift copy = shift("shift-web", DesktopSyncPullService.SHIFT_STATUS_OPEN_ONLINE);
        copy.setTillDeviceKey("cloud:shared");
        copy.setCloudSyncedAt(null);
        Shift changedCopy = shift("shift-web-2", SalesConstants.SHIFT_STATUS_CLOSED);
        changedCopy.setTillDeviceKey("cloud:till-9");
        changedCopy.setCountedClosingCash(new BigDecimal("100.00"));
        changedCopy.setCloudSyncedAt(Instant.parse("2026-12-01T10:00:00Z"));
        stubCandidates(List.of(copy, changedCopy));

        service.pushPending();

        server.verify();
        verify(shiftRepository, never()).markUploaded(anyString(), anyLong(), any());
    }

    @Test
    void legacyPlaceholderCopyIsNeverUploaded() {
        // Made by older builds: closed, no counted cash, already marked synced.
        Shift placeholder = shift("shift-placeholder", SalesConstants.SHIFT_STATUS_CLOSED);
        placeholder.setTillDeviceKey(null);
        placeholder.setCountedClosingCash(null);
        placeholder.setCloudSyncedAt(Instant.parse("2026-12-01T10:00:00Z"));
        stubCandidates(List.of(placeholder));
        assertTrue(DesktopSyncPushService.isOnlineShiftCopy(placeholder));

        service.pushPending();

        server.verify();
        verify(shiftRepository, never()).markUploaded(anyString(), anyLong(), any());
    }

    @Test
    void realClosedTillShiftIsNotMistakenForACopy() {
        Shift closed = shift("shift-closed", SalesConstants.SHIFT_STATUS_CLOSED);
        closed.setCountedClosingCash(new BigDecimal("5000.00"));
        closed.setCloudSyncedAt(Instant.parse("2026-12-01T10:00:00Z"));
        assertFalse(DesktopSyncPushService.isOnlineShiftCopy(closed));
    }

    @Test
    void uploadedSaleChangedAtTheTillIsSentAgain() {
        Shift open = shift("shift-1", SalesConstants.SHIFT_STATUS_OPEN);
        open.setCloudSyncedAt(Instant.parse("2026-12-01T09:00:00Z"));
        Sale voided = sale("sale-voided", "shift-1", SalesConstants.SALE_STATUS_VOIDED);
        voided.setCloudSyncedAt(Instant.parse("2026-12-01T10:00:00Z"));
        voided.setVersion(3L);
        stubCandidates(List.of());
        when(saleRepository.findChangedSinceUploadForDesktop(eq(LOCAL_BUSINESS), any()))
            .thenReturn(List.of(voided));
        when(shiftRepository.findAllById(Set.of("shift-1"))).thenReturn(List.of(open));

        server.expect(requestTo(CLOUD_ORIGIN + "/api/v1/desktop/sync/shifts"))
            .andExpect(bodyMentions("sale-voided"))
            .andExpect(request -> {
                JsonNode sale = new ObjectMapper().readTree(
                    ((MockClientHttpRequest) request).getBodyAsString())
                    .path("shifts").path(0).path("sales").path(0);
                assertEquals("voided", sale.path("status").asText());
            })
            .andRespond(withSuccess(ACK_NONE, MediaType.APPLICATION_JSON));

        service.pushPending();

        server.verify();
        verify(saleRepository).markUploaded(eq("sale-voided"), eq(3L), any());
        org.mockito.ArgumentCaptor<Instant> since = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(saleRepository).findChangedSinceUploadForDesktop(eq(LOCAL_BUSINESS), since.capture());
        long days = java.time.Duration.between(since.getValue(), Instant.now()).toDays();
        assertTrue(days >= 59 && days <= 60, "window ~60 days, was " + days);
    }

    @Test
    void changedPulledWebSaleOnACopyShiftIsNotUploaded() {
        // A web sale pulled to this till, then touched here: its shift is a
        // copy of an online shift, so neither goes up.
        Shift webCopy = shift("web-shift", DesktopSyncPullService.SHIFT_STATUS_OPEN_ONLINE);
        webCopy.setTillDeviceKey("cloud:shared");
        Sale webSale = sale("web-sale", "web-shift", SalesConstants.SALE_STATUS_VOIDED);
        webSale.setCloudSyncedAt(Instant.parse("2026-12-01T10:00:00Z"));
        Shift own = shift("shift-1", SalesConstants.SHIFT_STATUS_OPEN);
        Sale ownSale = sale("own-sale", "shift-1", SalesConstants.SALE_STATUS_COMPLETED);
        when(saleRepository.findByBusinessIdAndCloudSyncedAtIsNullOrderBySoldAtAsc(LOCAL_BUSINESS))
            .thenReturn(List.of(ownSale));
        when(saleRepository.findChangedSinceUploadForDesktop(eq(LOCAL_BUSINESS), any()))
            .thenReturn(List.of(webSale));
        when(shiftRepository.findByBusinessIdAndStatusAndCloudSyncedAtIsNullOrderByClosedAtAsc(
                LOCAL_BUSINESS, SalesConstants.SHIFT_STATUS_CLOSED))
            .thenReturn(List.of());
        when(shiftRepository.findAllById(any())).thenAnswer(inv -> {
            java.util.List<Shift> out = new java.util.ArrayList<>();
            for (Object id : (Iterable<?>) inv.getArgument(0)) {
                if ("web-shift".equals(id)) out.add(webCopy);
                if ("shift-1".equals(id)) out.add(own);
            }
            return out;
        });
        expectShiftUpload("own-sale", "web-sale", "web-shift");

        service.pushPending();

        server.verify();
        verify(saleRepository).markUploaded(eq("own-sale"), anyLong(), any());
        verify(saleRepository, never()).markUploaded(eq("web-sale"), anyLong(), any());
    }

    @Test
    void shiftWhoseOwnDrawoutChangedAfterUploadIsSentWithItsDrawouts() {
        DrawoutMirrorWriter writer = mock(DrawoutMirrorWriter.class);
        ReflectionTestUtils.setField(service, "drawoutMirrorWriter", writer);
        Shift open = shift("shift-open", SalesConstants.SHIFT_STATUS_OPEN);
        open.setCloudSyncedAt(Instant.parse("2026-12-01T10:00:00Z"));
        stubCandidates(List.of());
        when(writer.shiftIdsWithDrawoutChangesAfterUpload(LOCAL_BUSINESS)).thenReturn(List.of("shift-open"));
        when(shiftRepository.findAllById(List.of("shift-open"))).thenReturn(List.of(open));
        when(shiftRepository.findAllById(Set.of("shift-open"))).thenReturn(List.of(open));
        when(writer.dataForShift("shift-open")).thenReturn(List.of(
            new zelisline.ub.desktop.api.dto.DrawoutSyncData(
                "drawout-1", "EXPENSE", new BigDecimal("250.00"), "Tea", "Mama", null, null,
                "APPROVED", 1, "staff-1", null, null, null, null, null, Instant.EPOCH)));
        expectShiftUpload("drawout-1");

        service.pushPending();

        server.verify();
        verify(shiftRepository).markUploaded(eq("shift-open"), anyLong(), any());
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<Sale> castSales(Object list) {
        return (java.util.List<Sale>) list;
    }

    @SuppressWarnings("unchecked")
    private static java.util.List<WebOrder> castWebOrders(Object list) {
        return (java.util.List<WebOrder>) list;
    }
}
