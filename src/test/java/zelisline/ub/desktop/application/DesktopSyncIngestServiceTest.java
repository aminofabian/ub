package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.audit.domain.AuditEvent;
import zelisline.ub.audit.domain.AuditEventActorType;
import zelisline.ub.audit.domain.AuditEventCategory;
import zelisline.ub.audit.domain.AuditEventSeverity;
import zelisline.ub.audit.repository.AuditEventRepository;
import zelisline.ub.desktop.api.dto.AuditEventPushAck;
import zelisline.ub.desktop.api.dto.AuditEventPushRequest;
import zelisline.ub.desktop.api.dto.InventoryMovementPushAck;
import zelisline.ub.desktop.api.dto.InventoryMovementPushRequest;
import zelisline.ub.desktop.api.dto.GroceryInvoiceSyncSnapshot;
import zelisline.ub.desktop.api.dto.OrderPadSyncAck;
import zelisline.ub.desktop.api.dto.OrderPadSyncSnapshot;
import zelisline.ub.desktop.api.dto.ShiftSyncAck;
import zelisline.ub.desktop.api.dto.ShiftSyncRequest;
import zelisline.ub.desktop.api.dto.WebOrderSyncAck;
import zelisline.ub.desktop.api.dto.WebOrderSyncSnapshot;
import zelisline.ub.catalog.domain.Item;
import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.grocery.domain.GroceryInvoice;
import zelisline.ub.grocery.domain.GroceryInvoiceLine;
import zelisline.ub.grocery.repository.GroceryInvoiceLineRepository;
import zelisline.ub.grocery.repository.GroceryInvoiceRepository;
import zelisline.ub.identity.domain.User;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.inventory.domain.OrderPadItem;
import zelisline.ub.inventory.repository.OrderPadItemRepository;
import zelisline.ub.credits.repository.CreditAccountRepository;
import zelisline.ub.credits.repository.CustomerPhoneRepository;
import zelisline.ub.credits.repository.CustomerRepository;
import zelisline.ub.platform.realtime.RealtimeBridge;
import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.repository.RawPurchaseLineRepository;
import zelisline.ub.purchasing.repository.RawPurchaseSessionRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceLineRepository;
import zelisline.ub.purchasing.repository.SupplierInvoiceRepository;
import zelisline.ub.purchasing.repository.StockMovementRepository;
import zelisline.ub.sales.SalesConstants;
import zelisline.ub.sales.application.SaleTaxService;
import zelisline.ub.sales.domain.SaleItem;
import zelisline.ub.sales.domain.SaleLineKinds;
import zelisline.ub.sales.repository.SaleItemRepository;
import zelisline.ub.sales.repository.SalePaymentRepository;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.sales.repository.ShiftRepository;
import zelisline.ub.suppliers.repository.SupplierContactRepository;
import zelisline.ub.suppliers.repository.SupplierRepository;
import zelisline.ub.tenancy.domain.Branch;
import zelisline.ub.tenancy.repository.BranchRepository;
import zelisline.ub.wholesale.repository.TradeAccountRepository;

/**
 * Cloud-side ingest of till-uploaded shifts: new sales are recorded and
 * announced in realtime to connected POS/dashboard sessions; already-seen
 * sales (same id or idempotency key) are skipped, not re-announced.
 */
class DesktopSyncIngestServiceTest {

