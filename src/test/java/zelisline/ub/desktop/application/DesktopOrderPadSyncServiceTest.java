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

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import zelisline.ub.catalog.repository.ItemRepository;
import zelisline.ub.identity.repository.UserRepository;
import zelisline.ub.inventory.domain.OrderPadItem;
import zelisline.ub.inventory.repository.OrderPadItemRepository;
import zelisline.ub.tenancy.repository.BranchRepository;

class DesktopOrderPadSyncServiceTest {

    private final OrderPadItemRepository orderPadItemRepository = mock(OrderPadItemRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final BranchRepository branchRepository = mock(BranchRepository.class);
    private final ItemRepository itemRepository = mock(ItemRepository.class);
    private final CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);
    private final DesktopOrderPadCursor cursorService = mock(DesktopOrderPadCursor.class);
    private final RestClient.Builder restClientBuilder = RestClient.builder();
    private MockRestServiceServer server;

    private DesktopOrderPadSyncService service;

    @BeforeEach
    void setUp() {
        server = MockRestServiceServer.bindTo(restClientBuilder).build();
        service = new DesktopOrderPadSyncService(
            orderPadItemRepository, userRepository, branchRepository, itemRepository,
            cloudSyncSession, cursorService, restClientBuilder);
        ReflectionTestUtils.setField(service, "desktopBusinessId", "local-biz");
    }

    @Test
    void pullsCloudOrderPadLinesAndStampsThemClean() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(cursorService.load()).thenReturn(Optional.empty());
        when(branchRepository.findByIdAndBusinessIdAndDeletedAtIsNull("branch-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.tenancy.domain.Branch()));
        when(userRepository.findByIdAndBusinessIdAndDeletedAtIsNull("user-1", "local-biz"))
            .thenReturn(Optional.of(new zelisline.ub.identity.domain.User()));
        when(orderPadItemRepository.findById("op-1")).thenReturn(Optional.empty());
        when(orderPadItemRepository.findUnsyncedForDesktop(eq("local-biz"), any()))
            .thenReturn(List.of());
        server.expect(requestTo(containsString("/api/v1/desktop/sync/order-pad")))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("""
                {"items":[{"id":"op-1","branchId":"branch-1","itemId":null,"itemName":"Sugar",
                "quantity":2,"note":"for the shelf","ordered":false,"orderedBy":null,
                "orderedAt":null,"createdBy":"user-1","createdAt":"2026-12-15T08:00:00Z",
                "updatedAt":"2026-12-15T08:00:00Z","deletedAt":null}]}
                """, MediaType.APPLICATION_JSON));

        DesktopOrderPadSyncService.Result result = service.sync();

        assertThat(result.pulled()).isEqualTo(1);
        ArgumentCaptor<OrderPadItem> saved = ArgumentCaptor.forClass(OrderPadItem.class);
        verify(orderPadItemRepository).save(saved.capture());
        assertThat(saved.getValue().getId()).isEqualTo("op-1");
        assertThat(saved.getValue().getBusinessId()).isEqualTo("local-biz");
        assertThat(saved.getValue().getCloudSyncedAt()).isNotNull();
        verify(cursorService).save(any());
        server.verify();
    }

    @Test
    void doesNotOverwriteADirtyLocalOrderPadLineWithTheCloudCopy() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(cursorService.load()).thenReturn(Optional.empty());
        OrderPadItem local = orderPadLine();
        when(orderPadItemRepository.findById("op-1")).thenReturn(Optional.of(local));
        when(orderPadItemRepository.findUnsyncedForDesktop(eq("local-biz"), any()))
            .thenReturn(List.of());
        server.expect(requestTo(containsString("/api/v1/desktop/sync/order-pad")))
            .andRespond(withSuccess("""
                {"items":[{"id":"op-1","branchId":"branch-1","itemId":null,"itemName":"Cloud name",
                "quantity":9,"note":null,"ordered":false,"orderedBy":null,
                "orderedAt":null,"createdBy":"user-1","createdAt":"2026-12-15T08:00:00Z",
                "updatedAt":"2026-12-15T08:00:00Z","deletedAt":null}]}
                """, MediaType.APPLICATION_JSON));

        service.sync();

        verify(orderPadItemRepository, never()).save(any());
        assertThat(local.getCloudSyncedAt()).isNull();
        assertThat(local.getItemName()).isNotEqualTo("Cloud name");
        server.verify();
    }

    @Test
    void pushesLocalOrderPadChangesAndStampsOnlyAcceptedIds() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(cursorService.load()).thenReturn(Optional.of(
            new DesktopOrderPadCursor.Cursor(Instant.parse("2026-12-15T09:00:00Z"), "")));
        OrderPadItem local = orderPadLine();
        when(orderPadItemRepository.findUnsyncedForDesktop(eq("local-biz"), any()))
            .thenReturn(List.of(local));
        server.expect(requestTo(containsString("/api/v1/desktop/sync/order-pad")))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess("{\"items\":[]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://shop.test/api/v1/desktop/sync/order-pad"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess("""
                {"acceptedIds":["op-1"],"rejectedIds":[]}
                """, MediaType.APPLICATION_JSON));

        DesktopOrderPadSyncService.Result result = service.sync();

        assertThat(result.pushed()).isEqualTo(1);
        ArgumentCaptor<OrderPadItem> saved = ArgumentCaptor.forClass(OrderPadItem.class);
        verify(orderPadItemRepository).save(saved.capture());
        assertThat(saved.getValue().getCloudSyncedAt()).isNotNull();
        server.verify();
    }

    @Test
    void doesNothingWhenTheTillIsNotLinked() {
        when(cloudSyncSession.load()).thenReturn(Optional.empty());

        DesktopOrderPadSyncService.Result result = service.sync();

        assertThat(result.pulled()).isZero();
        assertThat(result.pushed()).isZero();
        verify(cursorService, never()).load();
        server.verify();
    }

    private static OrderPadItem orderPadLine() {
        OrderPadItem o = new OrderPadItem();
        o.setId("op-1");
        o.setBusinessId("local-biz");
        o.setBranchId("branch-1");
        o.setItemName("Sugar");
        o.setQuantity(new java.math.BigDecimal("2"));
        o.setCreatedBy("user-1");
        o.setCreatedAt(Instant.parse("2026-12-15T08:30:00Z"));
        o.setUpdatedAt(Instant.parse("2026-12-15T08:30:00Z"));
        return o;
    }

    private static CloudSyncSession.Session session() {
        return new CloudSyncSession.Session(
            "https://shop.test", "cloud-biz", "cloud-token", "refresh-token",
            null, List.of(), null, null, null, null, null);
    }
}
