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

class DesktopStockCursorTest {

    @TempDir
    Path temp;

    @Test
    void readsTheReconcileBaselineFromTheMarker() throws Exception {
        Path conf = Files.createDirectories(temp.resolve("conf"));
        Instant at = Instant.parse("2026-12-15T08:30:00Z");
        Files.writeString(conf.resolve("stock-reconciled"), at.toString(), StandardCharsets.UTF_8);
        DesktopStockCursor cursor = cursor();

        assertEquals(at, cursor.reconciledAt().orElseThrow());
        assertTrue(cursor.isReconciled());
    }

    @Test
    void reportsNoBaselineBeforeTheOneTimeReconcile() {
        DesktopStockCursor cursor = cursor();

        assertTrue(cursor.reconciledAt().isEmpty());
    }

    private DesktopStockCursor cursor() {
        DesktopStockCursor cursor = new DesktopStockCursor(new ObjectMapper());
        ReflectionTestUtils.setField(cursor, "appData", temp.toString());
        return cursor;
    }
}
