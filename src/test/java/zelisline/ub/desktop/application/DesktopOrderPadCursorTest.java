package zelisline.ub.desktop.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

class DesktopOrderPadCursorTest {

    @TempDir
    Path temp;

    @Test
    void readsTheOrderPadCursor() throws Exception {
        Path conf = Files.createDirectories(temp.resolve("conf"));
        Instant at = Instant.parse("2026-12-15T09:45:00Z");
        Files.writeString(
            conf.resolve("order-pad-cursor.json"),
            "{\"updatedAt\":\"" + at + "\",\"id\":\"op-9\"}",
            StandardCharsets.UTF_8
        );

        DesktopOrderPadCursor.Cursor cursor = cursor().load().orElseThrow();

        assertEquals(at, cursor.updatedAt());
        assertEquals("op-9", cursor.id());
    }

    @Test
    void reportsNoCursorOnFirstRun() {
        assertTrue(cursor().load().isEmpty());
    }

    private DesktopOrderPadCursor cursor() {
        DesktopOrderPadCursor cursor = new DesktopOrderPadCursor(new ObjectMapper());
        ReflectionTestUtils.setField(cursor, "appData", temp.toString());
        return cursor;
    }
}
