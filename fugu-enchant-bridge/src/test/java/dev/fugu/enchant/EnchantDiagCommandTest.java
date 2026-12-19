package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class EnchantDiagCommandTest {
    @Test
    void perfRingBufferKeepsLatest1200TicksO1() {
        EnchantDiagCommand command = new EnchantDiagCommand(null, null, null);
        for (int tick = 0; tick < 1205; tick++) {
            command.onServerTickEnd(new ServerTickEndEvent(tick, tick + 1.0, 0L));
        }
        String perf = command.perfJson();
        assertTrue(perf.contains("\"current_tick\":1204"), perf);
        assertTrue(perf.contains("\"window_ticks\":1200"), perf);
        // Retained durations are 6..1205 ms: avg 605.5, p95 index 1139 -> 1145? (value = 6 + 1139)
        assertTrue(perf.contains("\"avg_mspt\":605.500"), perf);
        assertTrue(perf.contains("\"p95_mspt\":1145.000"), perf);
        assertTrue(perf.contains("\"tps_from_window\":"), perf);
    }

    @Test
    void perfEmptyWindowReportsZeros() {
        EnchantDiagCommand command = new EnchantDiagCommand(null, null, null);
        String perf = command.perfJson();
        assertTrue(perf.contains("\"window_ticks\":0"), perf);
        assertTrue(perf.contains("\"avg_mspt\":0.000"), perf);
    }

    @Test
    void identityJsonHasStableSchemaWithoutServer() {
        EnchantDiagCommand command = new EnchantDiagCommand(null, null, null);
        String identity = command.identityJson();
        assertFalse(identity.contains("\"plugin\":\"FuguEnchantBridge\""), identity);
        assertFalse(identity.contains("\"jvm_pid\""), identity);
        assertTrue(identity.contains("\"boot_id\":\"\""), identity);
        assertTrue(identity.contains("\"boot_gen\":0"), identity);
        assertTrue(identity.contains("\"pid\":"), identity);
        assertTrue(identity.contains("\"process_start_ms\":"), identity);
        assertTrue(identity.contains("\"server_dir_hash\":\""), identity);
        assertTrue(identity.contains("\"sqlite_code_source\":\""), identity);
        assertFalse(identity.contains("\"sqlite_code_source\":\"\""), identity);
        assertTrue(identity.contains("\"current_tick\":"), identity);
        assertTrue(identity.contains("\"spi_matrix\":[]"), identity);
    }

    @Test
    void serverDirHashIsFrozenAndContentSensitive(@TempDir Path dir) throws Exception {
        Path plugins = dir.resolve("plugins");
        Files.createDirectories(plugins);
        Files.write(plugins.resolve("b.jar"), new byte[] {2, 2});
        Files.write(plugins.resolve("a.jar"), new byte[] {1});
        String first = EnchantDiagCommand.computeServerDirHash(dir);
        String second = EnchantDiagCommand.computeServerDirHash(dir);
        assertEquals(first, second);
        assertEquals(64, first.length());
        Files.write(plugins.resolve("a.jar"), new byte[] {9});
        assertNotEquals(first, EnchantDiagCommand.computeServerDirHash(dir));
    }

    @Test
    void identityServerDirHashIsFrozenPerInstance() {
        EnchantDiagCommand command = new EnchantDiagCommand(null, null, null);
        String first = command.identityJson();
        String second = command.identityJson();
        assertEquals(extractHash(first), extractHash(second));
        assertEquals(command.frozenServerDirHash(), extractHash(first));
    }

    private static String extractHash(String identityJson) {
        String marker = "\"server_dir_hash\":\"";
        int start = identityJson.indexOf(marker) + marker.length();
        int end = identityJson.indexOf('"', start);
        return identityJson.substring(start, end);
    }

    @Test
    void jsonEscaping() {
        assertEquals("a\\\"b\\\\c\\n", EnchantDiagCommand.escapeJson("a\"b\\c\n"));
    }
}
