package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W4-B fugu-discord-hub fix (BUG-058). */
final class ChatSummaryWave4SafetyTest {
    @Test
    void bug058RateLimitRunsBeforeExecutorAndDefersLogReadToWorker(@TempDir Path dir) {
        AtomicLong now = new AtomicLong(1_000_000L);
        AtomicInteger modelCalls = new AtomicInteger();
        List<Runnable> queued = new ArrayList<>();
        ChatLog log = new ChatLog(dir.resolve("chat.tsv"), 24, 50_000);
        log.append("mc", "ann", "hello world", now.get());
        SummaryLimits limits = new SummaryLimits(true, 180, 1, 5, 10, 30, 8000);
        ChatSummaryService svc =
                new ChatSummaryService(
                        log,
                        null,
                        null,
                        new SummaryCache(),
                        new SummaryRateLimit(),
                        limits,
                        () ->
                                (sys, usr) -> {
                                    modelCalls.incrementAndGet();
                                    return "要約結果";
                                },
                        now::get,
                        queued::add);
        UUID player = UUID.randomUUID();
        // First request schedules async worker without reading/executing synchronously.
        ChatSummaryService.Manual first = svc.manual(player);
        assertEquals(1, queued.size());
        assertFalse(first.future().isDone());

        // Second request within rate window is rejected immediately without enqueuing worker I/O.
        ChatSummaryService.Manual spam = svc.manual(player);
        assertEquals(1, queued.size());
        assertTrue(spam.future().isDone());
        ChatSummaryService.Note limited =
                assertInstanceOf(ChatSummaryService.Note.class, spam.future().join());
        assertTrue(limited.text().contains("10分"));

        // Completing queued worker resolves first request.
        queued.get(0).run();
        assertEquals(1, modelCalls.get());
        assertInstanceOf(ChatSummaryService.Lines.class, first.future().join());
    }
}
