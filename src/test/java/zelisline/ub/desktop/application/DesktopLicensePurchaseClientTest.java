package zelisline.ub.desktop.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import zelisline.ub.desktop.device.DesktopDeviceService;
import zelisline.ub.desktop.license.DesktopLicenseGuard;
import zelisline.ub.desktop.license.DesktopLicenseInstaller;
import zelisline.ub.desktop.license.LicensePayload;
import zelisline.ub.desktop.license.LicenseService;
import zelisline.ub.desktop.license.LicenseStatus;
import zelisline.ub.desktop.license.MachineFingerprintProvider;

/** Till side of the self-serve licence purchase (ADR 0073). */
class DesktopLicensePurchaseClientTest {

    private static final String ORIGIN = "https://shop.example.com";
    private static final String FP = "a".repeat(64);
    private static final String PAY_URL = ORIGIN + "/desktop-licence/pay#t=secret";

    @TempDir
    Path appData;

    private final CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);
    private final MachineFingerprintProvider fingerprint = () -> FP;
    private final DesktopLicenseInstaller installer = mock(DesktopLicenseInstaller.class);
    private final DesktopDeviceService deviceService = mock(DesktopDeviceService.class);
    private final DesktopLicenseGuard licenseGuard = mock(DesktopLicenseGuard.class);
    private final LicenseService licenseService = mock(LicenseService.class);
    private final RestClient.Builder builder = RestClient.builder();
    private MockRestServiceServer server;
    private DesktopLicensePurchaseClient client;

    @BeforeEach
    void setUp() {
        server = MockRestServiceServer.bindTo(builder).build();
        when(cloudSyncSession.load()).thenReturn(Optional.of(session("access-1")));
        // Licensed by default, so the sync hook does not also look for a licence to take back.
        when(licenseGuard.currentStatus()).thenReturn(status());
        client = new DesktopLicensePurchaseClient(cloudSyncSession, builder, fingerprint, installer,
            deviceService, licenseGuard, licenseService, appData.toString());
    }

    @Test
    void aTillThatIsNotConnectedIsToldToConnectFirst() {
        when(cloudSyncSession.load()).thenReturn(Optional.empty());
        assertThatThrownBy(() -> client.create("month"))
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(e.getReason()).contains("Connect this till");
            });
        assertThat(Files.exists(pendingFile())).isFalse();
    }

    @Test
    void createSendsThisMachineAndRemembersTheOrder() throws Exception {
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("Authorization", "Bearer access-1"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andExpect(content().json("{\"machineId\":\"" + FP + "\",\"plan\":\"month\"}"))
            .andRespond(withSuccess(orderJson("o-1"), MediaType.APPLICATION_JSON));

        DesktopLicensePurchaseClient.Order order = client.create("month");

        server.verify();
        assertThat(order.orderId()).isEqualTo("o-1");
        assertThat(order.payUrl()).isEqualTo(PAY_URL);
        assertThat(Files.readString(pendingFile())).contains("o-1").contains(PAY_URL);
        assertThat(client.pending().orderId()).isEqualTo("o-1");
    }

    @Test
    void checkInstallsAnIssuedLicenceAndForgetsTheOrder() throws Exception {
        createOrder("o-1");
        when(installer.install("signed.token")).thenReturn(status());
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders/o-1"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withSuccess(
                "{\"orderId\":\"o-1\",\"status\":\"ISSUED\",\"planLabel\":\"1 month\",\"amountKes\":600,"
                    + "\"licenseToken\":\"signed.token\"}", MediaType.APPLICATION_JSON));

        DesktopLicensePurchaseClient.OrderState state = client.check("o-1");

        assertThat(state.installed()).isTrue();
        verify(installer).install("signed.token");
        assertThat(Files.exists(pendingFile())).isFalse();
        assertThat(client.pending()).isNull();
    }

    @Test
    void anOlderShorterLicenceDoesNotReplaceALongerOne() {
        createOrder("o-1");
        java.time.Instant longer = java.time.Instant.now().plus(300, java.time.temporal.ChronoUnit.DAYS);
        when(licenseGuard.currentStatus()).thenReturn(
            new LicenseStatus("active", "ok", "starter", 300L, longer, false, FP, null, null, null, null));
        when(licenseService.decodeAndVerify("short.token")).thenReturn(new LicensePayload(
            "Shop", "starter", java.time.Instant.now(),
            java.time.Instant.now().plus(30, java.time.temporal.ChronoUnit.DAYS), FP));
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders/o-1"))
            .andRespond(withSuccess("{\"orderId\":\"o-1\",\"status\":\"ISSUED\",\"licenseToken\":\"short.token\"}",
                MediaType.APPLICATION_JSON));

        DesktopLicensePurchaseClient.OrderState state = client.check("o-1");

        verify(installer, never()).install(anyString());
        assertThat(state.message()).contains("longer licence");
        assertThat(Files.exists(pendingFile())).isFalse();
    }

    @Test
    void checkWithoutATokenInstallsNothing() {
        createOrder("o-1");
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders/o-1"))
            .andRespond(withSuccess("{\"orderId\":\"o-1\",\"status\":\"PAYING\"}", MediaType.APPLICATION_JSON));

        assertThat(client.check("o-1").installed()).isFalse();
        verify(installer, never()).install(anyString());
        assertThat(Files.exists(pendingFile())).isTrue();
    }

    @Test
    void anExpiredSignInIsRefreshedOnceAndTheCallRetried() {
        when(cloudSyncSession.refresh(any(), any())).thenReturn(Optional.of(session("access-2")));
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/prices"))
            .andExpect(header("Authorization", "Bearer access-1"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/prices"))
            .andExpect(header("Authorization", "Bearer access-2"))
            .andRespond(withSuccess(
                "[{\"planCode\":\"month\",\"label\":\"1 month\",\"durationDays\":30,\"priceKes\":600}]",
                MediaType.APPLICATION_JSON));

        List<DesktopLicensePurchaseClient.Price> prices = client.prices();

        server.verify();
        assertThat(prices).extracting(DesktopLicensePurchaseClient.Price::planCode).containsExactly("month");
    }

    @Test
    void aRefusedRefreshAsksTheOwnerToReconnect() {
        when(cloudSyncSession.refresh(any(), any())).thenReturn(Optional.empty());
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/prices"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(() -> client.prices())
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    void forbiddenMeansOnlyTheOwnerCanBuy() {
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> client.create("month"))
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(e.getReason()).contains("Only the shop owner");
            });
        assertThat(Files.exists(pendingFile())).isFalse();
    }

    @Test
    void aCloudErrorDetailIsPassedOn() {
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders"))
            .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                .body("{\"detail\":\"This computer already has an all-time licence.\"}"));

        assertThatThrownBy(() -> client.create("lifetime"))
            .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(e.getReason()).contains("all-time");
            });
    }

    @Test
    void openOnlyOpensTheStoredLinkForThatOrder() {
        createOrder("o-1");

        client.open("o-1");
        verify(deviceService).openUrl(PAY_URL);

        assertThatThrownBy(() -> client.open("o-2"))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(deviceService, never()).openUrl("o-2");
    }

    @Test
    void openRefusesALinkThatIsNotAnHttpsPayPage() {
        for (String bad : new String[] {"http://shop.example.com/desktop-licence/pay#t=x",
                "https://shop.example.com/admin", "file:///etc/passwd",
                "https://evil@shop.example.com/desktop-licence/pay#t=x"}) {
            server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders"))
                .andRespond(withSuccess("{\"orderId\":\"o-9\",\"payUrl\":\"" + bad + "\"}",
                    MediaType.APPLICATION_JSON));
            client.create("month");
            server.verify();
            server.reset();
            assertThatThrownBy(() -> client.open("o-9"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                    e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(deviceService, never()).openUrl(anyString());
    }

    @Test
    void openWithoutAPendingOrderIs404() {
        assertThatThrownBy(() -> client.open("o-1"))
            .isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(deviceService, never()).openUrl(anyString());
    }

    @Test
    void completePendingQuietlyNeverThrows() throws Exception {
        // nothing pending
        assertThatCode(client::completePendingQuietly).doesNotThrowAnyException();

        createOrder("o-1");
        // cloud down
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders/o-1"))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        assertThatCode(client::completePendingQuietly).doesNotThrowAnyException();
        server.verify();
        server.reset();

        // licence rejected by the installer
        doThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad")).when(installer).install(anyString());
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders/o-1"))
            .andRespond(withSuccess("{\"orderId\":\"o-1\",\"status\":\"ISSUED\",\"licenseToken\":\"t\"}",
                MediaType.APPLICATION_JSON));
        assertThatCode(client::completePendingQuietly).doesNotThrowAnyException();
        assertThat(Files.exists(pendingFile())).isTrue();

        // disconnected till: no call at all
        when(cloudSyncSession.load()).thenReturn(Optional.empty());
        assertThatCode(client::completePendingQuietly).doesNotThrowAnyException();

        // corrupt pending file
        Files.writeString(pendingFile(), "{not json");
        when(cloudSyncSession.load()).thenReturn(Optional.of(session("access-1")));
        assertThatCode(client::completePendingQuietly).doesNotThrowAnyException();
    }

    // ── helpers ─────────────────────────────────────────────────────────

    private void createOrder(String id) {
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/orders"))
            .andRespond(withSuccess(orderJson(id), MediaType.APPLICATION_JSON));
        client.create("month");
        server.verify();
        server.reset();
    }

    private static String orderJson(String id) {
        return "{\"orderId\":\"" + id + "\",\"planCode\":\"month\",\"planLabel\":\"1 month\","
            + "\"amountKes\":600,\"payUrl\":\"" + PAY_URL + "\"}";
    }

    private Path pendingFile() {
        return appData.resolve("conf/license-order.json");
    }

    // ── Taking back a paid licence ─────────────────────────────────────

    @Test
    void anUnlicensedTillTakesBackTheLicenceIssuedForThisMachine() {
        when(licenseGuard.currentStatus()).thenReturn(trial());
        when(installer.install("paid.token")).thenReturn(status());
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/current?machineId=" + FP))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("Authorization", "Bearer access-1"))
            .andExpect(header("X-Tenant-Id", "cloud-biz"))
            .andRespond(withSuccess("{\"licenseToken\":\"paid.token\"}", MediaType.APPLICATION_JSON));

        client.completePendingQuietly();

        server.verify();
        verify(installer).install("paid.token");
    }

    @Test
    void aLicensedTillDoesNotAsk() {
        client.completePendingQuietly();

        server.verify();
        verify(installer, never()).install(anyString());
    }

    @Test
    void nothingIssuedMeansNothingInstalled() {
        when(licenseGuard.currentStatus()).thenReturn(trial());
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/current?machineId=" + FP))
            .andRespond(withSuccess("{\"licenseToken\":null}", MediaType.APPLICATION_JSON));

        client.completePendingQuietly();

        server.verify();
        verify(installer, never()).install(anyString());
    }

    @Test
    void aTrialTillAsksAtMostEveryFifteenMinutes() {
        when(licenseGuard.currentStatus()).thenReturn(trial());
        server.expect(requestTo(ORIGIN + "/api/v1/desktop-license/current?machineId=" + FP))
            .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        client.completePendingQuietly();
        client.completePendingQuietly();

        server.verify(); // exactly one request
    }

    private static LicenseStatus trial() {
        return new LicenseStatus("trial", "Trial", null, 20L, null, false, FP, null, null, null, null);
    }

    private static CloudSyncSession.Session session(String accessToken) {
        return new CloudSyncSession.Session(ORIGIN, "cloud-biz", accessToken, "refresh",
            "owner-id", List.of(), null, null, null, null, null);
    }

    private static LicenseStatus status() {
        return new LicenseStatus("active", "ok", "starter", 30L, null, false, FP, null, null, null, null);
    }
}
