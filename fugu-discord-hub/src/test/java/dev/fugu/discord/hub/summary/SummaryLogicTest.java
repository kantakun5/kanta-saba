package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.discord.hub.HubTexts;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SummaryLogicTest {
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
        assertFalse(HubTexts.SUMMARY_FAIL.contains("!"));
    }
}
