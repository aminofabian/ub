package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import zelisline.ub.credits.application.CustomerMovementApplyService;
import zelisline.ub.credits.application.CustomerMovementApplyService.ReceivedMovement;
import zelisline.ub.credits.application.CustomerMovementExchangeService;
import zelisline.ub.credits.domain.CustomerMovementSync;
import zelisline.ub.desktop.api.dto.CustomerMovementSyncSnapshot;

/** Till side of the customer-money movement sync (ADR 0078): following the cut-over, push and pull. */
class DesktopCustomerMovementSyncServiceTest {

    private static final String LOCAL = "local-biz";
    private static final String ORIGIN = "https://shop.example.com";
    private static final String BASE = ORIGIN + "/api/v1/desktop/sync/customer-movements";
    private static final Instant FLOOR = Instant.parse("2026-12-04T10:00:00Z");

    private final CloudSyncSession cloudSyncSession = mock(CloudSyncSession.class);
    private final CustomerMovementExchangeService exchange = mock(CustomerMovementExchangeService.class);
    private final CustomerMovementApplyService apply = mock(CustomerMovementApplyService.class);
    private final RestClient.Builder builder = RestClient.builder();
    private final ObjectMapper json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());
    private MockRestServiceServer server;
    private DesktopCustomerMovementSyncService service;

    @BeforeEach
    void setUp() {
        when(cloudSyncSession.load()).thenReturn(Optional.of(new CloudSyncSession.Session(
                ORIGIN, "cloud-biz", "token", "refresh", "owner", List.of(), null, null, null, null, null)));
        server = MockRestServiceServer.bindTo(builder).build();
        service = new DesktopCustomerMovementSyncService(cloudSyncSession, builder, exchange, apply);
        ReflectionTestUtils.setField(service, "desktopBusinessId", LOCAL);
    }

    private void cloudSays(String status, String tillId, List<CustomerMovementSyncSnapshot.TillAdjustment> adj) throws Exception {
        server.expect(requestTo(BASE + "/cutover?tillId=" + LOCAL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(json.writeValueAsString(
                        new CustomerMovementSyncSnapshot.CutoverStatus(status, tillId, FLOOR, FLOOR, adj)),
                        MediaType.APPLICATION_JSON));
    }

    private CustomerMovementSync local(String status) {
        CustomerMovementSync s = new CustomerMovementSync();
        s.setBusinessId(LOCAL);
        s.setStatus(status);
        s.setTillFloorAt(FLOOR);
        s.setCloudFloorAt(FLOOR);
        when(exchange.state(LOCAL)).thenReturn(Optional.of(s));
        return s;
    }

    @Test
    void sendsItsBalancesWhenTheOwnerAsksForAComparison() throws Exception {
        cloudSays("requested", null, List.of());
        when(exchange.takeTillSnapshot(LOCAL)).thenReturn(new CustomerMovementExchangeService.TillSnapshot(FLOOR,
                List.of(new zelisline.ub.credits.application.CustomerMovementCutoverService.TillTotals(
                        "cust-1", new BigDecimal("160.00"), BigDecimal.ZERO, 4, null))));
        server.expect(requestTo(BASE + "/cutover/snapshot"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.tillId").value(LOCAL))
                .andExpect(jsonPath("$.customers[0].owed").value(160.0))
                .andRespond(withSuccess("{\"status\":\"compared\"}", MediaType.APPLICATION_JSON));

        service.sync();

        server.verify();
    }

    @Test
    void writesItsAdjustmentsThenTellsTheCloud() throws Exception {
        local("compared");
        cloudSays("resolved", LOCAL, List.of(new CustomerMovementSyncSnapshot.TillAdjustment(
                "line-1", "cust-1", new BigDecimal("-60"), BigDecimal.ZERO, 0, "r1", "r2", "r3")));
        when(exchange.applyTillCutover(eq(LOCAL), eq(FLOOR), eq(FLOOR), any())).thenReturn(true);
        server.expect(requestTo(BASE + "/cutover/applied"))
                .andExpect(jsonPath("$.tillId").value(LOCAL))
                .andRespond(withSuccess("{\"status\":\"active\"}", MediaType.APPLICATION_JSON));

        service.sync();

        server.verify();
    }

    @Test
    void doesNotConfirmWhileACustomerIsMissing() throws Exception {
        local("compared");
        cloudSays("resolved", LOCAL, List.of());
        when(exchange.applyTillCutover(eq(LOCAL), eq(FLOOR), eq(FLOOR), any())).thenReturn(false);

        service.sync();

        server.verify(); // no "applied" call was made
    }

    @Test
    void confirmsAgainWhenTheCloudNeverHeardItWasDone() throws Exception {
        local("active");
        cloudSays("resolved", LOCAL, List.of());
        server.expect(requestTo(BASE + "/cutover/applied"))
                .andExpect(jsonPath("$.tillId").value(LOCAL))
                .andRespond(withSuccess("{\"status\":\"active\"}", MediaType.APPLICATION_JSON));

        service.sync();

        server.verify();
        verify(exchange, never()).applyTillCutover(anyString(), any(), any(), any());
    }

    @Test
    void comparingAgainSendsAndFetchesWhatIsInFlightBeforeTheSnapshot() throws Exception {
        local("active");
        cloudSays("requested", LOCAL, List.of());
        when(exchange.unsyncedLocal(LOCAL, FLOOR, 500)).thenReturn(List.of(row("a", "credit", null)));
        server.expect(requestTo(BASE))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(json.writeValueAsString(new CustomerMovementSyncSnapshot.Ack(List.of(
                        new CustomerMovementSyncSnapshot.Outcome("a", "applied", null)))), MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "?tillId=" + LOCAL + "&limit=200"))
                .andRespond(withSuccess("{\"tillId\":\"" + LOCAL + "\",\"movements\":[],\"more\":false}", MediaType.APPLICATION_JSON));
        when(exchange.takeTillSnapshot(LOCAL)).thenReturn(new CustomerMovementExchangeService.TillSnapshot(FLOOR, List.of()));
        server.expect(requestTo(BASE + "/cutover/snapshot"))
                .andRespond(withSuccess("{\"status\":\"compared\"}", MediaType.APPLICATION_JSON));

        service.sync();

        server.verify();
        verify(exchange).markSynced(eq(LOCAL), eq("credit"), eq("a"), any());
    }

    @Test
    void anOnlineShopWithoutMovementSyncYetIsNotAnError() {
        server.expect(requestTo(BASE + "/cutover?tillId=" + LOCAL))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withStatus(org.springframework.http.HttpStatus.NOT_FOUND));

        DesktopCustomerMovementSyncService.Result r = service.sync();

        server.verify();
        assertEquals(0, r.applied());
        verify(exchange, never()).takeTillSnapshot(anyString());
    }

    @Test
    void aPcWithoutTheSyncPermissionQuietlyStaysOnTheStopGap() {
        server.expect(requestTo(BASE + "/cutover?tillId=" + LOCAL))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withStatus(org.springframework.http.HttpStatus.FORBIDDEN));

        DesktopCustomerMovementSyncService.Result r = service.sync();

        server.verify();
        assertEquals(0, r.pushed());
        verify(exchange, never()).takeTillSnapshot(anyString());
    }

    @Test
    void losingTheSyncPermissionAfterTheCutOverIsReported() {
        local("active");
        server.expect(requestTo(BASE + "/cutover?tillId=" + LOCAL))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators
                        .withStatus(org.springframework.http.HttpStatus.FORBIDDEN));

        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class, () -> service.sync());
    }

    @Test
    void holdsMovementsWhileANewComparisonIsUnderWay() throws Exception {
        local("active");
        cloudSays("compared", LOCAL, List.of());

        service.sync();

        server.verify();
        verify(exchange, never()).unsyncedLocal(anyString(), any(), anyInt());
    }

    @Test
    void pushesAndMarksOnlyWhatTheCloudSettled() throws Exception {
        local("active");
        cloudSays("active", LOCAL, List.of());
        ReceivedMovement applied = row("a", "credit", null);
        ReceivedMovement waiting = row("b", "wallet", "sale-not-online-yet");
        ReceivedMovement refused = row("c", "credit", null);
        when(exchange.unsyncedLocal(LOCAL, FLOOR, 500)).thenReturn(List.of(applied, waiting, refused));
        server.expect(requestTo(BASE))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.movements.length()").value(3))
                .andRespond(withSuccess(json.writeValueAsString(new CustomerMovementSyncSnapshot.Ack(List.of(
                        new CustomerMovementSyncSnapshot.Outcome("a", "applied", null),
                        new CustomerMovementSyncSnapshot.Outcome("c", "refused", "bad")))), MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "?tillId=" + LOCAL + "&limit=200"))
                .andRespond(withSuccess("{\"tillId\":\"" + LOCAL + "\",\"movements\":[],\"more\":false}", MediaType.APPLICATION_JSON));

        DesktopCustomerMovementSyncService.Result r = service.sync();

        server.verify();
        assertEquals(2, r.pushed());
        verify(exchange).markSynced(eq(LOCAL), eq("credit"), eq("a"), any());
        verify(exchange).markSynced(eq(LOCAL), eq("credit"), eq("c"), any());
        verify(exchange, never()).markSynced(eq(LOCAL), eq("wallet"), eq("b"), any());
    }

    @Test
    void theCursorStopsAtARowThatMustWaitButLaterRowsStillApply() throws Exception {
        CustomerMovementSync state = local("active");
        state.setPullCursorAt(FLOOR.plusSeconds(600));
        cloudSays("active", LOCAL, List.of());
        when(exchange.unsyncedLocal(LOCAL, FLOOR, 500)).thenReturn(List.of());
        ReceivedMovement first = row("m1", "credit", null);
        ReceivedMovement waits = row("m2", "wallet", "sale-x");
        ReceivedMovement after = row("m3", "credit", null);
        when(apply.apply(eq(LOCAL), any())).thenAnswer(inv -> {
            ReceivedMovement m = inv.getArgument(1);
            return new CustomerMovementApplyService.Outcome(
                    "m2".equals(m.id()) ? CustomerMovementApplyService.Result.WAIT : CustomerMovementApplyService.Result.APPLIED,
                    null);
        });
        // Starts two minutes before the saved cursor.
        String since = FLOOR.plusSeconds(600).minus(DesktopCustomerMovementSyncService.PULL_OVERLAP).toString();
        server.expect(requestTo(BASE + "?tillId=" + LOCAL + "&limit=200&since=" + since + "&sinceId="))
                .andRespond(withSuccess(json.writeValueAsString(new CustomerMovementSyncSnapshot(LOCAL,
                        List.of(wire(first), wire(waits), wire(after)), after.createdAt(), "m3", false)),
                        MediaType.APPLICATION_JSON));

        DesktopCustomerMovementSyncService.Result r = service.sync();

        server.verify();
        assertEquals(2, r.applied());
        verify(exchange).saveTillCursor(LOCAL, first.createdAt(), "m1");
        verify(exchange, never()).saveTillCursor(eq(LOCAL), any(), eq("m3"));
    }

    private static ReceivedMovement row(String id, String kind, String saleId) {
        return new ReceivedMovement(id, kind, "cust-1", saleId, "debt", BigDecimal.ONE, BigDecimal.ONE,
                FLOOR.plusSeconds(id.hashCode() & 0xff));
    }

    private static CustomerMovementSyncSnapshot.Movement wire(ReceivedMovement m) {
        return DesktopCustomerMovementSyncService.toWire(m);
    }
}
