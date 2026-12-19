package zelisline.ub.desktop.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.grocery.domain.GroceryInvoice;
import zelisline.ub.grocery.domain.GroceryInvoiceLine;
import zelisline.ub.grocery.repository.GroceryInvoiceLineRepository;
import zelisline.ub.grocery.repository.GroceryInvoiceRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.platform.realtime.RealtimeBridge;
import zelisline.ub.sales.repository.SaleRepository;
import zelisline.ub.tenancy.repository.BranchRepository;

class DesktopGroceryInvoiceSyncServiceTest {

    private final GroceryInvoiceRepository invoiceRepository = mock(GroceryInvoiceRepository.class);
    private final GroceryInvoiceLineRepository lineRepository = mock(GroceryInvoiceLineRepository.class);
    private final BranchRepository branchRepository = mock(BranchRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final ItemRepository itemRepository = mock(ItemRepository.class);
    private final SaleRepository saleRepository = mock(SaleRepository.class);
    private final CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);
    private final DesktopGroceryInvoiceCursor cursorService = mock(DesktopGroceryInvoiceCursor.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
    private final RestClient.Builder restClientBuilder = RestClient.builder();
    private MockRestServiceServer server;

    private DesktopGroceryInvoiceSyncService service;

    @BeforeEach
    void setUp() {
        server = MockRestServiceServer.bindTo(restClientBuilder).build();
        when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
        service = new DesktopGroceryInvoiceSyncService(
            invoiceRepository, lineRepository, branchRepository, userRepository,
            itemRepository, saleRepository, cloudSyncSession, cursorService,
            restClientBuilder, transactionTemplate, eventPublisher);
        ReflectionTestUtils.setField(service, "desktopBusinessId", "local-biz");
    }

    @Test
    void pullsAWebForwardedInvoiceAndAnnouncesItToTheDesktopCashier() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(cursorService.load()).thenReturn(Optional.empty());
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.tenancy.domain.Branch()));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.identity.domain.User()));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.catalog.domain.Item()));
        when(invoiceRepository.findById("inv-1")).thenReturn(Optional.empty());
        when(invoiceRepository.findByBarcodeCode("BC-1")).thenReturn(Optional.empty());
        when(invoiceRepository.findUnsyncedForDesktop(eq("local-biz"), any())).thenReturn(List.of());
        when(lineRepository.findByInvoiceIdOrderByLineIndex("inv-1")).thenReturn(List.of());
        server.expect(requestTo(containsString("/api/v1/desktop/sync/grocery-invoices")))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("""
                {"invoices":[{"id":"inv-1","branchId":"branch-1","status":"pending_payment",
                "barcodeCode":"BC-1","subtotal":10,"grandTotal":10,"createdBy":"user-1",
                "expiresAt":"2026-12-16T09:00:00Z","createdAt":"2026-12-15T09:00:00Z",
                "updatedAt":"2026-12-15T09:00:00Z","lines":[{"id":"line-1","itemId":"item-1",
                "itemName":"Sugar","lineIndex":0,"quantity":1,"unitName":"each",
                "unitPrice":10,"lineTotal":10}]}]}
                """, MediaType.APPLICATION_JSON));

        DesktopGroceryInvoiceSyncService.Result result = service.sync();

        assertThat(result.pulled()).isEqualTo(1);
        ArgumentCaptor<GroceryInvoice> saved = ArgumentCaptor.forClass(GroceryInvoice.class);
        verify(invoiceRepository).save(saved.capture());
        assertThat(saved.getValue().getBarcodeCode()).isEqualTo("BC-1");
        assertThat(saved.getValue().getCloudSyncedAt()).isNotNull();
        verify(lineRepository).saveAll(any());
        verify(eventPublisher).publishEvent(any(RealtimeBridge.GroceryInvoiceCreatedEvent.class));
        verify(cursorService).save(any());
        server.verify();
    }

    @Test
    void aTerminalCloudPaymentOverridesADirtyLocalPendingCopy() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(cursorService.load()).thenReturn(Optional.empty());
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.tenancy.domain.Branch()));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.identity.domain.User()));
        when(itemRepository.findByIdAndBusinessIdAndDeletedAtIsNull("item-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.catalog.domain.Item()));
        when(invoiceRepository.findById("inv-1")).thenReturn(Optional.of(localInvoice()));
        when(invoiceRepository.findByBarcodeCode("BC-1")).thenReturn(Optional.empty());
        when(invoiceRepository.findUnsyncedForDesktop(eq("local-biz"), any())).thenReturn(List.of());
        when(saleRepository.findByIdAndBusinessId("sale-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.sales.domain.Sale()));
        when(lineRepository.findByInvoiceIdOrderByLineIndex("inv-1")).thenReturn(List.of());
        server.expect(requestTo(containsString("/api/v1/desktop/sync/grocery-invoices")))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("""
                {"invoices":[{"id":"inv-1","branchId":"branch-1","status":"paid",
                "barcodeCode":"BC-1","subtotal":10,"grandTotal":10,"createdBy":"user-1",
                "paidBy":"user-1","paidAt":"2026-12-15T10:00:00Z","saleId":"sale-1",
                "expiresAt":"2026-12-16T09:00:00Z","createdAt":"2026-12-15T09:00:00Z",
                "updatedAt":"2026-12-15T10:00:00Z","lines":[{"id":"line-1","itemId":"item-1",
                "itemName":"Sugar","lineIndex":0,"quantity":1,"unitName":"each",
                "unitPrice":10,"lineTotal":10}]}]}
                """, MediaType.APPLICATION_JSON));

        DesktopGroceryInvoiceSyncService.Result result = service.sync();

        assertThat(result.pulled()).isEqualTo(1);
        ArgumentCaptor<GroceryInvoice> saved = ArgumentCaptor.forClass(GroceryInvoice.class);
        verify(invoiceRepository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo("paid");
        assertThat(saved.getValue().getSaleId()).isEqualTo("sale-1");
        verify(eventPublisher).publishEvent(any(RealtimeBridge.GroceryInvoicePaidEvent.class));
        server.verify();
    }

    @Test
    void pullsLocalChangeToTheCloudAndStampsIt() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(cursorService.load()).thenReturn(Optional.of(
            new DesktopGroceryInvoiceCursor.Cursor(Instant.parse("2026-12-15T09:00:00Z"), "")));
        GroceryInvoice local = localInvoice();
        GroceryInvoiceLine line = new GroceryInvoiceLine();
        line.setId("line-1");
        line.setBusinessId("local-biz");
        line.setInvoiceId("inv-1");
        line.setItemId("item-1");
        line.setItemName("Sugar");
        line.setLineIndex(0);
        line.setQuantity(BigDecimal.ONE);
        line.setUnitName("each");
        line.setUnitPrice(new BigDecimal("10"));
        line.setLineTotal(new BigDecimal("10"));
        when(invoiceRepository.findUnsyncedForDesktop(eq("local-biz"), any()))
            .thenReturn(List.of(local));
        when(lineRepository.findByInvoiceIdOrderByLineIndex("inv-1")).thenReturn(List.of(line));
        server.expect(requestTo(containsString("/api/v1/desktop/sync/grocery-invoices")))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("{\"invoices\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://shop.test/api/v1/desktop/sync/grocery-invoices"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess("""
                {"acceptedIds":["inv-1"],"rejectedIds":[]}
                """, MediaType.APPLICATION_JSON));

        DesktopGroceryInvoiceSyncService.Result result = service.sync();

        assertThat(result.pushed()).isEqualTo(1);
        ArgumentCaptor<GroceryInvoice> saved = ArgumentCaptor.forClass(GroceryInvoice.class);
        verify(invoiceRepository).save(saved.capture());
        assertThat(saved.getValue().getCloudSyncedAt()).isNotNull();
        server.verify();
    }

    private static GroceryInvoice localInvoice() {
        GroceryInvoice inv = new GroceryInvoice();
        inv.setId("inv-1");
        inv.setBusinessId("local-biz");
        inv.setBranchId("branch-1");
        inv.setStatus("pending_payment");
        inv.setBarcodeCode("BC-1");
        inv.setSubtotal(new BigDecimal("10"));
        inv.setGrandTotal(new BigDecimal("10"));
        inv.setCreatedBy("user-1");
        inv.setExpiresAt(Instant.parse("2026-12-16T09:00:00Z"));
        inv.setCreatedAt(Instant.parse("2026-12-15T09:00:00Z"));
        inv.setUpdatedAt(Instant.parse("2026-12-15T09:00:00Z"));
        return inv;
    }

    private static CloudSyncSession.Session session() {
        return new CloudSyncSession.Session(
            "https://shop.test", "cloud-biz", "cloud-token", "refresh-token",
            null, List.of(), null, null, null, null, null);
    }
}
