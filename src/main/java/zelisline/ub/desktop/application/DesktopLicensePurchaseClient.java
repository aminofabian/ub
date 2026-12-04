package zelisline.ub.desktop.application;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import zelisline.ub.desktop.device.DesktopDeviceService;
import zelisline.ub.desktop.license.DesktopLicenseInstaller;
import zelisline.ub.desktop.license.LicenseStatus;
import zelisline.ub.desktop.license.MachineFingerprintProvider;

/**
 * Till side of the self-serve licence purchase (ADR 0073). Asks the online
 * shop (with the till's own sign-in) for a pay link for this machine, then
 * picks up the issued licence and installs it — from the popup while it is
 * open, and from every sync otherwise, so the owner never pastes a key.
 *
 * <p>The pending order (id + pay link) is kept in
 * {@code APP_DATA/conf/license-order.json} so a restart does not lose it.
 */
@Service
@Profile("desktop")
public class DesktopLicensePurchaseClient {

    private static final Logger log = LoggerFactory.getLogger(DesktopLicensePurchaseClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final CloudSyncSession cloudSyncSession;
    private final RestClient.Builder restClientBuilder;
    private final MachineFingerprintProvider fingerprintProvider;
    private final DesktopLicenseInstaller installer;
    private final DesktopDeviceService deviceService;
    private final zelisline.ub.desktop.license.DesktopLicenseGuard licenseGuard;
    private final zelisline.ub.desktop.license.LicenseService licenseService;
    private final Path pendingFile;

    public DesktopLicensePurchaseClient(
            CloudSyncSession cloudSyncSession,
            RestClient.Builder restClientBuilder,
            MachineFingerprintProvider fingerprintProvider,
            DesktopLicenseInstaller installer,
            DesktopDeviceService deviceService,
            zelisline.ub.desktop.license.DesktopLicenseGuard licenseGuard,
            zelisline.ub.desktop.license.LicenseService licenseService,
            @Value("${APP_DATA:${user.home}/.palmart}") String appData) {
        this.cloudSyncSession = cloudSyncSession;
        this.restClientBuilder = restClientBuilder;
        this.fingerprintProvider = fingerprintProvider;
        this.installer = installer;
        this.deviceService = deviceService;
        this.licenseGuard = licenseGuard;
        this.licenseService = licenseService;
        this.pendingFile = Path.of(appData).resolve("conf/license-order.json");
    }

    public record Price(String planCode, String label, Integer durationDays, BigDecimal priceKes) {}

    public record Order(String orderId, String planCode, String planLabel, BigDecimal amountKes,
                        String payUrl, Instant linkExpiresAt) {}

    /** Status for the popup. {@code installed} once the paid licence is on this till. */
    public record OrderState(String orderId, String status, String planLabel, BigDecimal amountKes,
                             boolean installed, Instant licenseExpiresAt, String message) {}

    private record CloudOrderView(String orderId, String status, String planLabel, BigDecimal amountKes,
                                  String licenseToken, Instant licenseExpiresAt, Instant linkExpiresAt) {}

    private record Pending(String orderId, String payUrl) {}

    // ── Popup actions ───────────────────────────────────────────────────

    public List<Price> prices() {
        return call(session -> client(session).get()
            .uri("/api/v1/desktop-license/prices")
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(new ParameterizedTypeReference<List<Price>>() {}));
    }

    public Order create(String plan) {
        Order order = call(session -> client(session).post()
            .uri("/api/v1/desktop-license/orders")
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("machineId", fingerprintProvider.get(), "plan", plan == null ? "" : plan))
            .retrieve()
            .body(Order.class));
        if (order == null || order.orderId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The online shop did not create the order");
        }
        savePending(new Pending(order.orderId(), order.payUrl()));
        return order;
    }

