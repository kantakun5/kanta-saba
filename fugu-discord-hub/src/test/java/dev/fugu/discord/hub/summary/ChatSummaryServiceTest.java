package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.summary.LifeKind;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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
        ChatSummaryService.Note off =
                assertInstanceOf(ChatSummaryService.Note.class, service.manual(UUID.randomUUID()).future().join());
        assertEquals("会話のまとめはオフです", off.text());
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
                        null,
                        null,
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

    @Test
    void manualFailureReleasesRateLimitForImmediateRetryWhileSuccessKeepsIt() {
        AtomicLong now = new AtomicLong(10_000L);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<SummaryModel> currentModel = new AtomicReference<>();
        ChatLog log = log();
        log.append("mc", "ann", "hello", now.get());
        SummaryLimits limits = new SummaryLimits(true, 180, 20, 5, 10, 30, 8000);
        ChatSummaryService service =
                new ChatSummaryService(
                        log,
                        null,
                        null,
                        new SummaryCache(),
                        new SummaryRateLimit(),
                        limits,
                        currentModel::get,
                        now::get,
                        Runnable::run);
        UUID player = UUID.randomUUID();

        // 1) Model throws IOException -> SUMMARY_FAIL -> rate released.
        currentModel.set(
                (sys, usr) -> {
                    calls.incrementAndGet();
                    throw new IOException("boom");
                });
        ChatSummaryService.Note firstFail =
                assertInstanceOf(ChatSummaryService.Note.class, service.manual(player).future().join());
        assertEquals("まとめを作れませんでした", firstFail.text());
        assertEquals(1, calls.get());

        // 2) Model throws RuntimeException -> SUMMARY_FAIL -> rate released.
        currentModel.set(
                (sys, usr) -> {
                    calls.incrementAndGet();
                    throw new IllegalStateException("boom");
                });
        ChatSummaryService.Note secondFail =
                assertInstanceOf(ChatSummaryService.Note.class, service.manual(player).future().join());
        assertEquals("まとめを作れませんでした", secondFail.text());
        assertEquals(2, calls.get());

        // 3) Model returns blank -> SUMMARY_FAIL -> rate released.
        currentModel.set(
                (sys, usr) -> {
                    calls.incrementAndGet();
                    return "   ";
                });
        ChatSummaryService.Note blankFail =
                assertInstanceOf(ChatSummaryService.Note.class, service.manual(player).future().join());
        assertEquals("まとめを作れませんでした", blankFail.text());
        assertEquals(3, calls.get());

        // 4) Immediate retry succeeds now -> consumes 10-minute rate limit.
        currentModel.set(
                (sys, usr) -> {
                    calls.incrementAndGet();
                    return "森で拠点";
                });
        ChatSummaryService.Lines ok =
                assertInstanceOf(ChatSummaryService.Lines.class, service.manual(player).future().join());
        assertEquals(List.of("不在中の会話", "森で拠点"), ok.lines());
        assertEquals(4, calls.get());

        // 5) Next call within 10 minutes is rate-limited.
        now.addAndGet(60_000L);
        ChatSummaryService.Note limited =
                assertInstanceOf(ChatSummaryService.Note.class, service.manual(player).future().join());
        assertTrue(limited.text().contains("10分"));
        assertEquals(4, calls.get());
    }

    @Test
    void absenceRangeNeedsOneHourAndTenItemsAndSkipsEarlierLines() {
        AtomicLong now = new AtomicLong(10 * 3_600_000L);
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> prompt = new AtomicReference<>();
        ChatLog log = log();
        LifeLog life = life();
        SummarySent sent = new SummarySent(dir.resolve("sent-" + UUID.randomUUID() + ".tsv"));
        SummaryLimits limits = new SummaryLimits(true, 60, 10, 0, 10, 30, 8000);
        ChatSummaryService service =
                new ChatSummaryService(
                        log,
                        life,
                        sent,
                        new SummaryCache(),
                        new SummaryRateLimit(),
                        limits,
                        () ->
                                (system, user) -> {
                                    calls.incrementAndGet();
                                    prompt.set(user);
                                    return "森で会う";
                                },
                        now::get,
                        Runnable::run);
        UUID player = UUID.randomUUID();
        long quit = now.get() - 60 * 60_000L;
        log.append("mc", "ann", "before-marker", quit);
        for (int i = 0; i < 6; i++) {
            log.append("mc", "ann", "after " + i, quit + 1_000L + i);
        }
        life.record(UUID.randomUUID(), LifeKind.TICKET, "アンがレアチケットを手に入れた", quit + 2_000L);
        life.record(UUID.randomUUID(), LifeKind.GACHA_RARE, "アンがガチャでレアを引いた", quit + 3_000L);
        life.record(UUID.randomUUID(), LifeKind.ACHIEVEMENT, "アンが実績「石」を達成した", quit + 4_000L);
        assertInstanceOf(ChatSummaryService.Silent.class, service.auto(player, quit).join());
        assertEquals(0, calls.get());

        long tooSoon = now.get() - 59 * 60_000L;
        for (int i = 0; i < 10; i++) {
            log.append("mc", "bee", "soon " + i, tooSoon + 10L + i);
        }
        assertInstanceOf(ChatSummaryService.Silent.class, service.auto(player, tooSoon).join());
        assertEquals(0, calls.get());

        log.append("dc", "bee", "tenth", quit + 5_000L);
        assertInstanceOf(ChatSummaryService.Lines.class, service.auto(player, quit).join());
        assertEquals(1, calls.get());
        assertTrue(prompt.get().contains("after 0"));
        assertTrue(prompt.get().contains("レアチケット"));
        assertTrue(prompt.get().contains("[Discord]"));
        assertTrue(prompt.get().contains("[出来事]"));
        assertFalse(prompt.get().contains("before-marker"));
        assertInstanceOf(ChatSummaryService.Silent.class, service.auto(player, quit).join());
        assertEquals(1, calls.get());
    }

    @Test
    void differentRangesDoNotShareTheCache() {
        AtomicLong now = new AtomicLong(8_000L);
        AtomicInteger calls = new AtomicInteger();
        List<String> prompts = new ArrayList<>();
        ChatLog log = log();
        log.append("mc", "ann", "early-marker", 2_000L);
        log.append("mc", "bee", "late-marker", 6_000L);
        List<Runnable> queued = new ArrayList<>();
        SummaryLimits limits = new SummaryLimits(true, 0, 1, 0, 10, 30, 8000);
        ChatSummaryService service =
                new ChatSummaryService(
                        log,
                        null,
                        null,
                        new SummaryCache(),
                        new SummaryRateLimit(),
                        limits,
                        () ->
                                (system, user) -> {
                                    calls.incrementAndGet();
                                    prompts.add(user);
                                    return "森で会う";
                                },
                        now::get,
                        queued::add);
        service.auto(UUID.randomUUID(), 1_000L);
        service.auto(UUID.randomUUID(), 4_000L);
        assertEquals(2, queued.size());
        queued.get(0).run();
        queued.get(1).run();
        assertEquals(2, calls.get());
        assertTrue(prompts.get(0).contains("early-marker"));
        assertFalse(prompts.get(1).contains("early-marker"));
        assertTrue(prompts.get(1).contains("late-marker"));
    }

    @Test
    void hasPendingAutoMirrorsAutoWithoutCallingModelOrMarkingSent() {
        AtomicLong now = new AtomicLong(10 * 3_600_000L);
        AtomicInteger calls = new AtomicInteger();
        ChatLog log = log();
        SummarySent sent = new SummarySent(dir.resolve("sent-pending-" + UUID.randomUUID() + ".tsv"));
        SummaryLimits limits = new SummaryLimits(true, 60, 10, 5, 10, 30, 8000);
        ChatSummaryService service =
                new ChatSummaryService(
                        log,
                        null,
                        sent,
                        new SummaryCache(),
                        new SummaryRateLimit(),
                        limits,
                        () ->
                                (system, user) -> {
                                    calls.incrementAndGet();
                                    return "森で会う";
                                },
                        now::get,
                        Runnable::run);
        long quit = now.get() - 2 * 3_600_000L;
        for (int i = 0; i < 10; i++) {
            log.append("mc", "ann", "line " + i, quit + 1_000L + i);
        }
        UUID player = UUID.randomUUID();
        assertTrue(service.hasPendingAuto(player, quit));
        assertTrue(service.hasPendingAuto(player, quit), "peek must be repeatable");
        assertEquals(0, calls.get(), "peek must not call the model");
        assertFalse(sent.already(player, quit), "peek must not record a sent summary");

        assertFalse(service.hasPendingAuto(player, null), "no quit on file means no pending auto");
        assertFalse(
                service.hasPendingAuto(player, now.get() - 60_000L), "too recent means no pending");
        assertFalse(service.hasPendingAuto(null, quit));

        // The peek consumed nothing: auto still generates for a second player and only then marks.
        UUID second = UUID.randomUUID();
        assertTrue(service.hasPendingAuto(second, quit));
        assertEquals(0, calls.get());
        assertInstanceOf(ChatSummaryService.Lines.class, service.auto(second, quit).join());
        assertEquals(1, calls.get());
        assertTrue(sent.already(second, quit));
        assertFalse(service.hasPendingAuto(second, quit), "already-sent quit is no longer pending");

        sent.mark(player, quit);
        assertFalse(service.hasPendingAuto(player, quit));
        assertEquals(1, calls.get());
    }

    @Test
    void hasPendingAutoFalseWhenTooFewOrUnavailable() {
        AtomicLong now = new AtomicLong(10 * 3_600_000L);
        AtomicInteger calls = new AtomicInteger();
        ChatLog log = log();
        ChatSummaryService service = service(now, calls, true, null, log);
        long quit = now.get() - 4 * 3_600_000L;
        for (int i = 0; i < 3; i++) {
            log.append("mc", "ann", "few " + i, now.get() + i);
        }
        UUID player = UUID.randomUUID();
        assertFalse(service.hasPendingAuto(player, quit), "below min-messages means no pending");
        assertEquals(0, calls.get());

        ChatSummaryService unavailable = service(now, new AtomicInteger(), false, null, log);
        for (int i = 0; i < 30; i++) {
            log.append("mc", "ann", "many " + i, now.get() + 100L + i);
        }
        assertFalse(unavailable.hasPendingAuto(player, quit), "summary off means no pending");
    }

    private ChatLog log() {
        return new ChatLog(dir.resolve("chat-" + UUID.randomUUID() + ".tsv"), 24, 50_000);
    }

    private LifeLog life() {
        return new LifeLog(
                dir.resolve("life-" + UUID.randomUUID() + ".tsv"),
                24,
                50_000,
                EnumSet.allOf(LifeKind.class));
    }

    private ChatSummaryService service(AtomicLong now, AtomicInteger calls, boolean enabled, IOException failure) {
        return service(now, calls, enabled, failure, log());
    }

    private ChatSummaryService service(
            AtomicLong now, AtomicInteger calls, boolean enabled, IOException failure, ChatLog log) {
        SummaryLimits limits = new SummaryLimits(enabled, 180, 20, 5, 10, 30, 8000);
        return new ChatSummaryService(
                log,
                null,
                null,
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
