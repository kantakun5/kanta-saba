package dev.fugu.discord.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.discord.hub.chat.ChatSoundService;
import dev.fugu.discord.hub.summary.AbsenceTracker;
import dev.fugu.discord.hub.summary.ChatLog;
import dev.fugu.discord.hub.summary.ChatSummaryService;
import dev.fugu.discord.hub.summary.LifeLog;
import dev.fugu.discord.hub.summary.SummaryCache;
import dev.fugu.discord.hub.summary.SummaryCoordinator;
import dev.fugu.discord.hub.summary.SummaryLimits;
import dev.fugu.discord.hub.summary.SummaryModel;
import dev.fugu.discord.hub.summary.SummaryRateLimit;
import dev.fugu.discord.hub.summary.SummarySent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscordHubPanelProviderTest {
    @TempDir
    Path dir;

    @Test
    void chatsoundSwitchesModeWithAtomicSaveAndNotice() {
        Path prefs = dir.resolve("chatsound-prefs.yml");
        ChatSoundService sound = new ChatSoundService(500L, prefs, false);
        DiscordHubPanelProvider provider =
                new DiscordHubPanelProvider(
                        sound, null, (id, perm) -> DiscordHubPanelProvider.Access.ALLOWED);
        assertEquals(Set.of("chatsound", "matome"), provider.supportedEntryIds());

        UUID playerId = UUID.randomUUID();
        HubPanelView initial =
                provider.inspect(HubPanelRequest.inspect(playerId, "Yuki", "chatsound")).join();
        assertEquals("Discord", initial.metrics().get(0).value());
        assertEquals(4, initial.actions().size());
        assertFalse(initial.actions().get(1).enabled()); // mode_discord active

        HubPanelView switched =
                provider.act(HubPanelRequest.action(playerId, "Yuki", "chatsound", "mode_both"))
                        .join();
        assertEquals("両方", switched.metrics().get(0).value());
        assertEquals(ChatSoundService.Mode.BOTH, sound.mode(playerId));
        assertEquals("チャット通知音を 両方 に変更しました", switched.notice());
        assertEquals(HubPanelView.TONE_OK, switched.noticeTone());
        assertTrue(Files.isRegularFile(prefs));
        assertFalse(Files.exists(prefs.resolveSibling("chatsound-prefs.yml.tmp")));
    }

    @Test
    void matomeInspectNeverInvokesLlmAndActGeneratesSummary() {
        AtomicLong now = new AtomicLong(1_000_000L);
        AtomicInteger llmCalls = new AtomicInteger();
        ChatLog chatLog = new ChatLog(dir.resolve("chat-log.tsv"), 24, 65536);
        chatLog.append("mc", "Taro", "新しい拠点を作ったよ", now.get() - 10_000L);
        LifeLog lifeLog = new LifeLog(dir.resolve("life-log.tsv"), 24, 65536, EnumSet.noneOf(dev.fugu.api.summary.LifeKind.class));
        SummarySent sent = new SummarySent(dir.resolve("sent.tsv"));
        SummaryCache cache = new SummaryCache();
        SummaryRateLimit rate = new SummaryRateLimit();
        SummaryLimits limits = new SummaryLimits(true, 60, 1, 5, 10, 30, 8000);
        SummaryModel model =
                (system, user) -> {
                    llmCalls.incrementAndGet();
                    return "- Taro が新しい拠点を作成しました";
                };
        ChatSummaryService summaryService =
                new ChatSummaryService(
                        chatLog,
                        lifeLog,
                        sent,
                        cache,
                        rate,
                        limits,
                        () -> model,
                        now::get,
                        Runnable::run);
        AbsenceTracker absence = new AbsenceTracker(dir.resolve("last-quit.tsv"));
        UUID playerId = UUID.randomUUID();
        absence.markQuit(playerId, now.get() - 60_000L);
        SummaryCoordinator coordinator = new SummaryCoordinator(null, absence, summaryService, limits);

        DiscordHubPanelProvider provider =
                new DiscordHubPanelProvider(
                        null, coordinator, (id, perm) -> DiscordHubPanelProvider.Access.ALLOWED);

        // CRITICAL: inspect() must NEVER invoke the LLM
        HubPanelView firstInspect =
                provider.inspect(HubPanelRequest.inspect(playerId, "Hanako", "matome")).join();
        assertEquals(0, llmCalls.get());
        assertEquals("待機中", firstInspect.statusBadge());
        assertEquals("有効", firstInspect.metrics().get(0).value());
        assertEquals("未生成", firstInspect.metrics().get(1).value());
        assertTrue(firstInspect.actions().get(0).enabled());
        assertTrue(
                firstInspect.sections().get(0).rows().stream()
                        .anyMatch(r -> r.value().contains("下のボタンを押すと不在中のチャットをAIが要約します")));

        // Explicit generate action triggers LLM once and updates view
        HubPanelView generated =
                provider.act(HubPanelRequest.action(playerId, "Hanako", "matome", "generate")).join();
        assertEquals(1, llmCalls.get());
        assertEquals("生成完了", generated.statusBadge());
        assertEquals(HubPanelView.TONE_OK, generated.statusTone());
        assertEquals("不在まとめを生成しました", generated.notice());
        assertTrue(
                generated.sections().get(0).rows().stream()
                        .anyMatch(r -> r.value().contains("Taro が新しい拠点を作成しました")));

        // Subsequent inspect() reads cached lines without invoking LLM again
        HubPanelView cachedInspect =
                provider.inspect(HubPanelRequest.inspect(playerId, "Hanako", "matome")).join();
        assertEquals(1, llmCalls.get());
        assertEquals("キャッシュ表示", cachedInspect.statusBadge());
        assertTrue(
                cachedInspect.sections().get(0).rows().stream()
                        .anyMatch(r -> r.value().contains("Taro が新しい拠点を作成しました")));

        // Immediate second generate respects rate limit without invoking LLM
        HubPanelView rateLimited =
                provider.act(HubPanelRequest.action(playerId, "Hanako", "matome", "generate")).join();
        assertEquals(1, llmCalls.get());
        assertEquals(HubPanelView.TONE_WARN, rateLimited.noticeTone());
        assertTrue(rateLimited.notice().contains("10分"));
    }

    @Test
    void deniesUnauthorizedAccessForBothEntries() {
        DiscordHubPanelProvider provider =
                new DiscordHubPanelProvider(
                        new ChatSoundService(500L),
                        null,
                        (id, perm) -> DiscordHubPanelProvider.Access.DENIED);
        UUID playerId = UUID.randomUUID();
        assertEquals("権限なし", provider.inspect(HubPanelRequest.inspect(playerId, "X", "chatsound")).join().statusBadge());
        assertEquals("権限なし", provider.inspect(HubPanelRequest.inspect(playerId, "X", "matome")).join().statusBadge());
    }
}
