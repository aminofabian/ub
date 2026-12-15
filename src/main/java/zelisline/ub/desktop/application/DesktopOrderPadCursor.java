package zelisline.ub.desktop.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * Cursor for the cloud→till order-pad pull, kept in its own file under
 * {@code APP_DATA/conf}. A missing cursor starts at the epoch so the first run
 * pulls the shared list that already exists on the online shop; later runs read
 * only changed rows.
 */
@Service
@Profile("desktop")
@RequiredArgsConstructor
public class DesktopOrderPadCursor {

    private static final Logger log = LoggerFactory.getLogger(DesktopOrderPadCursor.class);

    private final ObjectMapper objectMapper;

    @Value("${APP_DATA:${user.home}/.palmart}")
    private String appData;

    public record Cursor(Instant updatedAt, String id) {}

    public Optional<Cursor> load() {
        Path file = cursorFile();
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(Files.readString(file, StandardCharsets.UTF_8));
            String at = node.path("updatedAt").asText(null);
            if (at == null || at.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new Cursor(Instant.parse(at), node.path("id").asText("")));
        } catch (IOException | RuntimeException e) {
            log.warn("[DesktopOrderPad] could not read cursor: {}", e.getMessage());
            return Optional.empty();
        }
    }

    public void save(Cursor cursor) {
        try {
            Path confDir = Path.of(appData).resolve("conf");
            Files.createDirectories(confDir);
            ObjectNode node = objectMapper.createObjectNode();
            node.put("updatedAt", cursor.updatedAt().toString());
            node.put("id", cursor.id() == null ? "" : cursor.id());
            Files.writeString(
                cursorFile(),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node),
                StandardCharsets.UTF_8
            );
        } catch (IOException e) {
            log.warn("[DesktopOrderPad] could not write cursor: {}", e.getMessage());
        }
    }

    private Path cursorFile() {
        return Path.of(appData).resolve("conf/order-pad-cursor.json");
    }
}
