package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * {@code cloud-sync.json} is written by overlapping threads (the scheduled
 * flush advancing a cursor, an {@code @Async} push thread rotating a token).
 * Each write must merge onto the freshest on-disk state so one writer cannot
 * drop another's change.
 */
class CloudSyncSessionTest {

    @TempDir
    Path tmp;

    private CloudSyncSession session() {
        CloudSyncSession session = new CloudSyncSession(new ObjectMapper());
        ReflectionTestUtils.setField(session, "appData", tmp.toString());
        return session;
    }

    @Test
    void cursorAdvanceKeepsTheFreshestTokenAndStaff() {
        CloudSyncSession session = session();
        session.persist(new CloudSyncSession.Session(
            "https://cloud.example", "biz", "fresh-token", "fresh-refresh",
            "owner", List.of("s1"), null, null, null, null, null));

        // A stale snapshot (old token, no cursors) advancing a cursor must not
        // overwrite the fresh token or the staff list on disk.
        CloudSyncSession.Session stale = new CloudSyncSession.Session(
            "https://cloud.example", "biz", "old-token", "old-refresh",
            "owner", List.of(), null, null, null, null, null);
        Instant cursor = Instant.parse("2026-08-20T10:00:00Z");
        session.persistLastSalesPullAt(stale, cursor);

        CloudSyncSession.Session loaded = session.load().orElseThrow();
        assertEquals("fresh-token", loaded.accessToken());
        assertEquals("fresh-refresh", loaded.refreshToken());
        assertEquals(List.of("s1"), loaded.staffIds());
        assertEquals(cursor, loaded.lastSalesPullAt());
    }

    @Test
    void advancingOneCursorLeavesTheOthersIntact() {
        CloudSyncSession session = session();
        Instant sales = Instant.parse("2026-08-20T09:00:00Z");
        Instant messages = Instant.parse("2026-08-20T09:30:00Z");
        session.persist(
            "https://cloud.example", "biz", "token", "refresh", "owner", List.of("s1"),
            sales, messages, null, null, null);

        Instant supplies = Instant.parse("2026-08-20T10:00:00Z");
        session.persistLastSuppliesPullAt(session.load().orElseThrow(), supplies);

        CloudSyncSession.Session loaded = session.load().orElseThrow();
        assertEquals(sales, loaded.lastSalesPullAt());
        assertEquals(messages, loaded.lastMessagesPullAt());
        assertEquals(supplies, loaded.lastSuppliesPullAt());
    }

    @Test
    void replaceSessionKeepsTheFreshestCursorsAndStaff() {
        CloudSyncSession session = session();
        Instant sales = Instant.parse("2026-08-20T09:00:00Z");
        session.persist(new CloudSyncSession.Session(
            "https://cloud.example", "biz", "old-token", "old-refresh",
            "owner", List.of("s1"), sales, null, null, null, null));

        session.replaceSession(new CloudSyncSession.Session(
            "https://cloud.example", "biz", "new-token", "new-refresh",
            "owner", List.of(), null, null, null, null, null));

        CloudSyncSession.Session loaded = session.load().orElseThrow();
        assertEquals("new-token", loaded.accessToken());
        assertEquals("new-refresh", loaded.refreshToken());
        assertEquals(List.of("s1"), loaded.staffIds());
        assertEquals(sales, loaded.lastSalesPullAt());
    }

    @Test
    void accessTokenUsabilityUsesTheJwtExpiry() {
        CloudSyncSession session = session();
        long future = Instant.now().plusSeconds(600).getEpochSecond();
        CloudSyncSession.Session valid = new CloudSyncSession.Session(
            "https://cloud.example", "biz", jwt(future), "refresh",
            "owner", List.of(), null, null, null, null, null);
        assertTrue(session.isAccessTokenUsable(valid, Duration.ofMinutes(1)));

        long past = Instant.now().minusSeconds(60).getEpochSecond();
        CloudSyncSession.Session expired = new CloudSyncSession.Session(
            "https://cloud.example", "biz", jwt(past), "refresh",
            "owner", List.of(), null, null, null, null, null);
        assertFalse(session.isAccessTokenUsable(expired, Duration.ofMinutes(1)));

        CloudSyncSession.Session opaque = new CloudSyncSession.Session(
            "https://cloud.example", "biz", "not-a-jwt", "refresh",
            "owner", List.of(), null, null, null, null, null);
        assertFalse(session.isAccessTokenUsable(opaque, Duration.ofMinutes(1)));
    }

    @Test
    void parallelRefreshOnTheSameStaleTokenMakesOneCloudCall() throws Exception {
        CloudSyncSession session = session();
        session.persist(new CloudSyncSession.Session(
            "https://cloud.example", "biz", "old-token", "refresh-1",
            "owner", List.of("s1"), null, null, null, null, null));
        CloudSyncSession.Session stale = session.load().orElseThrow();
        String fresh = jwt(Instant.now().plusSeconds(3600).getEpochSecond());

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = builder.baseUrl("https://cloud.example").build();
        server.expect(requestTo("https://cloud.example/api/v1/auth/refresh"))
            .andRespond(withSuccess(
                new ObjectMapper().writeValueAsString(Map.of(
                    "accessToken", fresh, "refreshToken", "refresh-2")),
                MediaType.APPLICATION_JSON));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<CloudSyncSession.RefreshOutcome> first =
                pool.submit(() -> session.refreshChecked(client, stale));
            Future<CloudSyncSession.RefreshOutcome> second =
                pool.submit(() -> session.refreshChecked(client, stale));
            assertTrue(first.get().session().isPresent());
            assertTrue(second.get().session().isPresent());
        } finally {
            pool.shutdownNow();
        }
        server.verify();
        assertEquals("refresh-2", session.load().orElseThrow().refreshToken());
    }

    @Test
    void unauthorizedRefreshIsReportedAsRejected() throws Exception {
        CloudSyncSession session = session();
        session.persist(new CloudSyncSession.Session(
            "https://cloud.example", "biz", "old-token", "refresh-1",
            "owner", List.of(), null, null, null, null, null));
        CloudSyncSession.Session stale = session.load().orElseThrow();

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RestClient client = builder.baseUrl("https://cloud.example").build();
        server.expect(requestTo("https://cloud.example/api/v1/auth/refresh"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        CloudSyncSession.RefreshOutcome outcome = session.refreshChecked(client, stale);
        assertTrue(outcome.rejected());
        assertTrue(outcome.session().isEmpty());
        server.verify();
    }

    private static String jwt(long expEpochSeconds) {
        try {
            String header = base64Url("{\"alg\":\"HS256\",\"typ\":\"JWT\"}");
            String payload = base64Url(
                new ObjectMapper().writeValueAsString(Map.of("exp", expEpochSeconds)));
            return header + "." + payload + ".sig";
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String base64Url(String value) {
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
