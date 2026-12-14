package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.desktop.api.dto.DesktopConnectRequest;

@ExtendWith(MockitoExtension.class)
class DesktopCloudSessionRepairServiceTest {

    @Mock private CloudSyncSession cloudSyncSession;
    @Mock private DesktopConnectService desktopConnectService;
    @Mock private DesktopSyncScheduler desktopSyncScheduler;
    @Mock private DesktopFullSyncService desktopFullSyncService;
    @Mock private RestClient.Builder restClientBuilder;
    @Mock private RestClient restClient;

    private DesktopCloudSessionRepairService service() {
        return new DesktopCloudSessionRepairService(
            cloudSyncSession,
            desktopConnectService,
            desktopSyncScheduler,
            desktopFullSyncService,
            restClientBuilder
        );
    }

    private static CloudSyncSession.Session session() {
        return new CloudSyncSession.Session(
            "https://cloud.example", "biz", "expired-access", "refresh-1",
            "owner-1", List.of(), null, null, null, null, null);
    }

    private void stubClient() {
        when(restClientBuilder.baseUrl(anyString())).thenReturn(restClientBuilder);
        when(restClientBuilder.build()).thenReturn(restClient);
    }

    @Test
    void refreshSuccessTriggersSyncWithoutUsingThePassword() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.of(current), CloudSyncSession.RefreshFailure.NONE));

        service().repairAfterLocalLogin("owner-1", "owner@example.com", "secret", false);

        verify(desktopConnectService, never()).reconnect(any());
        verify(desktopFullSyncService).startFullSync(false);
        verify(desktopSyncScheduler).flushNow(anyString());
    }

    @Test
    void rejectedRefreshReauthenticatesWithTheLocalSignInPassword() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.empty(), CloudSyncSession.RefreshFailure.UNAUTHORIZED));

        service().repairAfterLocalLogin("owner-1", "owner@example.com", "secret", false);

        ArgumentCaptor<DesktopConnectRequest> request =
            ArgumentCaptor.forClass(DesktopConnectRequest.class);
        verify(desktopConnectService).reconnect(request.capture());
        assertEquals("https://cloud.example", request.getValue().origin());
        assertEquals("owner@example.com", request.getValue().email());
        assertEquals("secret", request.getValue().password());
        verify(desktopFullSyncService).startFullSync(false);
        verify(desktopSyncScheduler).flushNow(anyString());
    }

    @Test
    void unreachableRefreshDoesNotAttemptAPasswordLogin() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.empty(), CloudSyncSession.RefreshFailure.UNREACHABLE));

        service().repairAfterLocalLogin("owner-1", "owner@example.com", "secret", false);

        verify(desktopConnectService, never()).reconnect(any());
        verify(desktopFullSyncService, never()).startFullSync(false);
        verify(desktopSyncScheduler, never()).flushNow(anyString());
    }

    @Test
    void unrelatedStaffMemberCannotRepairTheLink() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));

        service().repairAfterLocalLogin("cashier-2", "cashier@example.com", "secret", false);

        verify(cloudSyncSession, never()).refreshChecked(any(), any());
        verify(desktopConnectService, never()).reconnect(any());
        verify(desktopFullSyncService, never()).startFullSync(false);
    }

    @Test
    void failedPasswordReconnectStartsACooldown() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.empty(), CloudSyncSession.RefreshFailure.UNAUTHORIZED));
        when(desktopConnectService.reconnect(any()))
            .thenThrow(new ResponseStatusException(
                HttpStatus.UNAUTHORIZED, "Incorrect email or password."));

        DesktopCloudSessionRepairService service = service();
        service.repairAfterLocalLogin("owner-1", "owner@example.com", "wrong-local", false);
        service.repairAfterLocalLogin("owner-1", "owner@example.com", "wrong-local", false);

        verify(desktopConnectService).reconnect(any());
        verify(desktopFullSyncService, never()).startFullSync(false);
        verify(desktopSyncScheduler, never()).flushNow(anyString());
    }

    @Test
    void rememberedRefreshRepairsSilentlyWhileTheOwnerIsWorking() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.of(current), CloudSyncSession.RefreshFailure.NONE));
        DesktopCloudSessionRepairService service = service();
        service.rememberLocalLogin("owner-1", "owner@example.com", "secret", true);

        DesktopCloudSessionRepairService.RepairResult result = service.repairNow("owner-1");

        assertEquals(DesktopCloudSessionRepairService.RepairStatus.REPAIRED, result.status());
        verify(desktopConnectService, never()).reconnect(any());
        verify(desktopFullSyncService).startFullSync(false);
        verify(desktopSyncScheduler).flushNow(anyString());
    }

    @Test
    void rememberedOwnerPasswordReconnectsAfterARejectedRefresh() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.empty(), CloudSyncSession.RefreshFailure.UNAUTHORIZED));
        DesktopCloudSessionRepairService service = service();
        service.rememberLocalLogin("owner-1", "owner@example.com", "secret", true);

        DesktopCloudSessionRepairService.RepairResult result = service.repairNow("owner-1");

        assertEquals(DesktopCloudSessionRepairService.RepairStatus.REPAIRED, result.status());
        ArgumentCaptor<DesktopConnectRequest> request =
            ArgumentCaptor.forClass(DesktopConnectRequest.class);
        verify(desktopConnectService).reconnect(request.capture());
        assertEquals("owner@example.com", request.getValue().email());
        assertEquals("secret", request.getValue().password());
        verify(desktopFullSyncService).startFullSync(false);
        verify(desktopSyncScheduler).flushNow(anyString());
    }

    @Test
    void cashierAutoRepairAsksForTheOwnerInsteadOfUsingACachedOwnerPassword() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(session()));
        DesktopCloudSessionRepairService service = service();
        service.rememberLocalLogin("owner-1", "owner@example.com", "secret", true);
        service.rememberLocalLogin("cashier-2", "cashier@example.com", "pin-only", false);

        DesktopCloudSessionRepairService.RepairResult result = service.repairNow("cashier-2");

        assertEquals(DesktopCloudSessionRepairService.RepairStatus.NEEDS_LOGIN, result.status());
        verify(cloudSyncSession, never()).refreshChecked(any(), any());
        verify(desktopConnectService, never()).reconnect(any());
        verify(desktopFullSyncService, never()).startFullSync(false);
    }

    @Test
    void cashierSignInDoesNotEraseTheOwnersSilentRepair() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.of(current), CloudSyncSession.RefreshFailure.NONE));
        DesktopCloudSessionRepairService service = service();
        service.rememberLocalLogin("owner-1", "owner@example.com", "secret", true);
        service.rememberLocalLogin("cashier-2", "cashier@example.com", "pin-only", false);

        DesktopCloudSessionRepairService.RepairResult result = service.repairNow("owner-1");

        assertEquals(DesktopCloudSessionRepairService.RepairStatus.REPAIRED, result.status());
        verify(desktopConnectService, never()).reconnect(any());
        verify(desktopFullSyncService).startFullSync(false);
    }

    @Test
    void pinOnlyOwnerFallsBackToTheSignInDialog() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.empty(), CloudSyncSession.RefreshFailure.UNAUTHORIZED));
        DesktopCloudSessionRepairService service = service();
        service.rememberLocalLogin("owner-1", "owner@example.com", null, true);

        DesktopCloudSessionRepairService.RepairResult result = service.repairNow("owner-1");

        assertEquals(DesktopCloudSessionRepairService.RepairStatus.NEEDS_LOGIN, result.status());
        verify(desktopConnectService, never()).reconnect(any());
        verify(desktopFullSyncService, never()).startFullSync(false);
    }

    @Test
    void automaticPasswordRetryHonoursTheCooldown() {
        CloudSyncSession.Session current = session();
        when(cloudSyncSession.load()).thenReturn(Optional.of(current));
        stubClient();
        when(cloudSyncSession.refreshChecked(restClient, current))
            .thenReturn(new CloudSyncSession.RefreshOutcome(
                Optional.empty(), CloudSyncSession.RefreshFailure.UNAUTHORIZED));
        when(desktopConnectService.reconnect(any()))
            .thenThrow(new ResponseStatusException(
                HttpStatus.UNAUTHORIZED, "Incorrect email or password."));
        DesktopCloudSessionRepairService service = service();
        service.rememberLocalLogin("owner-1", "owner@example.com", "wrong-cloud", true);

        DesktopCloudSessionRepairService.RepairResult first = service.repairNow("owner-1");
        DesktopCloudSessionRepairService.RepairResult second = service.repairNow("owner-1");

        assertEquals(DesktopCloudSessionRepairService.RepairStatus.FAILED, first.status());
        assertEquals(DesktopCloudSessionRepairService.RepairStatus.FAILED, second.status());
        verify(desktopConnectService).reconnect(any());
        verify(desktopFullSyncService, never()).startFullSync(false);
        verify(desktopSyncScheduler, never()).flushNow(anyString());
    }
}
