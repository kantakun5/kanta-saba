package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChatSummaryServiceTest {
    @TempDir
    Path dir;

    @Test
    void oneCallServesTheWindowAndManualIsRateLimited() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        AtomicInteger calls = new AtomicInteger();
        ChatLog log = log();
        ChatSummaryService service = service(now, calls, true, null, log);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        log.append("mc", "ann", "森で拠点", now.get());
        ChatSummaryService.Manual manual = service.manual(first);
        assertTrue(manual.announceWorking());
        ChatSummaryService.Lines lines =
                assertInstanceOf(ChatSummaryService.Lines.class, manual.future().join());
        assertEquals("不在中の会話", lines.lines().get(0));
        assertEquals(1, calls.get());

        ChatSummaryService.Note limited =
                assertInstanceOf(ChatSummaryService.Note.class, service.manual(first).future().join());
        assertTrue(limited.text().contains("10分"));
        assertEquals(1, calls.get());

        assertInstanceOf(ChatSummaryService.Lines.class, service.manual(second).future().join());
        assertEquals(1, calls.get());

        now.addAndGet(31 * 60_000L);
        assertInstanceOf(ChatSummaryService.Lines.class, service.manual(second).future().join());
        assertEquals(2, calls.get());
    }

    @Test
    void autoStaysQuietUntilTheGapIsLongEnough() throws Exception {
        AtomicLong now = new AtomicLong(10 * 3_600_000L);
        AtomicInteger calls = new AtomicInteger();
        ChatLog log = log();
        ChatSummaryService service = service(now, calls, true, null, log);
        log.append("mc", "ann", "hello", now.get());
        UUID player = UUID.randomUUID();
        assertInstanceOf(
                ChatSummaryService.Silent.class, service.auto(player, now.get() - 60_000L).join());
        assertEquals(0, calls.get());
        for (int i = 0; i < 20; i++) {
            log.append("mc", "ann", "line " + i, now.get() + i);
        }
        assertInstanceOf(
                ChatSummaryService.Lines.class,
                service.auto(player, now.get() - 4 * 3_600_000L).join());
        assertEquals(1, calls.get());
    }

    @Test
    void missingModelDoesNotCallAndManualSaysOff() {
        AtomicLong now = new AtomicLong(1_000);
        ChatLog log = log();
        log.append("mc", "ann", "hello", now.get());
        ChatSummaryService service = service(now, new AtomicInteger(), false, null, log);
        assertInstanceOf(
                ChatSummaryService.Note.class, service.manual(UUID.randomUUID()).future().join());
        assertInstanceOf(
                ChatSummaryService.Silent.class, service.auto(UUID.randomUUID(), 0L).join());
    }

    @Test
    void sharedInFlightIsOneCall() {
        AtomicLong now = new AtomicLong(5_000);
        AtomicInteger calls = new AtomicInteger();
        ChatLog log = log();
        log.append("mc", "ann", "hello", now.get());
        List<Runnable> queued = new ArrayList<>();
        SummaryLimits limits = new SummaryLimits(true, 180, 1, 5, 10, 30, 8000);
        ChatSummaryService service =
                new ChatSummaryService(
                        log,
                        new SummaryCache(),
                        new SummaryRateLimit(),
                        limits,
                        () ->
                                (system, user) -> {
                                    calls.incrementAndGet();
                                    assertFalseSecret(user);
                                    return "森で会う";
                                },
                        now::get,
                        queued::add);
        ChatSummaryService.Manual first = service.manual(UUID.randomUUID());
        ChatSummaryService.Manual second = service.manual(UUID.randomUUID());
        assertEquals(1, queued.size());
        assertEquals(0, calls.get());
        queued.get(0).run();
        assertEquals(1, calls.get());
        assertInstanceOf(ChatSummaryService.Lines.class, first.future().join());
        assertInstanceOf(ChatSummaryService.Lines.class, second.future().join());
    }

    @Test
    void modelFailureIsAShortNote() {
        AtomicLong now = new AtomicLong(5_000);
        ChatLog log = log();
        log.append("mc", "ann", "hello", now.get());
        ChatSummaryService service =
                service(now, new AtomicInteger(), true, new IOException("unit-test-key leaked"), log);
        ChatSummaryService.Note note =
                assertInstanceOf(ChatSummaryService.Note.class, service.manual(UUID.randomUUID()).future().join());
        assertEquals("まとめを作れませんでした", note.text());
        assertFalseSecret(note.text());
    }

    private ChatLog log() {
        return new ChatLog(dir.resolve("chat-" + UUID.randomUUID() + ".tsv"), 24, 50_000);
    }

    private ChatSummaryService service(AtomicLong now, AtomicInteger calls, boolean enabled, IOException failure) {
        return service(now, calls, enabled, failure, log());
    }

    private ChatSummaryService service(
            AtomicLong now, AtomicInteger calls, boolean enabled, IOException failure, ChatLog log) {
        SummaryLimits limits = new SummaryLimits(enabled, 180, 20, 5, 10, 30, 8000);
        return new ChatSummaryService(
                log,
                new SummaryCache(),
                new SummaryRateLimit(),
                limits,
                () -> {
                    if (!enabled) {
                        return null;
                    }
                    return (system, user) -> {
                        calls.incrementAndGet();
                        assertFalseSecret(user);
                        if (failure != null) {
                            throw failure;
                        }
                        return "森で会う";
                    };
                },
                now::get,
                Runnable::run);
    }

    private static void assertFalseSecret(String text) {
        assertTrue(text == null || !text.contains("unit-test-key"));
    }
}