    /** Ask the online shop; install the licence as soon as it is issued. */
    public OrderState check(String orderId) {
        CloudOrderView view = call(session -> client(session).get()
            .uri("/api/v1/desktop-license/orders/{id}", orderId)
            .header("Authorization", "Bearer " + session.accessToken())
            .header("X-Tenant-Id", session.cloudBusinessId())
            .accept(MediaType.APPLICATION_JSON)
            .retrieve()
            .body(CloudOrderView.class));
        if (view == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "The online shop did not answer");
        }
        if (view.licenseToken() != null && !view.licenseToken().isBlank()) {
            if (wouldShorten(view.licenseToken())) {
                // An older order answered after a newer, longer licence was
                // installed: keep the longer one.
                clearPending(orderId);
                return new OrderState(view.orderId(), view.status(), view.planLabel(), view.amountKes(),
                    true, view.licenseExpiresAt(), "This computer already has a longer licence.");
            }
            LicenseStatus status = installer.install(view.licenseToken());
            clearPending(orderId);
            log.info("[DesktopLicence] paid licence for order {} installed ({})", orderId, status.state());
            return new OrderState(view.orderId(), view.status(), view.planLabel(), view.amountKes(),
                true, view.licenseExpiresAt(), "Licence installed. Thank you!");
        }
        if ("EXPIRED".equals(view.status())) {
            clearPending(orderId);
        }
        return new OrderState(view.orderId(), view.status(), view.planLabel(), view.amountKes(),
            false, null, null);
    }

    /** True when the till already holds a valid licence that lasts longer than {@code token}'s. */
    private boolean wouldShorten(String token) {
        LicenseStatus current = licenseGuard.currentStatus();
        if (current == null || !"active".equals(current.state())) {
            return false;
        }
        zelisline.ub.desktop.license.LicensePayload incoming = licenseService.decodeAndVerify(token);
        if (incoming == null) {
            return false; // let the installer report it
        }
        if (current.expiresAt() == null) {
            return incoming.expiresAt() != null; // perpetual already
        }
        return incoming.expiresAt() != null && incoming.expiresAt().isBefore(current.expiresAt());
    }

    /** Open this order's pay page in the system browser. Only the link the online shop gave is used. */
    public void open(String orderId) {
        Pending pending = loadPending();
        if (pending == null || !pending.orderId().equals(orderId) || pending.payUrl() == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No payment link for that order on this till");
        }
        java.net.URI uri;
        try {
            uri = java.net.URI.create(pending.payUrl());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That payment link is not valid");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null
                || uri.getPath() == null || !uri.getPath().startsWith("/desktop-licence/pay")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That payment link is not valid");
        }
        deviceService.openUrl(pending.payUrl());
    }

    /** The open order, if any (the popup resumes it). */
    public Order pending() {
        Pending p = loadPending();
        return p == null ? null : new Order(p.orderId(), null, null, null, p.payUrl(), null);
    }

    /**
     * From each sync: finish a purchase whose popup was closed, then, if the till is still not
     * licensed, take back a licence the shop already paid for. Never raises.
     */
    public void completePendingQuietly() {
        if (cloudSyncSession.load().isEmpty()) {
            return;
        }
        Pending p = loadPending();
        if (p != null) {
            try {
                check(p.orderId());
            } catch (Exception e) {
                log.debug("[DesktopLicence] pending order {} not finished yet: {}", p.orderId(), e.getMessage());
            }
        }
        recoverIssuedQuietly();
    }

    private record CloudCurrentLicence(String licenseToken, Instant licenseExpiresAt) {}

    /** A trial till has nothing to take back; ask the online shop at most this often. */
    static final java.time.Duration RECOVER_EVERY = java.time.Duration.ofMinutes(15);
    private volatile Instant lastRecoverAttempt = Instant.EPOCH;

    /**
     * A till that lost its key (backup restore, reinstall, new database) while the online shop
     * holds a valid licence issued for this machine: install it again, so nobody has to resend
     * and paste it. Does nothing when the till is already licensed or the shop has none.
     */
    void recoverIssuedQuietly() {
        try {
            LicenseStatus current = licenseGuard.currentStatus();
            if (current != null && "active".equals(current.state())) {
                return;
            }
            Instant now = Instant.now();
            if (now.isBefore(lastRecoverAttempt.plus(RECOVER_EVERY))) {
                return;
            }
            lastRecoverAttempt = now;
            CloudCurrentLicence found = call(session -> client(session).get()
                .uri(u -> u.path("/api/v1/desktop-license/current")
                    .queryParam("machineId", fingerprintProvider.get()).build())
                .header("Authorization", "Bearer " + session.accessToken())
                .header("X-Tenant-Id", session.cloudBusinessId())
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(CloudCurrentLicence.class));
            if (found == null || found.licenseToken() == null || found.licenseToken().isBlank()) {
                return;
            }
            LicenseStatus status = installer.install(found.licenseToken());
            log.info("[DesktopLicence] took back this machine's paid licence from the online shop ({})",
                status.state());
        } catch (Exception e) {
            log.debug("[DesktopLicence] no licence to take back: {}", e.getMessage());
        }
    }

    // ── Cloud calls ─────────────────────────────────────────────────────

    private RestClient client(CloudSyncSession.Session session) {
        return restClientBuilder.baseUrl(session.origin()).build();
    }

    private <T> T call(Function<CloudSyncSession.Session, T> request) {
        CloudSyncSession.Session session = cloudSyncSession.load().orElseThrow(() ->
            new ResponseStatusException(HttpStatus.CONFLICT,
                "Connect this till to your online shop first (Settings → Desktop), then try again."));
        try {
            return request.apply(session);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 401) {
                CloudSyncSession.Session refreshed = cloudSyncSession
                    .refresh(client(session), session).orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                            "Your online-shop sign-in has expired. Reconnect in Settings → Desktop."));
                try {
                    return request.apply(refreshed);
                } catch (RestClientResponseException e2) {
                    throw translate(e2);
                }
            }
            throw translate(e);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "Could not reach your online shop. Check the internet connection and try again.");
        }
    }

    private static ResponseStatusException translate(RestClientResponseException e) {
        int code = e.getStatusCode().value();
        if (code == 403) {
            return new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Only the shop owner can buy a licence. Connect this till with the owner's account.");
        }
        String detail = null;
        try {
            JsonNode body = JSON.readTree(e.getResponseBodyAsString(StandardCharsets.UTF_8));
            detail = body.hasNonNull("detail") ? body.get("detail").asText()
                : body.hasNonNull("message") ? body.get("message").asText() : null;
        } catch (Exception ignored) {
            // not JSON
        }
        HttpStatus status = code >= 400 && code < 500 ? HttpStatus.valueOf(code) : HttpStatus.BAD_GATEWAY;
        return new ResponseStatusException(status,
            detail != null && !detail.isBlank() ? detail : "The online shop could not do that right now.");
    }

    // ── Pending order file ──────────────────────────────────────────────

    private synchronized void savePending(Pending p) {
        try {
            Files.createDirectories(pendingFile.getParent());
            Files.writeString(pendingFile, JSON.writeValueAsString(Map.of(
                "orderId", p.orderId(), "payUrl", p.payUrl() == null ? "" : p.payUrl())));
        } catch (IOException e) {
            log.warn("[DesktopLicence] could not remember order {}: {}", p.orderId(), e.getMessage());
        }
    }

    private synchronized Pending loadPending() {
        try {
            if (!Files.exists(pendingFile)) {
                return null;
            }
            JsonNode n = JSON.readTree(Files.readString(pendingFile));
            String id = n.path("orderId").asText("");
            return id.isBlank() ? null : new Pending(id, n.path("payUrl").asText(""));
        } catch (Exception e) {
            return null;
        }
    }

    private synchronized void clearPending(String orderId) {
        Pending p = loadPending();
        if (p != null && p.orderId().equals(orderId)) {
            try {
                Files.deleteIfExists(pendingFile);
            } catch (IOException e) {
                log.debug("[DesktopLicence] could not clear pending order file: {}", e.getMessage());
            }
        }
    }
}
