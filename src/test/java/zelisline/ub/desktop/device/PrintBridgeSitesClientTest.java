package zelisline.ub.desktop.device;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/**
 * Pins the JVM ↔ shell contract for allowed print-bridge sites
 * ({@code desktop/src-tauri/src/devices.rs}, ADR 0075): routes, methods, the
 * bridge-token header, the site as a plain-text body, and pass-through of JSON.
 */
class PrintBridgeSitesClientTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String server(int status, String body, AtomicReference<String> seen) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath()
                + " token=" + exchange.getRequestHeaders().getFirst("X-Kiosk-Bridge-Token")
                + " body=" + sent);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void listIsAGetWithTheTokenAndPassesJsonThrough() throws IOException {
        AtomicReference<String> seen = new AtomicReference<>();
        String json = "{\"approved\":[],\"pending\":[{\"origin\":\"https://duka.example.co.ke\"}]}";
        PrintBridgeSitesClient client = new PrintBridgeSitesClient(server(200, json, seen) + "/", "secret");

        PrintBridgeSitesClient.Reply reply = client.list();

        assertThat(seen.get()).isEqualTo("GET /origins token=secret body=");
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.json()).isEqualTo(json);
    }

    @Test
    void actionsPostTheSiteAsPlainText() throws IOException {
        AtomicReference<String> seen = new AtomicReference<>();
        PrintBridgeSitesClient client = new PrintBridgeSitesClient(server(200, "{}", seen), "t");

        client.approve("  https://duka.example.co.ke ");
        assertThat(seen.get()).isEqualTo("POST /origins/approve token=t body=https://duka.example.co.ke");
        client.remove("https://duka.example.co.ke");
        assertThat(seen.get()).isEqualTo("POST /origins/remove token=t body=https://duka.example.co.ke");
        client.dismiss("https://duka.example.co.ke");
        assertThat(seen.get()).isEqualTo("POST /origins/dismiss token=t body=https://duka.example.co.ke");
    }

    @Test
    void shellRefusalBecomesRejectedJson() throws IOException {
        AtomicReference<String> seen = new AtomicReference<>();
        PrintBridgeSitesClient client = new PrintBridgeSitesClient(
            server(400, "only an https site address can be allowed", seen), "t");

        PrintBridgeSitesClient.Reply reply = client.approve("http://plain.example");

        assertThat(reply.status()).isEqualTo(400);
        assertThat(reply.json()).isEqualTo("{\"rejected\":\"only an https site address can be allowed\"}");
    }

    @Test
    void tokenMismatchOrOlderShellIsUnavailable() throws IOException {
        AtomicReference<String> seen = new AtomicReference<>();
        PrintBridgeSitesClient client = new PrintBridgeSitesClient(server(403, "forbidden", seen), "wrong");
        assertThat(client.list()).isEqualTo(new PrintBridgeSitesClient.Reply(502, PrintBridgeSitesClient.UNAVAILABLE_JSON));

        server.stop(0);
        PrintBridgeSitesClient older = new PrintBridgeSitesClient(server(404, "not found", seen), "t");
        assertThat(older.approve("https://a.example").status()).isEqualTo(502);
    }

    @Test
    void deadShellIsUnavailableNotAnException() {
        PrintBridgeSitesClient client = new PrintBridgeSitesClient("http://127.0.0.1:1", "t");
        assertThat(client.list().status()).isEqualTo(502);
        assertThat(client.approve("https://a.example").json()).contains("\"unavailable\":true");
    }

    @Test
    void escapeKeepsRefusalsValidJson() {
        assertThat(PrintBridgeSitesClient.escape("say \"no\" \\ now\n")).isEqualTo("say \\\"no\\\" \\\\ now\\u000a");
        assertThat(PrintBridgeSitesClient.escape("x".repeat(500))).hasSize(200);
    }
}
