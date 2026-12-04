package zelisline.ub.platform.realtime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Set;

import org.junit.jupiter.api.Test;

import zelisline.ub.notifications.application.NotificationPreferenceService;
import zelisline.ub.notifications.application.NotificationPresenter;
import zelisline.ub.notifications.repository.NotificationRepository;

/**
 * Desktop till: sales/supplies arriving through sync refresh open dashboards
 * with one frame per batch, sent to every POS session of the business.
 */
class RealtimeBridgeSyncedActivityTest {

    private final SessionRegistry registry = mock(SessionRegistry.class);
    private final RealtimeWebSocketHandler handler = mock(RealtimeWebSocketHandler.class);
    private final RealtimeBridge bridge = new RealtimeBridge(
        registry, handler,
        mock(NotificationPreferenceService.class),
        mock(NotificationRepository.class),
        mock(NotificationPresenter.class));

    @Test
    void syncedSalesSendOneSaleCompletedFrameToEveryPosSessionOfTheBusiness() {
        when(registry.findSessionsByBranchOrBusinessWide("biz-1", null, "pos"))
            .thenReturn(Set.of("s1", "s2"));

        bridge.onSyncedActivity(new RealtimeBridge.SyncedActivityEvent("biz-1", "sale"));

        verify(handler).sendFrame(eq("s1"), eq("sale.completed"), anyString(), eq("MEDIUM"), any(),
            contains("\"synced\":\"true\""));
        verify(handler).sendFrame(eq("s2"), eq("sale.completed"), anyString(), eq("MEDIUM"), any(),
            contains("\"branchId\":\"\""));
    }

    @Test
    void syncedSuppliesSendSupplyPosted() {
        when(registry.findSessionsByBranchOrBusinessWide("biz-1", null, "pos")).thenReturn(Set.of("s1"));

        bridge.onSyncedActivity(new RealtimeBridge.SyncedActivityEvent("biz-1", "supply"));

        verify(handler).sendFrame(eq("s1"), eq("supply.posted"), anyString(), eq("MEDIUM"), any(), anyString());
        verify(handler, never()).sendFrame(anyString(), eq("sale.completed"), anyString(), anyString(), any(), anyString());
    }
}
