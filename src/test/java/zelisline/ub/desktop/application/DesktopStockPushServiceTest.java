package zelisline.ub.desktop.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import zelisline.ub.inventory.InventoryConstants;
import zelisline.ub.purchasing.domain.StockMovement;
import zelisline.ub.purchasing.repository.StockMovementRepository;

class DesktopStockPushServiceTest {

    private static final Instant BASELINE = Instant.parse("2026-12-15T08:00:00Z");

    private final StockMovementRepository stockMovementRepository = mock(StockMovementRepository.class);
    private final CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);
    private final DesktopStockCursor stockCursor = mock(DesktopStockCursor.class);
    private final RestClient.Builder restClientBuilder = RestClient.builder();
    private MockRestServiceServer server;

    private DesktopStockPushService service;

    @BeforeEach
    void setUp() {
        server = MockRestServiceServer.bindTo(restClientBuilder).build();
        service = new DesktopStockPushService(
            stockMovementRepository, cloudSyncSession, restClientBuilder, stockCursor);
        ReflectionTestUtils.setField(service, "desktopBusinessId", "local-biz");
    }

    @Test
    void pushesStandaloneStockActionsAfterTheReconcileBaselineAndStampsThem() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(stockCursor.reconciledAt()).thenReturn(Optional.of(BASELINE));
        StockMovement movement = movement();
        when(stockMovementRepository.findDesktopStockPushCandidates(
                eq("local-biz"),
                eq(BASELINE),
                eq(DesktopStockActionRules.PUSHABLE_REFERENCE_TYPES),
                any(PageRequest.class)))
            .thenReturn(List.of(movement));
        server.expect(requestTo("https://shop.test/api/v1/desktop/sync/inventory-movements"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer cloud-token"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andExpect(content().json("""
                {"movements":[{"id":"mv-1","itemId":"item-1","branchId":"branch-1",
                "movementType":"adjustment","referenceType":"inventory_operation",
                "referenceId":"op-1","quantityDelta":-2.0000}]}
                """, false))
            .andRespond(withSuccess("""
                {"acceptedIds":["mv-1"],"rejectedIds":[]}
                """, MediaType.APPLICATION_JSON));

        int pushed = service.pushPending();

        assertThat(pushed).isEqualTo(1);
        ArgumentCaptor<StockMovement> saved = ArgumentCaptor.forClass(StockMovement.class);
        verify(stockMovementRepository).save(saved.capture());
        assertThat(saved.getValue().getCloudSyncedAt()).isNotNull();
        assertThat(saved.getValue().getId()).isEqualTo("mv-1");
        server.verify();
    }

    @Test
    void doesNotPushBeforeTheOneTimeStockReconcileHasRun() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(stockCursor.reconciledAt()).thenReturn(Optional.empty());

        int pushed = service.pushPending();

        assertThat(pushed).isZero();
        verify(stockMovementRepository, never()).findDesktopStockPushCandidates(
            any(), any(), any(), any());
        server.verify();
    }

    @Test
    void rejectedMovementIsLeftUnstampedForTheNextAttempt() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        when(stockCursor.reconciledAt()).thenReturn(Optional.of(BASELINE));
        StockMovement movement = movement();
        when(stockMovementRepository.findDesktopStockPushCandidates(
                any(), any(), any(), any()))
            .thenReturn(List.of(movement));
        server.expect(requestTo("https://shop.test/api/v1/desktop/sync/inventory-movements"))
            .andRespond(withSuccess("""
                {"acceptedIds":[],"rejectedIds":["mv-1"]}
                """, MediaType.APPLICATION_JSON));

        int pushed = service.pushPending();

        assertThat(pushed).isZero();
        verify(stockMovementRepository, never()).save(any());
        assertThat(movement.getCloudSyncedAt()).isNull();
        server.verify();
    }

    @Test
    void doesNotPushWhenTheTillIsNotLinked() {
        when(cloudSyncSession.load()).thenReturn(Optional.empty());

        assertThat(service.pushPending()).isZero();
        verify(stockCursor, never()).reconciledAt();
        server.verify();
    }

    private static StockMovement movement() {
        StockMovement m = new StockMovement();
        m.setId("mv-1");
        m.setBusinessId("local-biz");
        m.setBranchId("branch-1");
        m.setItemId("item-1");
        m.setMovementType("adjustment");
        m.setReferenceType(InventoryConstants.REF_OPERATION);
        m.setReferenceId("op-1");
        m.setQuantityDelta(new BigDecimal("-2"));
        return m;
    }

    private static CloudSyncSession.Session session() {
        return new CloudSyncSession.Session(
            "https://shop.test", "cloud-biz", "cloud-token", "refresh-token",
            null, List.of(), null, null, null, null, null);
    }
}
