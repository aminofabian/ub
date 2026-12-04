package zelisline.ub.desktop.device;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Sites allowed to use this PC's print bridge (ADR 0075), through the shell's
 * token-only routes {@code /origins…} in {@code desktop/src-tauri/src/devices.rs}.
 *
 * <p>Every call carries the shell's per-launch bridge token
 * ({@code APP_DESKTOP_BRIDGE_TOKEN}), so only this JVM can change the list — a
 * web page on the PC cannot allow itself. The shell's JSON
 * ({@code {"approved":[…],"pending":[…]}}) is passed through unchanged. Never
 * throws: an unreachable or older shell comes back as {@link Reply#unavailable()},
 * and a refused site as a 400 with {@code rejected}.
 */
@Component
@Profile("desktop")
@Slf4j
public class PrintBridgeSitesClient {

    /** Body when the shell cannot be reached or does not have the routes yet. */
    static final String UNAVAILABLE_JSON = "{\"approved\":[],\"pending\":[],\"unavailable\":true}";

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build();

    private final String sidecarUrl;
    private final String bridgeToken;

    @Autowired
    public PrintBridgeSitesClient(
        @Value("${app.desktop.device.sidecar-url:http://127.0.0.1:19500}") String sidecarUrl
    ) {
        this(sidecarUrl, System.getenv().getOrDefault("APP_DESKTOP_BRIDGE_TOKEN", ""));
    }

    PrintBridgeSitesClient(String sidecarUrl, String bridgeToken) {
        this.sidecarUrl = sidecarUrl.endsWith("/")
            ? sidecarUrl.substring(0, sidecarUrl.length() - 1)
            : sidecarUrl;
        this.bridgeToken = bridgeToken == null ? "" : bridgeToken;
    }

    /** The shell's HTTP status and JSON body. */
    public record Reply(int status, String json) {
        static Reply unavailable() {
            return new Reply(502, UNAVAILABLE_JSON);
        }
    }

    public Reply list() {
        return send("GET", "/origins", null);
    }

    public Reply approve(String origin) {
        return send("POST", "/origins/approve", origin);
    }

    public Reply remove(String origin) {
        return send("POST", "/origins/remove", origin);
    }

    /** "Don't allow": hides a waiting site until the bridge restarts. */
    public Reply dismiss(String origin) {
        return send("POST", "/origins/dismiss", origin);
    }

    private Reply send(String method, String path, String origin) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(sidecarUrl + path))
                .timeout(Duration.ofSeconds(10))
                .header("X-Kiosk-Bridge-Token", bridgeToken)
                .header("Content-Type", "text/plain; charset=utf-8")
                .method(method, origin == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(origin.trim(), StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body() == null ? "" : response.body().trim();
            if (response.statusCode() == 400) {
                // The shell explains in plain text ("only an https site address can be allowed").
                return new Reply(400, "{\"rejected\":\"" + escape(body.isEmpty() ? "Not allowed." : body) + "\"}");
            }
            if (!body.startsWith("{")) {
                // e.g. 403 "forbidden" (token mismatch) or 404 from a shell without the routes
                log.warn("Print bridge sites {} {} → HTTP {}", method, path, response.statusCode());
                return Reply.unavailable();
            }
            return new Reply(response.statusCode(), body);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.debug("Print bridge sites {} {} failed: {}", method, path, e.toString());
            return Reply.unavailable();
        }
    }

    /** JSON string escaping for the shell's short plain-text refusals. */
    static String escape(String s) {
        StringBuilder out = new StringBuilder(Math.min(s.length(), 200) + 8);
        for (int i = 0; i < s.length() && i < 200; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
