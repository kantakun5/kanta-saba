package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChatLogTest {
    @TempDir
    Path dir;

    @Test
    void dropsCommandsOldLinesAndOversizedTail() throws Exception {
        Path file = dir.resolve("chat-log.tsv");
        ChatLog log = new ChatLog(file, 24, 220);
        log.append("mc", "alice", "/spawn", 1_000);
        log.append("mc", "alice", "   ", 1_000);
        log.append("pm", "alice", "secret", 1_000);
        log.append("mc", "alice", "old talk", 0);
        log.append("mc", "bob", "x".repeat(40), 25L * 3_600_000L);
        log.append("dc", "cara", "y".repeat(40), 25L * 3_600_000L + 5);
        log.append("vc", "dee", "voice line", 25L * 3_600_000L + 6);
        assertTrue(log.lines(25L * 3_600_000L + 5).stream().noneMatch(line -> line.message().startsWith("/")));
        assertTrue(log.lines(25L * 3_600_000L + 5).stream().noneMatch(line -> line.message().equals("old talk")));
        assertTrue(log.lines(25L * 3_600_000L + 6).stream().anyMatch(line -> "vc".equals(line.source())));
        assertTrue(log.lines(25L * 3_600_000L + 6).size() <= 4);
        assertTrue(Files.size(file) <= 220);

        ChatLog reloaded = new ChatLog(file, 24, 220);
        assertEquals(log.lines(25L * 3_600_000L + 5).size(), reloaded.lines(25L * 3_600_000L + 5).size());
    }

    @Test
    void countsLinesAfterQuit() {
        ChatLog log = new ChatLog(dir.resolve("count.tsv"), 24, 50_000);
        long quit = 5_000;
        log.append("mc", "ann", "before", quit);
        log.append("mc", "ann", "after one", quit + 10);
        log.append("dc", "bee", "after two", quit + 20);
        assertEquals(2, log.countAfter(quit, quit + 30));
    }

    @Test
    void absenceRoundTrip() {
        Path file = dir.resolve("last-quit.tsv");
        AbsenceTracker tracker = new AbsenceTracker(file);
        UUID id = UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
        tracker.markQuit(id, 42);
        AbsenceTracker loaded = new AbsenceTracker(file);
        loaded.load();
        assertEquals(42L, loaded.lastQuit(id));
    }
}
