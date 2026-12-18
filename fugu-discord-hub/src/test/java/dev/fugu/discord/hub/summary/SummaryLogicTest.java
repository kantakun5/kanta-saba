package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.onboarding.JoinDigestGate;
import dev.fugu.discord.hub.HubTexts;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SummaryLogicTest {
    @TempDir Path temp;
    @Test
    void gateNeedsQuitTimeAndEnoughLines() {
        assertEquals(ChatSummaryGate.Auto.NO_QUIT, ChatSummaryGate.decide(null, 10, 5, 30, 20));
        assertEquals(ChatSummaryGate.Auto.TOO_RECENT, ChatSummaryGate.decide(0L, 1_000, 5_000, 30, 20));
        assertEquals(ChatSummaryGate.Auto.TOO_FEW, ChatSummaryGate.decide(0L, 10_000, 5_000, 3, 20));
        assertEquals(ChatSummaryGate.Auto.SEND, ChatSummaryGate.decide(0L, 10_000, 5_000, 20, 20));
        assertEquals(ChatSummaryGate.Auto.SEND, ChatSummaryGate.decide(0L, 0, 0, 1, 1));
        long hour = 3_600_000L;
        assertEquals(
                ChatSummaryGate.Auto.TOO_RECENT,
                ChatSummaryGate.decide(0L, 59 * 60_000L, hour, 10, 10));
        assertEquals(ChatSummaryGate.Auto.TOO_FEW, ChatSummaryGate.decide(0L, hour, hour, 9, 10));
        assertEquals(ChatSummaryGate.Auto.SEND, ChatSummaryGate.decide(0L, hour, hour, 10, 10));
    }

    @Test
    void joinDigestGateSuppressesOnlyWhenGateSaysSo() {
        UUID player = UUID.randomUUID();
        assertFalse(SummaryCoordinator.shouldSuppress(null, player), "no gate keeps legacy delivery");
        JoinDigestGate off = id -> false;
        assertFalse(SummaryCoordinator.shouldSuppress(off, player));
        JoinDigestGate on = id -> player.equals(id);
        assertTrue(SummaryCoordinator.shouldSuppress(on, player));
        assertFalse(SummaryCoordinator.shouldSuppress(on, UUID.randomUUID()));
        assertFalse(SummaryCoordinator.shouldSuppress(on, null));
        JoinDigestGate broken =
                id -> {
                    throw new IllegalStateException("boom");
                };
        assertFalse(SummaryCoordinator.shouldSuppress(broken, player), "failing gate keeps legacy delivery");
    }

    @Test
    void joinDigestGateSuppressesOnlyWithMatomePermission() {
        assertEquals("fugu.matome.use", SummaryCoordinator.MATOME_PERMISSION);
        UUID player = UUID.randomUUID();
        JoinDigestGate on = id -> player.equals(id);
        JoinDigestGate off = id -> false;
        JoinDigestGate broken =
                id -> {
                    throw new IllegalStateException("boom");
                };

        // Permission held + gate suppresses -> suppress (digest owns the join).
        assertTrue(SummaryCoordinator.shouldSuppress(on, player, true));
        // No permission + gate suppresses -> never suppress (P2-7): the digest would show no
        // /matome link, so the legacy automatic summary must still run.
        assertFalse(SummaryCoordinator.shouldSuppress(on, player, false));
        // Gate off -> never suppress, with or without the permission.
        assertFalse(SummaryCoordinator.shouldSuppress(off, player, true));
        assertFalse(SummaryCoordinator.shouldSuppress(off, player, false));
        // Missing/failing gate -> never suppress even with the permission.
        assertFalse(SummaryCoordinator.shouldSuppress(null, player, true));
        assertFalse(SummaryCoordinator.shouldSuppress(broken, player, true));
        assertFalse(SummaryCoordinator.shouldSuppress(on, null, true));
    }

    @Test
    void rateLimitIsPerPlayer() {
        SummaryRateLimit rate = new SummaryRateLimit();
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        assertTrue(rate.tryAccept(one, 0, 600_000));
        assertFalse(rate.tryAccept(one, 60_000, 600_000));
        assertTrue(rate.tryAccept(two, 60_000, 600_000));
        assertTrue(rate.tryAccept(one, 600_000, 600_000));
    }

    @Test
    void cacheReusesTheSameTailOnlyInsideTheWindow() {
        SummaryCache cache = new SummaryCache();
        cache.put(0, 10L, 50, 3, List.of("不在中の会話", "森"));
        assertEquals(List.of("不在中の会話", "森"), cache.get(1_000, 10L, 50, 3, 30 * 60_000L).orElseThrow());
        assertTrue(cache.get(1_000, 11L, 50, 3, 30 * 60_000L).isEmpty());
        assertTrue(cache.get(1_000, 10L, 51, 3, 30 * 60_000L).isEmpty());
        assertTrue(cache.get(31 * 60_000L, 10L, 50, 3, 30 * 60_000L).isEmpty());
    }

    @Test
    void cacheKeepsMultipleRangesAndEvictsLeastRecentlyUsedOver32Entries() {
        SummaryCache cache = new SummaryCache();
        long window = 30 * 60_000L;
        for (long i = 0; i < 32; i++) {
            cache.put(1_000L, i, 500L + i, 5, List.of("r" + i));
        }
        for (long i = 0; i < 32; i++) {
            assertEquals(List.of("r" + i), cache.get(2_000L, i, 500L + i, 5, window).orElseThrow());
        }
        // Refresh rangeStart=0 so rangeStart=1 becomes least recently used.
        assertTrue(cache.get(2_500L, 0L, 500L, 5, window).isPresent());
        cache.put(3_000L, 32L, 532L, 5, List.of("r32"));

        assertTrue(cache.get(3_500L, 0L, 500L, 5, window).isPresent());
        assertTrue(cache.get(3_500L, 1L, 501L, 5, window).isEmpty());
        assertTrue(cache.get(3_500L, 32L, 532L, 5, window).isPresent());
    }

    @Test
    void overrideReplacesOfflineMinutes() {
        SummaryLimits limits = new SummaryLimits(true, 180, 20, 5, 10, 30, 8000);
        assertEquals(180, limits.offlineMinutes());
        limits.setOfflineMinutes(0);
        limits.setMinMessages(2);
        assertEquals(0, limits.offlineMinutes());
        assertEquals(2, limits.minMessages());
    }

    @Test
    void promptDropsOldestAndSecretsAndClampsLines() {
        List<ChatLog.Line> lines = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            lines.add(new ChatLog.Line(1_700_000_000_000L + i * 60_000L, "mc", "ann", "x".repeat(40)));
        }
        lines.add(
                new ChatLog.Line(
                        1_700_000_000_000L,
                        "mc",
                        "ann",
                        "see 606298990576664596 7f6ea1ec-386e-3cbd-a126-cc5c3d13273f sk-abcdefghijklmnop"));
        List<ChatLog.Line> kept = SummaryPrompt.truncateOldest(lines, 100);
        assertTrue(kept.size() < lines.size());
        assertEquals(lines.get(lines.size() - 1).message(), kept.get(kept.size() - 1).message());

        String user =
                SummaryPrompt.userMessage(
                        List.of(
                                new ChatLog.Line(
                                        1_700_000_000_000L,
                                        "dc",
                                        "606298990576664596",
                                        "plan 7f6ea1ec-386e-3cbd-a126-cc5c3d13273f sk-abcdefghijklmnop")),
                        8000);
        assertFalse(user.contains("606298990576664596"));
        assertFalse(user.contains("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f"));
        assertFalse(user.contains("sk-abcdefghijklmnop"));
        assertTrue(user.contains("[id]"));
        assertTrue(user.contains("[uuid]"));
        assertTrue(user.contains("[secret]"));
        assertTrue(user.contains("話してよい名前"));
        assertTrue(user.contains("[Discord]"));
        assertTrue(SummaryPrompt.SYSTEM.contains("書かない"));
        assertTrue(SummaryPrompt.SYSTEM.contains("Discord"));
        assertTrue(SummaryPrompt.SYSTEM.contains("出来事"));
        assertFalse(SummaryPrompt.SYSTEM.toLowerCase().contains("kimi"));

        List<String> chat = SummaryPrompt.chatLines("不在中の会話\n" + "あ".repeat(200));
        assertFalse(chat.isEmpty());
        assertTrue(chat.size() <= 5);
        assertEquals(HubTexts.SUMMARY_HEADER, chat.get(0));
        for (int i = 1; i < chat.size(); i++) {
            assertTrue(chat.get(i).length() <= 80);
        }
        List<String> redacted = SummaryPrompt.chatLines("606298990576664596 が参加");
        assertTrue(redacted.stream().noneMatch(line -> line.contains("606298990576664596")));
        List<String> stripped =
                SummaryPrompt.chatLines("§a緑色§l太字\u0007ベル\u001BESC\n§c606298990576664596 §k秘密");
        assertEquals(List.of(HubTexts.SUMMARY_HEADER, "緑色太字ベルESC", "[id] 秘密"), stripped);
        assertFalse(HubTexts.SUMMARY_FAIL.contains("!"));
        assertFalse(HubTexts.CHAT_SOUND_ON.contains("!"));
        assertFalse(HubTexts.LINK_KICK.contains("!"));
        assertFalse(HubTexts.linkGraceNotice(120).contains("!"));
    }

    @Test
    void chatLinesDropsControlAndColorOnlyLinesAndSanitizesWrapBoundaries() {
        assertTrue(SummaryPrompt.chatLines("§a\u0007").isEmpty());

        List<String> droppedBlank =
                SummaryPrompt.chatLines("§a\u0007\n通常の話題です");
        assertEquals(List.of(HubTexts.SUMMARY_HEADER, "通常の話題です"), droppedBlank);

        String edgeInput =
                "あ".repeat(79) + "§a" + "い".repeat(10) + "\n§§a" + "う".repeat(78) + "§zえ\r行B";
        List<String> sanitized = SummaryPrompt.chatLines(edgeInput);
        assertEquals(HubTexts.SUMMARY_HEADER, sanitized.get(0));
        for (int i = 1; i < sanitized.size(); i++) {
            String line = sanitized.get(i);
            assertFalse(line.isBlank());
            assertTrue(line.length() <= 80);
            assertFalse(line.contains("§"));
            assertFalse(line.contains("\r"));
        }
        assertTrue(sanitized.stream().anyMatch(line -> line.contains("え")));
        assertTrue(sanitized.stream().anyMatch(line -> line.equals("行B")));
    }

    @Test
    void concurrentAbsenceTrackerSummarySentAndAtomicWritesLeaveValidDataWithoutTmpFiles()
            throws Exception {
        Logger logger = Logger.getLogger("summary-concurrency-test");
        Path quitFile = temp.resolve("last-quit.tsv");
        Path sentFile = temp.resolve("summary-sent.tsv");
        Path directFile = temp.resolve("direct.tsv");
        AbsenceTracker absence = new AbsenceTracker(quitFile, logger, true);
        SummarySent sent = new SummarySent(sentFile, logger, true);

        UUID sharedId = UUID.randomUUID();
        int threads = 4;
        int iterations = 40;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                int worker = t;
                futures.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await();
                                    UUID ownId = UUID.randomUUID();
                                    for (int i = 1; i <= iterations; i++) {
                                        long stamp = worker * 1000L + i;
                                        absence.markQuit(ownId, stamp);
                                        sent.mark(ownId, stamp);
                                        absence.markQuit(sharedId, stamp);
                                        sent.mark(sharedId, stamp);
                                        SummaryIo.writeAtomically(
                                                directFile,
                                                "worker-" + worker + "-" + i + "\n",
                                                logger,
                                                "direct");
                                    }
                                    return null;
                                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdown();
            absence.flushSync();
            absence.close();
            sent.flushSync();
            sent.close();
        }

        AbsenceTracker reloadedAbsence = new AbsenceTracker(quitFile, logger, false);
        reloadedAbsence.load();
        assertEquals(absence.lastQuit(sharedId), reloadedAbsence.lastQuit(sharedId));

        SummarySent reloadedSent = new SummarySent(sentFile, logger, false);
        reloadedSent.load();
        long diskSentStamp =
                Files.readAllLines(sentFile).stream()
                        .map(line -> line.split("\t", 2))
                        .filter(parts -> parts.length == 2 && sharedId.toString().equals(parts[0]))
                        .mapToLong(parts -> Long.parseLong(parts[1]))
                        .findFirst()
                        .orElseThrow();
        assertTrue(sent.already(sharedId, diskSentStamp));
        assertTrue(reloadedSent.already(sharedId, diskSentStamp));

        String directContent = Files.readString(directFile);
        assertTrue(directContent.matches("worker-\\d+-\\d+\\n"));
        try (var stream = Files.list(temp)) {
            List<Path> leftTmp = stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
            assertEquals(List.of(), leftTmp);
        }
    }

    @Test
    void summaryIoRetriesOnTransientAccessDeniedAndCleansTmpFiles() throws Exception {
        Path target = temp.resolve("retry-success.tsv");
        Logger logger = Logger.getLogger("summary-io-retry-test");
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();

        SummaryIo.writeAtomically(
                target,
                "ok-after-retry\n",
                logger,
                "retry test",
                (src, dst, atomic) -> {
                    if (attempts.incrementAndGet() <= 3) {
                        throw new AccessDeniedException(src.toString(), dst.toString(), "locked");
                    }
                    Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                },
                sleeps::add);

        assertEquals(4, attempts.get());
        assertEquals(List.of(15L, 30L, 50L), sleeps);
        assertEquals("ok-after-retry\n", Files.readString(target));
        try (var stream = Files.list(temp)) {
            List<Path> leftTmp = stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
            assertEquals(List.of(), leftTmp);
        }
    }

    @Test
    void summaryIoFallsBackToDirectWriteWhenMoveAlwaysThrowsAccessDenied() throws Exception {
        Path target = temp.resolve("fallback-write.tsv");
        Files.writeString(target, "stale\n");
        Logger logger = Logger.getLogger("summary-io-fallback-test");
        AtomicInteger attempts = new AtomicInteger();
        List<Long> sleeps = new ArrayList<>();

        SummaryIo.writeAtomically(
                target,
                "fresh-content\n",
                logger,
                "fallback test",
                (src, dst, atomic) -> {
                    attempts.incrementAndGet();
                    throw new AccessDeniedException(src.toString(), dst.toString(), "av-lock");
                },
                sleeps::add);

        assertEquals(10, attempts.get());
        assertEquals(List.of(15L, 30L, 50L, 80L, 120L, 150L, 200L, 250L), sleeps);
        assertEquals("fresh-content\n", Files.readString(target));
        try (var stream = Files.list(temp)) {
            List<Path> leftTmp = stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
            assertEquals(List.of(), leftTmp);
        }
    }

    @Test
    void summaryIoSwitchesToNonAtomicMoveOnAtomicMoveNotSupported() throws Exception {
        Path target = temp.resolve("non-atomic.tsv");
        Logger logger = Logger.getLogger("summary-io-nonatomic-test");
        List<Boolean> atomicFlags = new ArrayList<>();
        List<Long> sleeps = new ArrayList<>();

        SummaryIo.writeAtomically(
                target,
                "non-atomic-ok\n",
                logger,
                "non-atomic test",
                (src, dst, atomic) -> {
                    atomicFlags.add(atomic);
                    if (atomic) {
                        throw new AtomicMoveNotSupportedException(
                                src.toString(), dst.toString(), "unsupported");
                    }
                    Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                },
                sleeps::add);

        assertEquals(List.of(true, false), atomicFlags);
        assertEquals(List.of(), sleeps);
        assertEquals("non-atomic-ok\n", Files.readString(target));
        try (var stream = Files.list(temp)) {
            List<Path> leftTmp = stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
            assertEquals(List.of(), leftTmp);
        }
    }
}
