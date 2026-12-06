package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChatLogTest {
    @TempDir Path dir;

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
        assertTrue(
                log.lines(25L * 3_600_000L + 5).stream()
                        .noneMatch(line -> line.message().startsWith("/")));
        assertTrue(
                log.lines(25L * 3_600_000L + 5).stream()
                        .noneMatch(line -> line.message().equals("old talk")));
        assertTrue(
                log.lines(25L * 3_600_000L + 6).stream()
                        .anyMatch(line -> "vc".equals(line.source())));
        assertTrue(log.lines(25L * 3_600_000L + 6).size() <= 4);
        assertTrue(Files.size(file) <= 220);

        ChatLog reloaded = new ChatLog(file, 24, 220);
        assertEquals(
                log.lines(25L * 3_600_000L + 5).size(),
                reloaded.lines(25L * 3_600_000L + 5).size());
    }

    @Test
    void asyncAppendIsImmediatelyVisibleFlushesCompactsAndSkipsDamagedRows() throws Exception {
        Path file = dir.resolve("async-chat.tsv");
        long now = 25L * 3_600_000L;
        Files.writeString(
                file,
                "broken-row\n"
                        + "bad-ts\tmc\talice\tignored\n"
                        + (now - 1_000L)
                        + "\tmc\talice\texisting\n",
                StandardCharsets.UTF_8);
        List<String> warnings = new ArrayList<>();
        Logger logger = warningLogger(warnings);
        ChatLog log = new ChatLog(file, 24, 260, logger, true);
        try {
            log.append("mc", "bob", "first async", now);
            assertEquals(2, log.lines(now).size());
            assertEquals("first async", log.lines(now).get(1).message());

            log.append("dc", "cara", "z".repeat(120), now + 10);
            log.append("vc", "dee", "w".repeat(120), now + 20);
            log.flushSync();

            assertTrue(Files.size(file) <= 260);
            ChatLog reloaded = new ChatLog(file, 24, 260, logger, false);
            assertEquals(log.lines(now + 20), reloaded.lines(now + 20));
            assertFalse(Files.exists(file.resolveSibling("async-chat.tsv.tmp")));
            assertTrue(warnings.isEmpty());
        } finally {
            log.close();
        }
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
    void absenceRoundTripAndAtomicSave() throws Exception {
        Path file = dir.resolve("last-quit.tsv");
        List<String> warnings = new ArrayList<>();
        AbsenceTracker tracker = new AbsenceTracker(file, warningLogger(warnings), true);
        UUID id = UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
        try {
            tracker.markQuit(id, 42);
            tracker.markQuit(id, 99);
            assertEquals(99L, tracker.lastQuit(id));
            tracker.flushSync();
        } finally {
            tracker.close();
        }
        assertFalse(Files.exists(file.resolveSibling("last-quit.tsv.tmp")));
        AbsenceTracker loaded = new AbsenceTracker(file, warningLogger(warnings));
        loaded.load();
        assertEquals(99L, loaded.lastQuit(id));
        assertTrue(warnings.isEmpty());
    }

    @Test
    void summarySentAtomicRoundTripAndLogsWarningOnIoFailure() throws Exception {
        Path file = dir.resolve("summary-sent.tsv");
        List<String> warnings = new ArrayList<>();
        SummarySent sent = new SummarySent(file, warningLogger(warnings), true);
        UUID id = UUID.randomUUID();
        try {
            sent.mark(id, 1234L);
            assertTrue(sent.already(id, 1234L));
            sent.flushSync();
        } finally {
            sent.close();
        }
        assertFalse(Files.exists(file.resolveSibling("summary-sent.tsv.tmp")));
        SummarySent reloaded = new SummarySent(file, warningLogger(warnings));
        reloaded.load();
        assertTrue(reloaded.already(id, 1234L));
        assertFalse(reloaded.already(id, 5678L));
        assertTrue(warnings.isEmpty());

        // Attempting to write onto a non-empty directory path should log a warning instead of swallowing silently.
        Path dirAsFile = dir.resolve("blocked-dir");
        Files.createDirectories(dirAsFile);
        Files.writeString(dirAsFile.resolve("keep"), "x", StandardCharsets.UTF_8);
        SummarySent failing = new SummarySent(dirAsFile, warningLogger(warnings));
        failing.mark(id, 777L);
        assertFalse(warnings.isEmpty());
    }

    private static Logger warningLogger(List<String> warnings) {
        Logger logger = Logger.getLogger("fugu-chat-log-test-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.addHandler(
                new Handler() {
                    @Override
                    public void publish(LogRecord record) {
                        if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                            warnings.add(record.getMessage());
                        }
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                });
        return logger;
    }
}
