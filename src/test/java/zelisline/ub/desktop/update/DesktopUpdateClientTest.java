package zelisline.ub.desktop.update;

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
 * Pins the JVM ↔ shell updater contract ({@code desktop/src-tauri/src/updater.rs}):
 * routes, methods, the bridge-token header, and pass-through of the shell's JSON.
 */
class DesktopUpdateClientTest {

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
            seen.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath()
                + " token=" + exchange.getRequestHeaders().getFirst("X-Kiosk-Bridge-Token"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    void statusIsAGetWithTheBridgeToken() throws IOException {
        AtomicReference<String> seen = new AtomicReference<>();
        String json = "{\"enabled\":true,\"state\":\"up-to-date\"}";
        DesktopUpdateClient client = new DesktopUpdateClient(server(200, json, seen), "secret");

        DesktopUpdateClient.Reply reply = client.status();

        assertThat(seen.get()).isEqualTo("GET /update token=secret");
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.json()).isEqualTo(json);
    }

    @Test
    void actionsPostToTheirRoutes() throws IOException {
        AtomicReference<String> seen = new AtomicReference<>();
        DesktopUpdateClient client = new DesktopUpdateClient(server(202, "{}", seen), "t");

        client.check();
        assertThat(seen.get()).isEqualTo("POST /update/check token=t");
        client.download();
        assertThat(seen.get()).isEqualTo("POST /update/download token=t");
        client.install();
        assertThat(seen.get()).isEqualTo("POST /update/install token=t");
    }

    @Test
    void conflictFromTheShellIsPassedThrough() throws IOException {
        AtomicReference<String> seen = new AtomicReference<>();
        String json = "{\"enabled\":true,\"state\":\"available\",\"rejected\":\"Download the update first.\"}";
        DesktopUpdateClient client = new DesktopUpdateClient(server(409, json, seen), "t");

        DesktopUpdateClient.Reply reply = client.install();

        assertThat(reply.status()).isEqualTo(409);
        assertThat(reply.json()).isEqualTo(json);
    }

    @Test
    void forbiddenPlainTextBecomesUnavailable() throws IOException {
        AtomicReference<String> seen = new AtomicReference<>();
        DesktopUpdateClient client = new DesktopUpdateClient(server(403, "forbidden", seen), "wrong");

        DesktopUpdateClient.Reply reply = client.status();

        assertThat(reply.status()).isEqualTo(502);
        assertThat(reply.json()).isEqualTo(DesktopUpdateClient.UNAVAILABLE_JSON);
    }

    @Test
    void deadBridgeIsUnavailableNotAnException() {
        // Port 1 on loopback: nothing listens there.
        DesktopUpdateClient client = new DesktopUpdateClient("http://127.0.0.1:1", "t");

        DesktopUpdateClient.Reply reply = client.check();

        assertThat(reply.status()).isEqualTo(502);
        assertThat(reply.json()).contains("\"state\":\"unavailable\"");
    }
}