    private final ShiftRepository shiftRepository = mock(ShiftRepository.class);
    private final SaleRepository saleRepository = mock(SaleRepository.class);
    private final SaleItemRepository saleItemRepository = mock(SaleItemRepository.class);
    private final SalePaymentRepository salePaymentRepository = mock(SalePaymentRepository.class);
    private final SaleTaxService saleTaxService = mock(SaleTaxService.class);
    private final CustomerRepository customerRepository = mock(CustomerRepository.class);
    private final TradeAccountRepository tradeAccountRepository = mock(TradeAccountRepository.class);
    private final CustomerPhoneRepository customerPhoneRepository = mock(CustomerPhoneRepository.class);
    private final CreditAccountRepository creditAccountRepository = mock(CreditAccountRepository.class);
    private final SupplierRepository supplierRepository = mock(SupplierRepository.class);
    private final SupplierContactRepository supplierContactRepository = mock(SupplierContactRepository.class);
    private final RawPurchaseSessionRepository rawPurchaseSessionRepository = mock(RawPurchaseSessionRepository.class);
    private final RawPurchaseLineRepository rawPurchaseLineRepository = mock(RawPurchaseLineRepository.class);
    private final SupplierInvoiceRepository supplierInvoiceRepository = mock(SupplierInvoiceRepository.class);
    private final SupplierInvoiceLineRepository supplierInvoiceLineRepository = mock(SupplierInvoiceLineRepository.class);
    private final ItemRepository itemRepository = mock(ItemRepository.class);
    private final OrderPadItemRepository orderPadItemRepository = mock(OrderPadItemRepository.class);
    private final GroceryInvoiceRepository groceryInvoiceRepository = mock(GroceryInvoiceRepository.class);
    private final GroceryInvoiceLineRepository groceryInvoiceLineRepository = mock(GroceryInvoiceLineRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final BranchRepository branchRepository = mock(BranchRepository.class);
    private final StockMovementRepository stockMovementRepository = mock(StockMovementRepository.class);
    private final zelisline.ub.storefront.application.WebOrderFulfillmentService webOrderFulfillmentService =
        mock(zelisline.ub.storefront.application.WebOrderFulfillmentService.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final AuditEventRepository auditEventRepository = mock(AuditEventRepository.class);
    private final DrawoutMirrorWriter drawoutMirrorWriter = mock(DrawoutMirrorWriter.class);

    private DesktopSyncIngestService service() {
        return new DesktopSyncIngestService(
            shiftRepository, saleRepository, saleItemRepository,
            salePaymentRepository, saleTaxService, customerRepository, tradeAccountRepository,
            customerPhoneRepository, creditAccountRepository, supplierRepository, supplierContactRepository,
            rawPurchaseSessionRepository, rawPurchaseLineRepository,
            supplierInvoiceRepository, supplierInvoiceLineRepository,
            itemRepository, orderPadItemRepository, groceryInvoiceRepository,
            groceryInvoiceLineRepository, userRepository, branchRepository,
            stockMovementRepository, webOrderFulfillmentService,
            eventPublisher, auditEventRepository, drawoutMirrorWriter);
    }

    private static AuditEventPushRequest.AuditEventData audit(
            String id, String eventType, String severity, String category) {
        return new AuditEventPushRequest.AuditEventData(
            id, null, category, eventType, severity,
            "u1", "SYSTEM", "Asha", "user", "u1", "asha@shop.test",
            null, null, null, null, "desktop_sync", "till-1", "shift-1",
            null, null, null, "reason", "{\"k\":1}",
            Instant.parse("2026-09-28T10:00:00Z"));
    }

    private static ShiftSyncRequest requestWithOneSale(String saleId, String idempotencyKey) {
        return new ShiftSyncRequest(List.of(new ShiftSyncRequest.ShiftData(
            "shift-1",
            "branch-1",
            "till-1",
            SalesConstants.SHIFT_STATUS_OPEN,
            "owner-id",
            new BigDecimal("5000.00"),
            new BigDecimal("5000.00"),
            null,
            null,
            null,
            null,
            null,
            false,
            false,
            Instant.parse("2026-08-20T08:00:00Z"),
            null,
            null,
            List.of(new ShiftSyncRequest.SaleData(
                saleId,
                "branch-1",
                SalesConstants.SALE_STATUS_COMPLETED,
                idempotencyKey,
                new BigDecimal("1500.00"),
                null,
                "owner-id",
                "customer-1",
                Instant.parse("2026-08-20T10:00:00Z"),
                null,
                null,
                null,
                List.of(),
                List.of()
            )),
            null,
            null
        )), null, null);
    }

    @Test
    void ingestsNewSaleAndPublishesSaleCompleted() {
        when(saleRepository.findByBusinessIdAndIdempotencyKey("cloud-biz", "idem-1"))
            .thenReturn(Optional.empty());
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz"))
            .thenReturn(Optional.empty());
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz"))
            .thenReturn(Optional.empty());

        ShiftSyncAck ack = service().ingest("cloud-biz", requestWithOneSale("sale-1", "idem-1"));

        assertEquals(1, ack.salesIngested());
        assertEquals(0, ack.salesSkipped());
        // shifts.opened_by is NOT NULL on the cloud — the ingest must carry the
        // till's (remapped) opener through, or the whole batch rolls back.
        verify(shiftRepository).save(org.mockito.ArgumentMatchers.argThat(shift ->
            "owner-id".equals(((zelisline.ub.sales.domain.Shift) shift).getOpenedBy())));
        // The sale keeps the till's customer reference (customers are upserted
        // earlier in the same batch, so the sales.customer_id FK resolves).
        verify(saleRepository).save(org.mockito.ArgumentMatchers.argThat(sale ->
            "customer-1".equals(((zelisline.ub.sales.domain.Sale) sale).getCustomerId())));
        // The cloud announces the till sale to live POS/dashboard sessions.
        verify(eventPublisher).publishEvent(eq(new RealtimeBridge.SaleCompletedEvent(
            "cloud-biz", "branch-1", "sale-1", new BigDecimal("1500.00"))));
    }

    @Test
    void upsertsTillCustomersBeforeSales() {
        ShiftSyncRequest request = new ShiftSyncRequest(
            List.of(new ShiftSyncRequest.ShiftData(
                "shift-1", "branch-1", "till-1", SalesConstants.SHIFT_STATUS_OPEN,
                "owner-id", new BigDecimal("5000.00"), new BigDecimal("5000.00"),
                null, null, null, null, null, false, false,
                Instant.parse("2026-08-20T08:00:00Z"), null, null, List.of(), null, null)),
            List.of(new ShiftSyncRequest.CustomerData(
                "customer-1",
                "Jane Doe",
                "jane@example.com",
                null,
                List.of(new ShiftSyncRequest.CustomerPhoneData(
                    "phone-1", "254700111222", true)),
                new ShiftSyncRequest.CreditAccountData(
                    new BigDecimal("500.00"), BigDecimal.ZERO, 12, new BigDecimal("5000.00"), false))),
            null);
        when(customerRepository.findByIdAndBusinessIdAndDeletedAtIsNull("customer-1", "cloud-biz"))
            .thenReturn(Optional.empty());
        when(customerRepository.nextCustomerNo("cloud-biz")).thenReturn(Optional.of(4L));
        when(customerPhoneRepository.findByCustomerIdOrderByCreatedAtAsc(any()))
            .thenReturn(List.of());
        when(customerPhoneRepository.existsByBusinessIdAndPhone("cloud-biz", "254700111222"))
            .thenReturn(false);
        when(creditAccountRepository.findByCustomerIdAndBusinessId("customer-1", "cloud-biz"))
            .thenReturn(Optional.empty());

        service().ingest("cloud-biz", request);

        // New cloud customer gets the next sequential number so the portal's
        // customer numbering stays intact.
        verify(customerRepository).saveAndFlush(org.mockito.ArgumentMatchers.argThat(c ->
            "customer-1".equals(((zelisline.ub.credits.domain.Customer) c).getId())
                && Long.valueOf(5L).equals(((zelisline.ub.credits.domain.Customer) c).getCustomerNo())));
        verify(customerPhoneRepository).save(org.mockito.ArgumentMatchers.argThat(p ->
            "254700111222".equals(((zelisline.ub.credits.domain.CustomerPhone) p).getPhone())));
        // The till's authoritative balance is adopted on the cloud copy.
        verify(creditAccountRepository).save(org.mockito.ArgumentMatchers.argThat(a ->
            new BigDecimal("500.00").compareTo(
                ((zelisline.ub.credits.domain.CreditAccount) a).getBalanceOwed()) == 0));
    }

    @Test
    void skipsAlreadySeenSaleWithoutAnnouncing() {
        when(saleRepository.findByBusinessIdAndIdempotencyKey("cloud-biz", "idem-1"))
            .thenReturn(Optional.empty());
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz"))
            .thenReturn(Optional.of(org.mockito.Mockito.mock(zelisline.ub.sales.domain.Sale.class)));

        ShiftSyncAck ack = service().ingest("cloud-biz", requestWithOneSale("sale-1", "idem-1"));

        assertEquals(0, ack.salesIngested());
        assertEquals(1, ack.salesSkipped());
        verify(eventPublisher, never()).publishEvent(any(RealtimeBridge.SaleCompletedEvent.class));
    }

    @Test
    void blankTillDeviceKeyIsNormalizedToNull() {
        // A legacy shift carries no till device key — a blank value must be
        // stored as null (shared branch drawer), never as an empty string.
        ShiftSyncRequest request = new ShiftSyncRequest(
            List.of(new ShiftSyncRequest.ShiftData(
                "shift-1", "branch-1", "   ", SalesConstants.SHIFT_STATUS_OPEN,
                "owner-id", new BigDecimal("5000.00"), new BigDecimal("5000.00"),
                null, null, null, null, null, false, false,
                Instant.parse("2026-08-20T08:00:00Z"), null, null, List.of(), null, null)),
            null,
            null);
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz"))
            .thenReturn(Optional.empty());

        service().ingest("cloud-biz", request);

        verify(shiftRepository).save(org.mockito.ArgumentMatchers.argThat(shift ->
            ((zelisline.ub.sales.domain.Shift) shift).getTillDeviceKey() == null));
    }

    @Test
    void hiddenShiftFlagSurvivesTheUpload() {
        // A till that runs with shifts turned off uploads its hidden shift; the cloud must keep
        // the flag or it would show up as a real shift nobody can close.
        ShiftSyncRequest request = new ShiftSyncRequest(
            List.of(new ShiftSyncRequest.ShiftData(
                "shift-1", "branch-1", "till-1", SalesConstants.SHIFT_STATUS_OPEN,
                "owner-id", BigDecimal.ZERO, BigDecimal.ZERO,
                null, null, null, null, null, false, true,
                Instant.parse("2026-08-20T08:00:00Z"), null, null, List.of(), null, null)),
            null,
            null);
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz"))
            .thenReturn(Optional.empty());

        service().ingest("cloud-biz", request);

        verify(shiftRepository).save(org.mockito.ArgumentMatchers.argThat(shift ->
            ((zelisline.ub.sales.domain.Shift) shift).isAutoManaged()));
    }

    @Test
    void anUploadedTillShiftIsMarkedAsTheTillsCopy() {
        // ADR 0077 S4: the cloud must not sell into, close or move a till's shift.
        ShiftSyncRequest request = new ShiftSyncRequest(
            List.of(new ShiftSyncRequest.ShiftData(
                "shift-1", "branch-1", "till-1", SalesConstants.SHIFT_STATUS_OPEN,
                "owner-id", BigDecimal.ZERO, BigDecimal.ZERO,
                null, null, null, null, null, false, false,
                Instant.parse("2026-08-20T08:00:00Z"), null, null, List.of(), null, null)),
            null,
            null);
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz"))
            .thenReturn(Optional.empty());

        service().ingest("cloud-biz", request);

        verify(shiftRepository).save(org.mockito.ArgumentMatchers.argThat(shift ->
            ((zelisline.ub.sales.domain.Shift) shift).isMirrored()));
    }

    @Test
    void upsertsTillSuppliersIdPreservingly() {
        ShiftSyncRequest request = new ShiftSyncRequest(
            List.of(),
            null,
            List.of(new ShiftSyncRequest.SupplierData(
                "supplier-1",
                "Kilimanjaro Distributors",
                "SUP-001",
                "distributor",
                null,
                false,
                30,
                new BigDecimal("100000.00"),
                "active",
                null,
                null,
                null,
                "mobile_wallet",
                "254700999888",
                null,
                null,
                null,
                null,
                List.of(new ShiftSyncRequest.SupplierContactData(
                    "contact-1", "Amina", "Sales rep", "254701222333", null, true)))));
        when(supplierRepository.findByIdAndBusinessId("supplier-1", "cloud-biz"))
            .thenReturn(Optional.empty());
        when(supplierContactRepository.findBySupplierIdOrderByPrimaryContactDescNameAsc(any()))
            .thenReturn(List.of());

        ShiftSyncAck ack = service().ingest("cloud-biz", request);

        assertEquals(1, ack.suppliersIngested());
        // The cloud adopts the till's supplier id so both sides reference the
        // same directory row.
        verify(supplierRepository).saveAndFlush(org.mockito.ArgumentMatchers.argThat(s ->
            "supplier-1".equals(((zelisline.ub.suppliers.domain.Supplier) s).getId())
                && "mobile_wallet".equals(
                    ((zelisline.ub.suppliers.domain.Supplier) s).getPayoutType())));
        verify(supplierContactRepository).save(org.mockito.ArgumentMatchers.argThat(c ->
            "contact-1".equals(((zelisline.ub.suppliers.domain.SupplierContact) c).getId())
                && c.isPrimaryContact()));
    }

    private static ShiftSyncRequest requestWithOneItemSale(
            String saleId, String idempotencyKey, Instant voidedAt) {
        return new ShiftSyncRequest(List.of(new ShiftSyncRequest.ShiftData(
            "shift-1", "branch-1", "till-1", SalesConstants.SHIFT_STATUS_OPEN,
            "owner-id", new BigDecimal("5000.00"), new BigDecimal("5000.00"),
            null, null, null, null, null, false, false,
            Instant.parse("2026-08-20T08:00:00Z"), null, null,
            List.of(new ShiftSyncRequest.SaleData(
                saleId, "branch-1", SalesConstants.SALE_STATUS_COMPLETED, idempotencyKey,
                new BigDecimal("30.00"), null, "owner-id", "customer-1",
                Instant.parse("2026-08-20T10:00:00Z"), voidedAt, null, null,
                List.of(new ShiftSyncRequest.SaleItemData(
                    "line-1", 0, SaleLineKinds.ITEM, "Sugar", null, "item-1", null,
                    new BigDecimal("3"), new BigDecimal("10.00"), new BigDecimal("30.00"),
                    new BigDecimal("6.00"), new BigDecimal("18.00"), new BigDecimal("12.00"),
                    new BigDecimal("10.00"), BigDecimal.ZERO, null, null)),
                List.of())), null, null)), null, null);
    }

    @Test
    void deductsCloudStockForNewSaleItems() {
        when(saleRepository.findByBusinessIdAndIdempotencyKey("cloud-biz", "idem-1"))
            .thenReturn(Optional.empty());
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz"))
            .thenReturn(Optional.empty());
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz"))
            .thenReturn(Optional.empty());
        Item cloudItem = new Item();
        cloudItem.setId("item-1");
        cloudItem.setBusinessId("cloud-biz");
        cloudItem.setCurrentStock(new BigDecimal("10"));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "cloud-biz"))
            .thenReturn(Optional.of(cloudItem));

        service().ingest("cloud-biz", requestWithOneItemSale("sale-1", "idem-1", null));

        // The cloud mirror follows the till sale (the till is the source of truth).
        verify(itemRepository).save(argThat((Item i) ->
            new BigDecimal("7").compareTo(i.getCurrentStock()) == 0));
        verify(stockMovementRepository).save(argThat((StockMovement m) ->
            InventoryConstants.MOVEMENT_SALE.equals(m.getMovementType())
                && new BigDecimal("-3").compareTo(m.getQuantityDelta()) == 0
                && "sale-1".equals(m.getReferenceId())));
    }

