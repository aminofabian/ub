package zelisline.ub.desktop.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import zelisline.ub.identity.api.dto.LoginResponse;
import zelisline.ub.identity.api.dto.RefreshRequest;
import zelisline.ub.identity.application.RefreshTokenCookieSupport;
import zelisline.ub.identity.application.SessionClientHeaders;

/**
 * Owns the {@code APP_DATA/conf/cloud-sync.json} mapping between the desktop
 * install and the online shop: cloud origin, cloud business id, session tokens
 * and the cloud owner user id (used to attribute pushed sales).
 *
 * <p>Written by {@link DesktopConnectService} at connect time; refreshed here
 * when the stored access token expires (the cloud's {@code /api/v1/auth/refresh}
 * exchanges the stored refresh token for a fresh pair).
 *
 * <p>Also persists the incremental pull cursors so a re-sync resumes where it
 * left off: {@code lastSalesPullAt} (cloud sales), {@code lastMessagesPullAt}
 * (storefront Talk to Us messages + their reply threads — advanced to the
 * newest activity timestamp seen), {@code lastSuppliesPullAt} (cloud-entered
 * Path B supplies) and {@code lastWebOrdersPullAt} (storefront web orders).
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class CloudSyncSession {

    private static final Logger log = LoggerFactory.getLogger(CloudSyncSession.class);

    private final ObjectMapper objectMapper;

    /**
     * Serializes every read-modify-write of cloud-sync.json. Callers can
     * overlap (a 401-driven token refresh on an @Async push thread racing the
     * scheduled flush advancing a cursor); without this a stale snapshot could
     * drop a rotated token or regress a cursor.
     */
    private final Object lock = new Object();

    /**
     * Serializes token exchanges. The file {@link #lock} protects read-merge-write;
     * this one makes sure two 401s on the same stale access token cannot both
     * spend the refresh token (and each invalidate the other's new access JWT).
     */
    private final Object refreshLock = new Object();

    @Value("${APP_DATA:${user.home}/.palmart}")
    private String appData;

    public record Session(
            String origin,
            String cloudBusinessId,
            String accessToken,
            String refreshToken,
            String ownerUserId,
            List<String> staffIds,
            java.time.Instant lastSalesPullAt,
            java.time.Instant lastMessagesPullAt,
            java.time.Instant lastSuppliesPullAt,
            java.time.Instant lastWebOrdersPullAt,
            java.time.Instant lastCustomersPullAt
    ) {
        public Session {
            staffIds = staffIds == null ? List.of() : List.copyOf(staffIds);
        }
    }

    public Optional<Session> load() {
        Path file = mappingFile();
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(Files.readString(file, StandardCharsets.UTF_8));
            List<String> staffIds = new ArrayList<>();
            JsonNode staffNode = node.path("staffIds");
            if (staffNode.isArray()) {
                staffNode.forEach(id -> {
                    String value = id.asText(null);
                    if (value != null && !value.isBlank()) {
                        staffIds.add(value);
                    }
                });
            }
            return Optional.of(new Session(
                node.path("origin").asText(null),
                node.path("cloudBusinessId").asText(null),
                node.path("accessToken").asText(null),
                node.path("refreshToken").asText(null),
                node.path("ownerUserId").asText(null),
                staffIds,
                readInstant(node, "lastSalesPullAt"),
                readInstant(node, "lastMessagesPullAt"),
                readInstant(node, "lastSuppliesPullAt"),
                readInstant(node, "lastWebOrdersPullAt"),
                readInstant(node, "lastCustomersPullAt")
            ));
        } catch (IOException | RuntimeException e) {
            log.warn("[CloudSync] could not read cloud-sync.json: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private static java.time.Instant readInstant(JsonNode node, String field) {
        String value = node.path(field).asText(null);
        return value == null ? null : java.time.Instant.parse(value);
    }

    public void persist(Session session) {
        persist(
            session.origin(),
            session.cloudBusinessId(),
            session.accessToken(),
            session.refreshToken(),
            session.ownerUserId(),
            session.staffIds(),
            session.lastSalesPullAt(),
            session.lastMessagesPullAt(),
            session.lastSuppliesPullAt(),
            session.lastWebOrdersPullAt(),
            session.lastCustomersPullAt()
        );
    }

    /**
     * Replace the online-shop identity/tokens after a connect or reconnect while
     * keeping the freshest cursors and staff mapping already on disk. This is a
     * fresh login, so its tokens win over an in-flight refresh (the refresh's
     * post-check sees the token changed and discards its result).
     */
    public void replaceSession(Session incoming) {
        synchronized (lock) {
            synchronized (this) {
                Session base = load().orElse(null);
                Session next = incoming;
                if (base != null && sameLink(base, incoming)) {
                    next = new Session(
                        incoming.origin(),
                        incoming.cloudBusinessId(),
                        incoming.accessToken(),
                        incoming.refreshToken(),
                        incoming.ownerUserId(),
                        base.staffIds(),
                        base.lastSalesPullAt(),
                        base.lastMessagesPullAt(),
                        base.lastSuppliesPullAt(),
                        base.lastWebOrdersPullAt(),
                        base.lastCustomersPullAt()
                    );
                }
                persist(next);
            }
        }
    }

    private static boolean sameLink(Session a, Session b) {
        return a != null && b != null
            && java.util.Objects.equals(a.origin(), b.origin())
            && java.util.Objects.equals(a.cloudBusinessId(), b.cloudBusinessId());
    }

    /** Re-persist the session with a fresh staff id list (after a pull). */
    public void persistStaffIds(Session current, List<String> staffIds) {
        synchronized (lock) {
            Session base = load().orElse(current);
            persist(
                base.origin(), base.cloudBusinessId(), base.accessToken(),
                base.refreshToken(), base.ownerUserId(), staffIds,
                base.lastSalesPullAt(), base.lastMessagesPullAt(),
                base.lastSuppliesPullAt(), base.lastWebOrdersPullAt(),
                base.lastCustomersPullAt());
        }
    }

    /** Re-persist the session with the cloud-sales pull cursor advanced. */
    public void persistLastSalesPullAt(Session current, java.time.Instant lastSalesPullAt) {
        synchronized (lock) {
            Session base = load().orElse(current);
            persist(
                base.origin(), base.cloudBusinessId(), base.accessToken(),
                base.refreshToken(), base.ownerUserId(), base.staffIds(),
                lastSalesPullAt, base.lastMessagesPullAt(),
                base.lastSuppliesPullAt(), base.lastWebOrdersPullAt(),
                base.lastCustomersPullAt());
        }
    }

    /** Re-persist the session with the cloud-messages pull cursor advanced. */
    public void persistLastMessagesPullAt(Session current, java.time.Instant lastMessagesPullAt) {
        synchronized (lock) {
            Session base = load().orElse(current);
            persist(
                base.origin(), base.cloudBusinessId(), base.accessToken(),
                base.refreshToken(), base.ownerUserId(), base.staffIds(),
                base.lastSalesPullAt(), lastMessagesPullAt,
                base.lastSuppliesPullAt(), base.lastWebOrdersPullAt(),
                base.lastCustomersPullAt());
        }
    }

    /** Re-persist the session with the cloud-supplies pull cursor advanced. */
    public void persistLastSuppliesPullAt(Session current, java.time.Instant lastSuppliesPullAt) {
        synchronized (lock) {
            Session base = load().orElse(current);
            persist(
                base.origin(), base.cloudBusinessId(), base.accessToken(),
                base.refreshToken(), base.ownerUserId(), base.staffIds(),
                base.lastSalesPullAt(), base.lastMessagesPullAt(),
                lastSuppliesPullAt, base.lastWebOrdersPullAt(),
                base.lastCustomersPullAt());
        }
    }

    /** Re-persist the session with the cloud web-orders pull cursor advanced. */
    public void persistLastWebOrdersPullAt(Session current, java.time.Instant lastWebOrdersPullAt) {
        synchronized (lock) {
            Session base = load().orElse(current);
            persist(
                base.origin(), base.cloudBusinessId(), base.accessToken(),
                base.refreshToken(), base.ownerUserId(), base.staffIds(),
                base.lastSalesPullAt(), base.lastMessagesPullAt(),
                base.lastSuppliesPullAt(), lastWebOrdersPullAt,
                base.lastCustomersPullAt());
        }
    }

    /** Re-persist the session with the customer-directory pull cursor advanced. */
    public void persistLastCustomersPullAt(Session current, java.time.Instant lastCustomersPullAt) {
        synchronized (lock) {
            Session base = load().orElse(current);
            persist(
                base.origin(), base.cloudBusinessId(), base.accessToken(),
                base.refreshToken(), base.ownerUserId(), base.staffIds(),
                base.lastSalesPullAt(), base.lastMessagesPullAt(),
                base.lastSuppliesPullAt(), base.lastWebOrdersPullAt(),
                lastCustomersPullAt);
        }
    }

    public void persist(
            String origin,
            String cloudBusinessId,
            String accessToken,
            String refreshToken,
            String ownerUserId) {
        persist(origin, cloudBusinessId, accessToken, refreshToken, ownerUserId, List.of(), null, null, null, null, null);
    }

    public void persist(
            String origin,
            String cloudBusinessId,
            String accessToken,
            String refreshToken,
            String ownerUserId,
            List<String> staffIds) {
        persist(origin, cloudBusinessId, accessToken, refreshToken, ownerUserId, staffIds, null, null, null, null, null);
    }

    public void persist(
            String origin,
            String cloudBusinessId,
            String accessToken,
            String refreshToken,
            String ownerUserId,
            List<String> staffIds,
            java.time.Instant lastSalesPullAt) {
        persist(origin, cloudBusinessId, accessToken, refreshToken, ownerUserId, staffIds,
            lastSalesPullAt, null, null, null, null);
    }

    public void persist(
            String origin,
            String cloudBusinessId,
            String accessToken,
            String refreshToken,
            String ownerUserId,
            List<String> staffIds,
            java.time.Instant lastSalesPullAt,
            java.time.Instant lastMessagesPullAt) {
        persist(origin, cloudBusinessId, accessToken, refreshToken, ownerUserId, staffIds,
            lastSalesPullAt, lastMessagesPullAt, null, null, null);
    }

    public void persist(
            String origin,
            String cloudBusinessId,
            String accessToken,
            String refreshToken,
            String ownerUserId,
            List<String> staffIds,
            java.time.Instant lastSalesPullAt,
            java.time.Instant lastMessagesPullAt,
            java.time.Instant lastSuppliesPullAt) {
        persist(origin, cloudBusinessId, accessToken, refreshToken, ownerUserId, staffIds,
            lastSalesPullAt, lastMessagesPullAt, lastSuppliesPullAt, null, null);
    }

    public synchronized void persist(
            String origin,
            String cloudBusinessId,
            String accessToken,
            String refreshToken,
            String ownerUserId,
            List<String> staffIds,
            java.time.Instant lastSalesPullAt,
            java.time.Instant lastMessagesPullAt,
            java.time.Instant lastSuppliesPullAt,
            java.time.Instant lastWebOrdersPullAt,
            java.time.Instant lastCustomersPullAt) {
        try {
            Path confDir = Path.of(appData).resolve("conf");
            Files.createDirectories(confDir);
            ObjectNode node = objectMapper.createObjectNode();
            node.put("origin", origin);
            node.put("cloudBusinessId", cloudBusinessId);
            if (accessToken != null && !accessToken.isBlank()) {
                node.put("accessToken", accessToken);
            }
            if (refreshToken != null && !refreshToken.isBlank()) {
                node.put("refreshToken", refreshToken);
            }
            if (ownerUserId != null && !ownerUserId.isBlank()) {
                node.put("ownerUserId", ownerUserId);
            }
            if (staffIds != null) {
                com.fasterxml.jackson.databind.node.ArrayNode arr = node.putArray("staffIds");
                staffIds.stream().filter(id -> id != null && !id.isBlank()).forEach(arr::add);
            }
            if (lastSalesPullAt != null) {
                node.put("lastSalesPullAt", lastSalesPullAt.toString());
            }
            if (lastMessagesPullAt != null) {
                node.put("lastMessagesPullAt", lastMessagesPullAt.toString());
            }
            if (lastSuppliesPullAt != null) {
                node.put("lastSuppliesPullAt", lastSuppliesPullAt.toString());
            }
            if (lastWebOrdersPullAt != null) {
                node.put("lastWebOrdersPullAt", lastWebOrdersPullAt.toString());
            }
            if (lastCustomersPullAt != null) {
                node.put("lastCustomersPullAt", lastCustomersPullAt.toString());
            }
            node.put("connectedAt", Instant.now().toString());
            Path target = mappingFile();
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.writeString(
                tmp,
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node),
                StandardCharsets.UTF_8
            );
            try {
                Files.move(
                    tmp,
                    target,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE
                );
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            log.warn("[CloudSync] could not write cloud-sync.json: {}", e.getMessage());
        }
    }

    public enum RefreshFailure {
        NONE,
        NO_REFRESH_TOKEN,
        UNAUTHORIZED,
        UNREACHABLE,
        OTHER
    }

    public record RefreshOutcome(Optional<Session> session, RefreshFailure failure) {
        /** The cloud explicitly rejected (or we had no) refresh credential. */
        public boolean rejected() {
            return failure == RefreshFailure.UNAUTHORIZED || failure == RefreshFailure.NO_REFRESH_TOKEN;
        }
    }

    /**
     * Exchange the stored refresh token for a fresh access/refresh pair.
     * Returns an empty session when there is no refresh token or the cloud
     * rejects it (the owner must reconnect).
     */
    public Optional<Session> refresh(RestClient client, Session current) {
        return refreshChecked(client, current).session();
    }

    /**
     * Same exchange, with the reason a failure happened. Callers that may have
     * a way to re-authenticate (the local owner sign-in) must only do so when
     * {@link RefreshOutcome#rejected()} — never on an unreachable cloud, where
     * a password attempt would just queue failed-login counters.
     */
    public RefreshOutcome refreshChecked(RestClient client, Session current) {
        if (current == null) {
            return new RefreshOutcome(Optional.empty(), RefreshFailure.OTHER);
        }
        synchronized (refreshLock) {
            Session base;
            synchronized (lock) {
                base = load().orElse(current);
                if (!sameLink(base, current)) {
                    log.warn("[CloudSync] refusing to refresh a stale link ({} -> {})",
                        current.origin(), base.origin());
                    return new RefreshOutcome(Optional.empty(), RefreshFailure.OTHER);
                }
                if (base.refreshToken() == null || base.refreshToken().isBlank()) {
                    return new RefreshOutcome(Optional.empty(), RefreshFailure.NO_REFRESH_TOKEN);
                }
                // Another thread already exchanged this exact stale token while
                // we were arriving here. Use its fresh session instead of
                // rotating again and invalidating its access JWT.
                if (!java.util.Objects.equals(base.accessToken(), current.accessToken())
                        && isAccessTokenUsable(base, Duration.ofSeconds(60))) {
                    return new RefreshOutcome(Optional.of(base), RefreshFailure.NONE);
                }
            }
            try {
                // Platform apex hosts (palmart.co.ke, kiosk.zelisline.com) need the
                // X-Tenant-Id header to route the refresh to the right tenant. The
                // refresh token is sent in the body; when cookie-mode auth is on,
                // the response rotates it via the httpOnly `ub.refresh` cookie.
                ResponseEntity<LoginResponse> response = client
                    .post()
                    .uri("/api/v1/auth/refresh")
                    .header("X-Tenant-Id", base.cloudBusinessId())
                    .header("X-Kiosk-Client", "native")
                    .header(SessionClientHeaders.SESSION_KIND_HEADER, SessionClientHeaders.DESKTOP_TILL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RefreshRequest(base.refreshToken()))
                    .retrieve()
                    .toEntity(LoginResponse.class);
                LoginResponse resp = response.getBody();
                if (resp == null || resp.accessToken() == null || resp.accessToken().isBlank()) {
                    return new RefreshOutcome(Optional.empty(), RefreshFailure.OTHER);
                }
                String refreshToken = resp.refreshToken();
                if (refreshToken == null || refreshToken.isBlank()) {
                    refreshToken = extractRefreshCookie(response.getHeaders());
                }
                if (refreshToken == null || refreshToken.isBlank()) {
                    refreshToken = base.refreshToken();
                }
                synchronized (lock) {
                    synchronized (this) {
                        Session latest = load().orElse(base);
                        if (!sameLink(latest, base)) {
                            return new RefreshOutcome(Optional.empty(), RefreshFailure.OTHER);
                        }
                        boolean tokensChanged =
                            !java.util.Objects.equals(latest.accessToken(), base.accessToken())
                            || !java.util.Objects.equals(latest.refreshToken(), base.refreshToken());
                        if (tokensChanged) {
                            // A reconnect or another refresh won while this
                            // exchange was in flight. Never overwrite it.
                            return isAccessTokenUsable(latest, Duration.ofSeconds(60))
                                ? new RefreshOutcome(Optional.of(latest), RefreshFailure.NONE)
                                : new RefreshOutcome(Optional.empty(), RefreshFailure.OTHER);
                        }
                        // Cursors/staff may have advanced meanwhile: merge the
                        // tokens onto the freshest session, not the snapshot.
                        Session next = new Session(
                            latest.origin(),
                            latest.cloudBusinessId(),
                            resp.accessToken(),
                            refreshToken,
                            latest.ownerUserId(),
                            latest.staffIds(),
                            latest.lastSalesPullAt(),
                            latest.lastMessagesPullAt(),
                            latest.lastSuppliesPullAt(),
                            latest.lastWebOrdersPullAt(),
                            latest.lastCustomersPullAt()
                        );
                        persist(next);
                        log.info("[CloudSync] refreshed cloud session for {}", latest.origin());
                        return new RefreshOutcome(Optional.of(next), RefreshFailure.NONE);
                    }
                }
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                RefreshFailure failure = status == 401
                    ? RefreshFailure.UNAUTHORIZED
                    : RefreshFailure.OTHER;
                log.warn("[CloudSync] token refresh got HTTP {} for {}", status, base.origin());
                return new RefreshOutcome(Optional.empty(), failure);
            } catch (ResourceAccessException e) {
                log.warn("[CloudSync] token refresh could not reach {}: {}",
                    base.origin(), e.getMessage());
                return new RefreshOutcome(Optional.empty(), RefreshFailure.UNREACHABLE);
            } catch (Exception e) {
                log.warn("[CloudSync] token refresh failed: {}", e.getMessage());
                return new RefreshOutcome(Optional.empty(), RefreshFailure.OTHER);
            }
        }
    }

    /**
     * True when the access JWT still has at least {@code minValidity} left.
     * An opaque/malformed token answers false so callers refresh it.
     */
    public boolean isAccessTokenUsable(Session session, Duration minValidity) {
        if (session == null || session.accessToken() == null || session.accessToken().isBlank()) {
            return false;
        }
        String[] parts = session.accessToken().split("\\.");
        if (parts.length < 2) {
            return false;
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode node = objectMapper.readTree(payload);
            long exp = node.path("exp").asLong(0L);
            return exp > 0
                && Instant.now().plus(minValidity).isBefore(Instant.ofEpochSecond(exp));
        } catch (Exception e) {
            return false;
        }
    }

    private static String extractRefreshCookie(HttpHeaders headers) {
        if (headers == null) {
            return null;
        }
        java.util.List<String> setCookies = headers.get(HttpHeaders.SET_COOKIE);
        if (setCookies == null) {
            return null;
        }
        String prefix = RefreshTokenCookieSupport.COOKIE_NAME + "=";
        for (String cookie : setCookies) {
            String first = cookie.trim();
            int semi = first.indexOf(';');
            if (semi >= 0) {
                first = first.substring(0, semi);
            }
            if (first.startsWith(prefix)) {
                return first.substring(prefix.length());
            }
        }
        return null;
    }

    private Path mappingFile() {
        return Path.of(appData).resolve("conf/cloud-sync.json");
    }

    /** Drop the cloud↔till mapping so a fresh connect can write a new one. */
    public void clear() {
        Path file = mappingFile();
        try {
            if (Files.exists(file)) {
                Files.delete(file);
                log.info("[CloudSync] cleared {}", file);
            }
        } catch (IOException e) {
            log.warn("[CloudSync] could not clear cloud-sync.json: {}", e.getMessage());
        }
    }
}
