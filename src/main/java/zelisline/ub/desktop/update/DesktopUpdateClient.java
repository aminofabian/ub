package zelisline.ub.desktop.update;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Talks to the shell's updater through the device bridge (Tauri sidecar on
 * :19500, routes {@code /update…} in {@code desktop/src-tauri/src/updater.rs}).
 *
 * <p>Every call carries the shell's per-launch bridge token
 * ({@code APP_DESKTOP_BRIDGE_TOKEN}): installing an update restarts the till,
 * so the sidecar refuses these routes from anything but this JVM. The sidecar's
 * JSON is passed through unchanged. Never throws — an unreachable bridge comes
 * back as {@link Reply#unavailable()}.
 */
@Component
@Profile("desktop")
@Slf4j
public class DesktopUpdateClient {

    /** Status body when the shell cannot be reached (dev JVM, shell restarting). */
    static final String UNAVAILABLE_JSON =
        "{\"enabled\":false,\"state\":\"unavailable\","
            + "\"disabledReason\":\"The desktop app did not answer. Is Kiosk running?\"}";

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build();

    private final String sidecarUrl;
    private final String bridgeToken;

    @Autowired
    public DesktopUpdateClient(
        @Value("${app.desktop.device.sidecar-url:http://127.0.0.1:19500}") String sidecarUrl
    ) {
        this(sidecarUrl, System.getenv().getOrDefault("APP_DESKTOP_BRIDGE_TOKEN", ""));
    }

    DesktopUpdateClient(String sidecarUrl, String bridgeToken) {
        this.sidecarUrl = sidecarUrl.endsWith("/")
            ? sidecarUrl.substring(0, sidecarUrl.length() - 1)
            : sidecarUrl;
        this.bridgeToken = bridgeToken == null ? "" : bridgeToken;
    }

    /** The sidecar's HTTP status and JSON body. */
    public record Reply(int status, String json) {
        static Reply unavailable() {
            return new Reply(502, UNAVAILABLE_JSON);
        }
    }

    public Reply status() {
        return send("GET", "/update");
    }

    public Reply check() {
        return send("POST", "/update/check");
    }

    public Reply download() {
        return send("POST", "/update/download");
    }

    public Reply install() {
        return send("POST", "/update/install");
    }

    private Reply send(String method, String path) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(sidecarUrl + path))
                .timeout(Duration.ofSeconds(10))
                .header("X-Kiosk-Bridge-Token", bridgeToken)
                .method(method, method.equals("GET")
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(new byte[0]))
                .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body();
            if (body == null || body.isBlank() || !body.trim().startsWith("{")) {
                // e.g. 403 "forbidden" (token mismatch) or 404 from an older shell
                log.warn("Updater bridge {} {} → HTTP {}", method, path, response.statusCode());
                return Reply.unavailable();
            }
            return new Reply(response.statusCode(), body);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.debug("Updater bridge {} {} failed: {}", method, path, e.toString());
            return Reply.unavailable();
        }
    }
}