    @Test
    void dropsSaleLineItemReferenceTheCloudDoesNotHold() {
        when(saleRepository.findByBusinessIdAndIdempotencyKey("cloud-biz", "idem-1"))
            .thenReturn(Optional.empty());
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz"))
            .thenReturn(Optional.empty());
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz"))
            .thenReturn(Optional.empty());
        // The item exists only on the till; the cloud has no such row.
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "cloud-biz"))
            .thenReturn(Optional.empty());

        service().ingest("cloud-biz", requestWithOneItemSale("sale-1", "idem-1", null));

        // A raw id would trip fk_si_item and roll back the whole batch.
        verify(saleItemRepository).save(argThat((SaleItem si) ->
            si.getItemId() == null && "cloud-biz".equals(si.getBusinessId())));
    }

    @Test
    void doesNotDeductCloudStockForVoidedSale() {
        when(saleRepository.findByBusinessIdAndIdempotencyKey("cloud-biz", "idem-1"))
            .thenReturn(Optional.empty());
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz"))
            .thenReturn(Optional.empty());
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz"))
            .thenReturn(Optional.empty());

        service().ingest("cloud-biz", requestWithOneItemSale("sale-1", "idem-1", Instant.now()));

        // The line's item reference is resolved (a lookup), but stock is untouched.
        verify(itemRepository, never()).save(any());
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void reconcileStockAdoptsTillCountsAndRecordsAdjustment() {
        Item item = new Item();
        item.setId("item-1");
        item.setBusinessId("cloud-biz");
        item.setCurrentStock(new BigDecimal("10"));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "cloud-biz"))
            .thenReturn(Optional.of(item));

        int adjusted = service().reconcileStock("cloud-biz",
            new zelisline.ub.desktop.api.dto.StockReconcileSnapshot(
                "branch-1",
                List.of(new zelisline.ub.desktop.api.dto.StockReconcileSnapshot.ItemStock(
                    "item-1", new BigDecimal("4")))));

        assertEquals(1, adjusted);
        // The cloud adopts the till's authoritative count...
        verify(itemRepository).save(argThat((Item i) ->
            new BigDecimal("4").compareTo(i.getCurrentStock()) == 0));
        // ...and records the delta as an auditable adjustment the till will skip.
        verify(stockMovementRepository).save(argThat((StockMovement m) ->
            SalesConstants.STOCK_REFERENCE_TYPE_DESKTOP_RECONCILE.equals(m.getReferenceType())
                && new BigDecimal("-6").compareTo(m.getQuantityDelta()) == 0));
    }

    @Test
    void aStockActionFromTheTillMovesCloudStockAndKeepsTheTillId() {
        Item item = new Item();
        item.setId("item-1");
        item.setBusinessId("cloud-biz");
        item.setName("Milk");
        item.setCurrentStock(new BigDecimal("10"));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "cloud-biz"))
            .thenReturn(Optional.of(item));
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "cloud-biz"))
            .thenReturn(Optional.of(branch("branch-1")));
        when(stockMovementRepository.findById("mv-1")).thenReturn(Optional.empty());

        InventoryMovementPushAck ack = service().ingestInventoryMovements("cloud-biz",
            new InventoryMovementPushRequest(List.of(stockAction("mv-1", InventoryConstants.REF_OPERATION,
                new BigDecimal("-2")))));

        assertEquals(List.of("mv-1"), ack.acceptedIds());
        assertTrue(ack.rejectedIds().isEmpty());
        verify(itemRepository).save(argThat((Item i) ->
            new BigDecimal("8").compareTo(i.getCurrentStock()) == 0));
        verify(stockMovementRepository).save(argThat((StockMovement m) ->
            "mv-1".equals(m.getId())
                && "cloud-biz".equals(m.getBusinessId())
                && new BigDecimal("-2").compareTo(m.getQuantityDelta()) == 0));
        verify(eventPublisher).publishEvent(any(RealtimeBridge.StockAdjustedEvent.class));
    }

    @Test
    void aStockActionAlreadyKnownToTheCloudIsAcceptedButNotAppliedTwice() {
        StockMovement known = new StockMovement();
        known.setId("mv-1");
        known.setBusinessId("cloud-biz");
        when(stockMovementRepository.findById("mv-1")).thenReturn(Optional.of(known));

        InventoryMovementPushAck ack = service().ingestInventoryMovements("cloud-biz",
            new InventoryMovementPushRequest(List.of(stockAction("mv-1", InventoryConstants.REF_OPERATION,
                new BigDecimal("-2")))));

        assertEquals(List.of("mv-1"), ack.acceptedIds());
        verify(itemRepository, never()).save(any());
        verify(stockMovementRepository, never()).save(any());
        verify(branchRepository, never()).findByIdAndBusinessIdAndDeletedAtIsNull(any(), any());
    }

    @Test
    void aStockActionIdOwnedByAnotherTenantIsRejected() {
        StockMovement foreign = new StockMovement();
        foreign.setId("mv-1");
        foreign.setBusinessId("other-biz");
        when(stockMovementRepository.findById("mv-1")).thenReturn(Optional.of(foreign));

        InventoryMovementPushAck ack = service().ingestInventoryMovements("cloud-biz",
            new InventoryMovementPushRequest(List.of(stockAction("mv-1", InventoryConstants.REF_OPERATION,
                new BigDecimal("-2")))));

        assertTrue(ack.acceptedIds().isEmpty());
        assertEquals(List.of("mv-1"), ack.rejectedIds());
        verify(itemRepository, never()).save(any());
        verify(stockMovementRepository, never()).save(any());
    }

    @Test
    void aSaleReferenceIsNotAcceptedAsAStandaloneStockAction() {
        InventoryMovementPushAck ack = service().ingestInventoryMovements("cloud-biz",
            new InventoryMovementPushRequest(List.of(stockAction("mv-1",
                SalesConstants.STOCK_REFERENCE_TYPE_SALE, new BigDecimal("-2")))));

        assertTrue(ack.acceptedIds().isEmpty());
        assertEquals(List.of("mv-1"), ack.rejectedIds());
        verify(itemRepository, never()).findByIdAndBusinessIdAndDeletedAtIsNull(any(), any());
    }

    @Test
    void anOrderPadLineFromTheTillIsUpsertedForTheOnlineList() {
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "cloud-biz"))
            .thenReturn(Optional.of(branch("branch-1")));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "cloud-biz"))
            .thenReturn(Optional.of(new User()));
        when(orderPadItemRepository.findById("op-1")).thenReturn(Optional.empty());
        Instant now = Instant.parse("2026-12-15T09:00:00Z");

        OrderPadSyncAck ack = service().ingestOrderPad("cloud-biz",
            new OrderPadSyncSnapshot(List.of(orderPadLine("op-1", now))));

        assertEquals(List.of("op-1"), ack.acceptedIds());
        assertTrue(ack.rejectedIds().isEmpty());
        verify(orderPadItemRepository).save(argThat((OrderPadItem o) ->
            "op-1".equals(o.getId())
                && "cloud-biz".equals(o.getBusinessId())
                && "branch-1".equals(o.getBranchId())
                && "Sugar".equals(o.getItemName())
                && new BigDecimal("2").compareTo(o.getQuantity()) == 0));
    }

    @Test
    void anOrderPadLineIdOwnedByAnotherTenantIsRejected() {
        OrderPadItem foreign = new OrderPadItem();
        foreign.setId("op-1");
        foreign.setBusinessId("other-biz");
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "cloud-biz"))
            .thenReturn(Optional.of(branch("branch-1")));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "cloud-biz"))
            .thenReturn(Optional.of(new User()));
        when(orderPadItemRepository.findById("op-1")).thenReturn(Optional.of(foreign));

        OrderPadSyncAck ack = service().ingestOrderPad("cloud-biz",
            new OrderPadSyncSnapshot(List.of(orderPadLine("op-1", Instant.now()))));

        assertTrue(ack.acceptedIds().isEmpty());
        assertEquals(List.of("op-1"), ack.rejectedIds());
        verify(orderPadItemRepository, never()).save(any());
    }

    @Test
    void anOrderPadLineWithAnUnknownCreatorIsRejected() {
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "cloud-biz"))
            .thenReturn(Optional.of(branch("branch-1")));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "cloud-biz"))
            .thenReturn(Optional.empty());

        OrderPadSyncAck ack = service().ingestOrderPad("cloud-biz",
            new OrderPadSyncSnapshot(List.of(orderPadLine("op-1", Instant.now()))));

        assertTrue(ack.acceptedIds().isEmpty());
        assertEquals(List.of("op-1"), ack.rejectedIds());
        verify(orderPadItemRepository, never()).save(any());
    }

    private static OrderPadSyncSnapshot.OrderPadData orderPadLine(String id, Instant now) {
        return new OrderPadSyncSnapshot.OrderPadData(
            id,
            "branch-1",
            null,
            "Sugar",
            new BigDecimal("2"),
            "for the shelf",
            false,
            null,
            null,
            "user-1",
            now,
            now,
            null
        );
    }

    @Test
    void aForwardedInvoiceFromTheTillIsAdoptedAndAnnounced() {
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "cloud-biz"))
            .thenReturn(Optional.of(branch("branch-1")));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "cloud-biz"))
            .thenReturn(Optional.of(new User()));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "cloud-biz"))
            .thenReturn(Optional.of(new Item()));
        when(groceryInvoiceRepository.findByBarcodeCode("BC-inv-1")).thenReturn(Optional.empty());
        when(groceryInvoiceRepository.findById("inv-1")).thenReturn(Optional.empty());
        when(groceryInvoiceLineRepository.findByInvoiceIdOrderByLineIndex("inv-1"))
            .thenReturn(List.of());

        var ack = service().ingestGroceryInvoices("cloud-biz",
            new GroceryInvoiceSyncSnapshot(List.of(groceryInvoice("inv-1", "pending_payment", null))));

        assertEquals(List.of("inv-1"), ack.acceptedIds());
        verify(groceryInvoiceRepository).save(argThat((GroceryInvoice i) ->
            "inv-1".equals(i.getId())
                && "cloud-biz".equals(i.getBusinessId())
                && "pending_payment".equals(i.getStatus())));
        verify(groceryInvoiceLineRepository).saveAll(any());
        verify(eventPublisher).publishEvent(any(RealtimeBridge.GroceryInvoiceCreatedEvent.class));
    }

    @Test
    void aLatePendingCopyCannotReopenATerminalForwardedInvoice() {
        GroceryInvoice paid = new GroceryInvoice();
        paid.setId("inv-1");
        paid.setBusinessId("cloud-biz");
        paid.setStatus("paid");
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "cloud-biz"))
            .thenReturn(Optional.of(branch("branch-1")));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "cloud-biz"))
            .thenReturn(Optional.of(new User()));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "cloud-biz"))
            .thenReturn(Optional.of(new Item()));
        when(groceryInvoiceRepository.findByBarcodeCode("BC-inv-1")).thenReturn(Optional.of(paid));
        when(groceryInvoiceRepository.findById("inv-1")).thenReturn(Optional.of(paid));

        var ack = service().ingestGroceryInvoices("cloud-biz",
            new GroceryInvoiceSyncSnapshot(List.of(groceryInvoice("inv-1", "pending_payment", null))));

        assertEquals(List.of("inv-1"), ack.acceptedIds());
        verify(groceryInvoiceRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(RealtimeBridge.GroceryInvoiceCreatedEvent.class));
    }

    @Test
    void aForwardedInvoiceOwnedByAnotherBusinessIsRejected() {
        GroceryInvoice foreign = new GroceryInvoice();
        foreign.setId("inv-1");
        foreign.setBusinessId("other-biz");
        foreign.setStatus("pending_payment");
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "cloud-biz"))
            .thenReturn(Optional.of(branch("branch-1")));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "cloud-biz"))
            .thenReturn(Optional.of(new User()));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "cloud-biz"))
            .thenReturn(Optional.of(new Item()));
        when(groceryInvoiceRepository.findByBarcodeCode("BC-inv-1")).thenReturn(Optional.empty());
        when(groceryInvoiceRepository.findById("inv-1")).thenReturn(Optional.of(foreign));

        var ack = service().ingestGroceryInvoices("cloud-biz",
            new GroceryInvoiceSyncSnapshot(List.of(groceryInvoice("inv-1", "pending_payment", null))));

        assertEquals(List.of("inv-1"), ack.rejectedIds());
        verify(groceryInvoiceRepository, never()).save(any());
    }

    @Test
    void aPaidForwardedInvoiceWithoutItsCloudSaleIsRejected() {
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "cloud-biz"))
            .thenReturn(Optional.of(branch("branch-1")));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "cloud-biz"))
            .thenReturn(Optional.of(new User()));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "cloud-biz"))
            .thenReturn(Optional.of(new Item()));
        when(groceryInvoiceRepository.findByBarcodeCode("BC-inv-1")).thenReturn(Optional.empty());
        when(groceryInvoiceRepository.findById("inv-1")).thenReturn(Optional.empty());
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.empty());

        var ack = service().ingestGroceryInvoices("cloud-biz",
            new GroceryInvoiceSyncSnapshot(List.of(groceryInvoice("inv-1", "paid", "sale-1"))));

        assertEquals(List.of("inv-1"), ack.rejectedIds());
        verify(groceryInvoiceRepository, never()).save(any());
    }

    private static GroceryInvoiceSyncSnapshot.InvoiceData groceryInvoice(
            String id, String status, String saleId) {
        Instant now = Instant.parse("2026-12-15T09:00:00Z");
        return new GroceryInvoiceSyncSnapshot.InvoiceData(
            id,
            "branch-1",
            status,
            "BC-" + id,
            new BigDecimal("10"),
            new BigDecimal("10"),
            "user-1",
            null,
            null,
            null,
            "paid".equals(status) ? "user-1" : null,
            "paid".equals(status) ? now : null,
            saleId,
            null,
            null,
            null,
            Instant.parse("2026-12-16T09:00:00Z"),
            null,
            null,
            null,
            null,
            now,
            now,
            List.of(new GroceryInvoiceSyncSnapshot.LineData(
                "line-1",
                "item-1",
                "Sugar",
                0,
                new BigDecimal("1"),
                "each",
                new BigDecimal("10"),
                new BigDecimal("10")))
        );
    }

    private static Branch branch(String id) {
        Branch b = new Branch();
        b.setId(id);
        b.setBusinessId("cloud-biz");
        return b;
    }

    private static InventoryMovementPushRequest.StockAction stockAction(
            String id, String referenceType, BigDecimal delta) {
        return new InventoryMovementPushRequest.StockAction(
            id,
            "item-1",
            "branch-1",
            "adjustment",
            referenceType,
            "op-1",
            delta,
            new BigDecimal("2.00"),
            "count correction",
            null,
            "Stock-take result"
        );
    }

    private static WebOrderSyncSnapshot.OrderData webOrder(String id) {
        return new WebOrderSyncSnapshot.OrderData(
            id, null, "online", "branch-1", "paid", "dispatched",
            "KES", new BigDecimal("1500.00"), "Jane", "254700111222", null, null,
            null, null, null, null, null, null);
    }

    @Test
    void webOrderConfirmationsReportOnlyProcessedIds() {
        when(webOrderFulfillmentService.advance("cloud-biz", "order-ok", "dispatched"))
            .thenReturn(null);
        when(webOrderFulfillmentService.advance("cloud-biz", "order-bad", "dispatched"))
            .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "illegal transition"));

        WebOrderSyncAck ack = service().ingestWebOrders(
            "cloud-biz", new WebOrderSyncSnapshot(List.of(webOrder("order-ok"), webOrder("order-bad"))));

        assertEquals(1, ack.confirmationsApplied());
        assertEquals(1, ack.confirmationsSkipped());
        // Both may be stamped: applied, and permanently un-appliable. The till
        // stops retrying the illegal one instead of letting it wedge the queue.
        assertTrue(ack.processedOrderIds().containsAll(List.of("order-ok", "order-bad")));
    }

    @Test
    void webOrderTransientFailureFailsTheBatchForRetry() {
        when(webOrderFulfillmentService.advance(any(), any(), any()))
            .thenThrow(new RuntimeException("database unreachable"));

        // A transient failure must not be reported as processed, or the till
        // would stamp the confirmation and drop it forever.
        assertThrows(ResponseStatusException.class, () -> service().ingestWebOrders(
            "cloud-biz", new WebOrderSyncSnapshot(List.of(webOrder("order-ok")))));
    }

    @Test
    void auditEventsAreIngestedUnderTheSessionBusiness() {
        when(auditEventRepository.findAllById(any())).thenReturn(List.of());

        AuditEventPushAck ack = service().ingestAuditEvents("cloud-biz",
            new AuditEventPushRequest(List.of(
                audit("e1", "staff.pin_kept_local", "WARN", "STAFF"),
                audit("e2", "sale.completed", "INFO", "SALES"))));

        assertEquals(2, ack.ingested());
        assertEquals(0, ack.skipped());
        ArgumentCaptor<AuditEvent> saved = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditEventRepository, times(2)).save(saved.capture());
        // The provided businessId wins over whatever the payload carried.
        assertThat(saved.getAllValues()).allSatisfy(e ->
            assertEquals("cloud-biz", e.getBusinessId()));
        AuditEvent first = saved.getAllValues().get(0);
        assertEquals(AuditEventCategory.STAFF, first.getCategory());
        assertEquals(AuditEventSeverity.WARN, first.getSeverity());
        assertEquals(AuditEventActorType.SYSTEM, first.getActorType());
        assertEquals("desktop_sync", first.getSource());
        assertEquals(Instant.parse("2026-09-28T10:00:00Z"), first.getCreatedAt());
    }

    @Test
    void auditEventsAlreadyOnTheCloudAreSkipped() {
        AuditEvent existing = new AuditEvent();
        existing.setId("e1");
        when(auditEventRepository.findAllById(any())).thenReturn(List.of(existing));

        AuditEventPushAck ack = service().ingestAuditEvents("cloud-biz",
            new AuditEventPushRequest(List.of(
                audit("e1", "sale.completed", "INFO", "SALES"),
                audit("e2", "sale.completed", "INFO", "SALES"))));

        assertEquals(1, ack.ingested());
        assertEquals(1, ack.skipped());
        verify(auditEventRepository, times(1)).save(any(AuditEvent.class));
    }

    @Test
    void unparseableAuditEventIsSkippedNotFatal() {
        when(auditEventRepository.findAllById(any())).thenReturn(List.of());

        AuditEventPushAck ack = service().ingestAuditEvents("cloud-biz",
            new AuditEventPushRequest(List.of(
                audit("e1", "sale.completed", "NOT_A_SEVERITY", "SALES"),
                audit("e2", "", "INFO", "SALES"),
                audit("e3", "sale.completed", "INFO", "SALES"))));

        // A bad row is dropped instead of wedging the queue on every retry.
        assertEquals(1, ack.ingested());
        assertEquals(2, ack.skipped());
        verify(auditEventRepository, times(1)).save(any(AuditEvent.class));
    }

    private static zelisline.ub.desktop.api.dto.SupplySyncSnapshot supplyWithInvoiceCreatedAt(Instant createdAt) {
        var invoice = new zelisline.ub.desktop.api.dto.SupplySyncSnapshot.InvoiceData(
            "inv-1", "PB-0001", java.time.LocalDate.of(2026, 8, 20), null,
            new BigDecimal("1500.00"), BigDecimal.ZERO, new BigDecimal("1500.00"),
            "posted", null, List.of(), createdAt);
        return new zelisline.ub.desktop.api.dto.SupplySyncSnapshot(List.of(
            new zelisline.ub.desktop.api.dto.SupplySyncSnapshot.SupplyData(
                "session-1", "supplier-1", "branch-1", Instant.parse("2026-08-20T07:00:00Z"),
                "posted", null, null, List.of(), invoice)));
    }

    @Test
    void ingestedSupplierInvoiceKeepsTheTillCreationTime() {
        Instant recordedAtTill = Instant.parse("2026-08-20T07:30:00Z");

        var ack = service().ingestSupplies("cloud-biz", supplyWithInvoiceCreatedAt(recordedAtTill));

        assertEquals(1, ack.sessionsIngested());
        verify(supplierInvoiceRepository).save(argThat(inv ->
            "inv-1".equals(inv.getId()) && recordedAtTill.equals(inv.getCreatedAt())));
    }

    @Test
    void ingestedSupplierInvoiceIgnoresAFutureTillCreationTime() {
        // A till with a clock in the future must not date the bill ahead of now;
        // the entity's @PrePersist default (now) applies instead.
        Instant future = Instant.now().plus(java.time.Duration.ofDays(2));

        service().ingestSupplies("cloud-biz", supplyWithInvoiceCreatedAt(future));

        verify(supplierInvoiceRepository).save(argThat(inv ->
            "inv-1".equals(inv.getId()) && inv.getCreatedAt() == null));
    }

    // ── ADR 0072: drawouts and till-side sale changes ──────────────────────

    private static ShiftSyncRequest requestWithSale(
            String status, Instant voidedAt, String voidNotes, BigDecimal refundedTotal,
            List<zelisline.ub.desktop.api.dto.DrawoutSyncData> drawouts) {
        return new ShiftSyncRequest(List.of(new ShiftSyncRequest.ShiftData(
            "shift-1", "branch-1", "till-1", SalesConstants.SHIFT_STATUS_OPEN,
            "owner-id", new BigDecimal("5000.00"), new BigDecimal("4750.00"),
            null, null, null, null, null, false, false,
            Instant.parse("2026-08-20T08:00:00Z"), null, null,
            List.of(new ShiftSyncRequest.SaleData(
                "sale-1", "branch-1", status, "idem-1",
                new BigDecimal("1500.00"), null, "owner-id", null,
                Instant.parse("2026-08-20T10:00:00Z"), voidedAt, voidNotes, refundedTotal,
                List.of(), List.of())),
            drawouts, null)), null, null);
    }

    private static zelisline.ub.sales.domain.Sale existingSale(String status) {
        zelisline.ub.sales.domain.Sale sale = new zelisline.ub.sales.domain.Sale();
        sale.setId("sale-1");
        sale.setBusinessId("cloud-biz");
        sale.setStatus(status);
        sale.setRefundedTotal(BigDecimal.ZERO);
        return sale;
    }

    @Test
    void ingestedShiftUpsertsItsDrawouts() {
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz")).thenReturn(Optional.empty());
        var drawout = new zelisline.ub.desktop.api.dto.DrawoutSyncData(
            "d-1", "EXPENSE", new BigDecimal("250.00"), "Tea", "Mama", null, null,
            "APPROVED", 1, "owner-id", null, null, null, null, null,
            Instant.parse("2026-08-20T09:00:00Z"));
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz"))
            .thenReturn(Optional.of(existingSale(SalesConstants.SALE_STATUS_COMPLETED)));

        service().ingest("cloud-biz", requestWithSale(
            SalesConstants.SALE_STATUS_COMPLETED, null, null, null, List.of(drawout)));

        verify(drawoutMirrorWriter).upsert(eq("cloud-biz"),
            argThat((zelisline.ub.sales.domain.Shift s) -> "shift-1".equals(s.getId())
                && "cloud-biz".equals(s.getBusinessId())),
            eq(List.of(drawout)));
    }

    @Test
    void tillVoidOfAnUploadedSaleIsCarriedAcross() {
        var known = existingSale(SalesConstants.SALE_STATUS_COMPLETED);
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.of(known));
        Instant voidedAt = Instant.parse("2026-08-20T11:00:00Z");

        ShiftSyncAck ack = service().ingest("cloud-biz", requestWithSale(
            SalesConstants.SALE_STATUS_VOIDED, voidedAt, "wrong item", null, null));

        assertEquals(0, ack.salesIngested());
        assertEquals(1, ack.salesSkipped());
        assertEquals(SalesConstants.SALE_STATUS_VOIDED, known.getStatus());
        assertEquals(voidedAt, known.getVoidedAt());
        assertEquals("wrong item", known.getVoidNotes());
        verify(saleRepository).save(known);
        // Never re-inserted, never re-announced, lines untouched.
        verify(saleItemRepository, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(RealtimeBridge.SaleCompletedEvent.class));
    }

    @Test
    void staleCompletedReSendNeverUnVoids() {
        var known = existingSale(SalesConstants.SALE_STATUS_VOIDED);
        Instant voidedAt = Instant.parse("2026-08-20T11:00:00Z");
        known.setVoidedAt(voidedAt);
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.of(known));

        service().ingest("cloud-biz", requestWithSale(
            SalesConstants.SALE_STATUS_COMPLETED, null, null, BigDecimal.ZERO, null));

        assertEquals(SalesConstants.SALE_STATUS_VOIDED, known.getStatus());
        assertEquals(voidedAt, known.getVoidedAt());
        verify(saleRepository, never()).save(any());
    }

    @Test
    void refundedTotalOnlyGrows() {
        var known = existingSale(SalesConstants.SALE_STATUS_COMPLETED);
        known.setRefundedTotal(new BigDecimal("500.00"));
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.of(known));

        // Lower total from a stale re-send: ignored.
        service().ingest("cloud-biz", requestWithSale(
            SalesConstants.SALE_STATUS_COMPLETED, null, null, new BigDecimal("200.00"), null));
        assertEquals(0, new BigDecimal("500.00").compareTo(known.getRefundedTotal()));
        verify(saleRepository, never()).save(any());

        // Higher total: adopted.
        service().ingest("cloud-biz", requestWithSale(
            SalesConstants.SALE_STATUS_REFUNDED, null, null, new BigDecimal("1500.00"), null));
        assertEquals(0, new BigDecimal("1500.00").compareTo(known.getRefundedTotal()));
        assertEquals(SalesConstants.SALE_STATUS_REFUNDED, known.getStatus());
        verify(saleRepository).save(known);
    }

    @Test
    void saleIdOfAnotherBusinessIsNotFoundAndTakesTheInsertPath() {
        // The lookup is scoped by business, so another tenant's row is invisible:
        // the change path is not taken and the sale goes down the normal insert
        // path (a real database would then refuse the duplicate primary key).
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.empty());
        when(saleRepository.findByBusinessIdAndIdempotencyKey("cloud-biz", "idem-1")).thenReturn(Optional.empty());
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz")).thenReturn(Optional.empty());

        ShiftSyncAck ack = service().ingest("cloud-biz", requestWithSale(
            SalesConstants.SALE_STATUS_VOIDED, Instant.parse("2026-08-20T11:00:00Z"), null, null, null));

        assertEquals(1, ack.salesIngested());
        verify(saleRepository, never()).findById(any());
        verify(saleRepository).save(argThat((zelisline.ub.sales.domain.Sale s) ->
            "sale-1".equals(s.getId()) && "cloud-biz".equals(s.getBusinessId())));
    }

    private static ShiftSyncRequest shiftOnly(String tillKey, String status) {
        return new ShiftSyncRequest(List.of(new ShiftSyncRequest.ShiftData(
            "shift-1", "branch-1", tillKey, status,
            "owner-id", new BigDecimal("5000.00"), new BigDecimal("5000.00"),
            new BigDecimal("5000.00"), BigDecimal.ZERO, null, null, null, false, false,
            Instant.parse("2026-08-20T08:00:00Z"), Instant.parse("2026-08-20T18:00:00Z"), null,
            List.of(), List.of(new zelisline.ub.desktop.api.dto.DrawoutSyncData(
                "d-1", "EXPENSE", new BigDecimal("250.00"), null, null, null, null,
                "APPROVED", 1, "owner-id", null, null, null, null, null, null)),
            null)), null, null);
    }

    @Test
    void tillsCopyOfAnOnlineShiftIsIgnored() {
        service().ingest("cloud-biz", shiftOnly("cloud:shared", SalesConstants.SHIFT_STATUS_CLOSED));

        verify(shiftRepository, never()).save(any());
        verifyNoInteractions(drawoutMirrorWriter);
    }

    @Test
    void shiftWithAnUnknownStatusIsIgnored() {
        service().ingest("cloud-biz", shiftOnly("till-1", "open_remote"));
        service().ingest("cloud-biz", shiftOnly("till-1", SalesConstants.SHIFT_STATUS_RECONCILED));

        verify(shiftRepository, never()).save(any());
        verifyNoInteractions(drawoutMirrorWriter);
    }

    @Test
    void aShiftClosedOnlineStaysClosedWhenTheTillStillHasItOpen() {
        zelisline.ub.sales.domain.Shift cloud = new zelisline.ub.sales.domain.Shift();
        cloud.setId("shift-1");
        cloud.setBusinessId("cloud-biz");
        cloud.setStatus(SalesConstants.SHIFT_STATUS_CLOSED);
        cloud.setClosedBy("owner-id");
        cloud.setCountedClosingCash(new BigDecimal("1000.00"));
        cloud.setClosingNotes("Voided from Shifts.");
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz")).thenReturn(Optional.of(cloud));

        service().ingest("cloud-biz", shiftOnly("till-1", SalesConstants.SHIFT_STATUS_OPEN));

        assertEquals(SalesConstants.SHIFT_STATUS_CLOSED, cloud.getStatus());
        assertEquals(0, new BigDecimal("1000.00").compareTo(cloud.getCountedClosingCash()));
        assertEquals("Voided from Shifts.", cloud.getClosingNotes());
        verify(shiftRepository, never()).save(any());
        verifyNoInteractions(drawoutMirrorWriter);
    }

    @Test
    void aTillThatClosedItsOwnShiftCanStillReuploadThatClose() {
        zelisline.ub.sales.domain.Shift cloud = new zelisline.ub.sales.domain.Shift();
        cloud.setId("shift-1");
        cloud.setBusinessId("cloud-biz");
        cloud.setStatus(SalesConstants.SHIFT_STATUS_CLOSED);
        cloud.setCountedClosingCash(new BigDecimal("900.00"));
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz")).thenReturn(Optional.of(cloud));

        service().ingest("cloud-biz", shiftOnly("till-1", SalesConstants.SHIFT_STATUS_OPEN));

        assertEquals(SalesConstants.SHIFT_STATUS_OPEN, cloud.getStatus());
        verify(shiftRepository).save(cloud);
    }

    @Test
    void reconciledShiftStaysReconciledWhenTheTillReSendsIt() {
        zelisline.ub.sales.domain.Shift cloud = new zelisline.ub.sales.domain.Shift();
        cloud.setId("shift-1");
        cloud.setBusinessId("cloud-biz");
        cloud.setStatus(SalesConstants.SHIFT_STATUS_RECONCILED);
        when(shiftRepository.findByIdAndBusinessId("shift-1", "cloud-biz")).thenReturn(Optional.of(cloud));

        service().ingest("cloud-biz", shiftOnly("till-1", SalesConstants.SHIFT_STATUS_CLOSED));

        assertEquals(SalesConstants.SHIFT_STATUS_RECONCILED, cloud.getStatus());
        verify(shiftRepository).save(cloud);
    }

    @Test
    void refundCarriesNoVoidTime() {
        var known = existingSale(SalesConstants.SALE_STATUS_COMPLETED);
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.of(known));

        service().ingest("cloud-biz", requestWithSale(
            SalesConstants.SALE_STATUS_REFUNDED, Instant.parse("2026-08-20T11:00:00Z"), "odd",
            new BigDecimal("1500.00"), null));

        assertEquals(SalesConstants.SALE_STATUS_REFUNDED, known.getStatus());
        assertNull(known.getVoidedAt());
        assertNull(known.getVoidNotes());
    }

    @Test
    void completedReSendWithAVoidTimeDoesNotStampIt() {
        var known = existingSale(SalesConstants.SALE_STATUS_COMPLETED);
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.of(known));

        service().ingest("cloud-biz", requestWithSale(
            SalesConstants.SALE_STATUS_COMPLETED, Instant.parse("2026-08-20T11:00:00Z"), "odd", null, null));

        assertNull(known.getVoidedAt());
        verify(saleRepository, never()).save(any());
    }

    // ── Payment corrections from the till ─────────────────────────────────

    private static ShiftSyncRequest requestWithPayments(
            BigDecimal cashReceived, List<ShiftSyncRequest.SalePaymentData> payments) {
        return new ShiftSyncRequest(List.of(new ShiftSyncRequest.ShiftData(
            "shift-1", "branch-1", "till-1", SalesConstants.SHIFT_STATUS_OPEN,
            "owner-id", new BigDecimal("5000.00"), new BigDecimal("5000.00"),
            null, null, null, null, null, false, false,
            Instant.parse("2026-08-20T08:00:00Z"), null, null,
            List.of(new ShiftSyncRequest.SaleData(
                "sale-1", "branch-1", SalesConstants.SALE_STATUS_COMPLETED, "idem-1",
                new BigDecimal("1500.00"), cashReceived, "owner-id", null,
                Instant.parse("2026-08-20T10:00:00Z"), null, null, null,
                List.of(), payments)),
            null, null)), null, null);
    }

    private static zelisline.ub.sales.domain.SalePayment storedPayment(
            String id, String method, String amount, String reference) {
        var p = new zelisline.ub.sales.domain.SalePayment();
        p.setId(id);
        p.setSaleId("sale-1");
        p.setMethod(method);
        p.setAmount(new BigDecimal(amount));
        p.setReference(reference);
        p.setSortOrder(0);
        return p;
    }

    @Test
    void tillCorrectionFromCashToMpesaReplacesThePayments() {
        var known = existingSale(SalesConstants.SALE_STATUS_COMPLETED);
        known.setCashReceived(new BigDecimal("1500.00"));
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.of(known));
        when(salePaymentRepository.findBySaleIdOrderBySortOrderAsc("sale-1"))
            .thenReturn(List.of(storedPayment("pay-1", "CASH", "1500.00", null)));

        service().ingest("cloud-biz", requestWithPayments(null, List.of(
            new ShiftSyncRequest.SalePaymentData("pay-2", "MPESA", new BigDecimal("1500"), "QKX1", 0))));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(salePaymentRepository, saleRepository);
        order.verify(salePaymentRepository).deleteBySaleId("sale-1");
        order.verify(salePaymentRepository).flush();
        order.verify(salePaymentRepository).save(argThat((zelisline.ub.sales.domain.SalePayment p) ->
            "pay-2".equals(p.getId()) && "sale-1".equals(p.getSaleId()) && "MPESA".equals(p.getMethod())
                && "QKX1".equals(p.getReference())
                && new BigDecimal("1500").compareTo(p.getAmount()) == 0));
        order.verify(saleRepository).save(known);
        assertNull(known.getCashReceived());
        assertEquals(SalesConstants.SALE_STATUS_COMPLETED, known.getStatus());
        verify(eventPublisher, never()).publishEvent(any(RealtimeBridge.SaleCompletedEvent.class));
    }

    @Test
    void identicalPaymentsAreLeftAlone() {
        var known = existingSale(SalesConstants.SALE_STATUS_COMPLETED);
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.of(known));
        // Same tender: amount differs only in scale, blank reference counts as none.
        when(salePaymentRepository.findBySaleIdOrderBySortOrderAsc("sale-1"))
            .thenReturn(List.of(storedPayment("pay-1", "CASH", "1500.00", "")));

        service().ingest("cloud-biz", requestWithPayments(new BigDecimal("1500.00"), List.of(
            new ShiftSyncRequest.SalePaymentData("pay-1", "CASH", new BigDecimal("1500"), null, 0))));

        verify(salePaymentRepository, never()).deleteBySaleId(any());
        verify(salePaymentRepository, never()).save(any());
        verify(saleRepository, never()).save(any());
    }

    @Test
    void absentPaymentsFromAnOlderBuildAreLeftAlone() {
        var known = existingSale(SalesConstants.SALE_STATUS_COMPLETED);
        when(saleRepository.findByIdAndBusinessId("sale-1", "cloud-biz")).thenReturn(Optional.of(known));

        service().ingest("cloud-biz", requestWithPayments(null, null));

        verify(salePaymentRepository, never()).findBySaleIdOrderBySortOrderAsc(any());
        verify(salePaymentRepository, never()).deleteBySaleId(any());
        verify(saleRepository, never()).save(any());
    }
}
