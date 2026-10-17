package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.summary.LifeKind;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LifeLogTest {
    @TempDir
    Path dir;

    @Test
    void formatsKindsAndDropsDisabledOnes() {
        assertEquals("アンがレアチケットを手に入れた", LifeText.ticket("アン", true));
        assertEquals("アンがチケットを手に入れた", LifeText.ticket("アン", false));
        assertEquals("アンがガチャでレアを引いた", LifeText.gachaRare("アン"));
        assertEquals("アンがオークションを落札した", LifeText.auctionWon("アン"));
        assertEquals("アンがエピックの装備を作った", LifeText.craftEpic("アン", "エピック"));
        assertEquals("誰かがレアチケットを手に入れた", LifeText.line(LifeKind.TICKET, " "));
        assertEquals("アンが実績「石のツルハシ」を達成した", AdvancementSummary.line("アン", "石のツルハシ"));
        assertFalse(AdvancementSummary.include("minecraft:recipes/misc/stick", true, true));
        assertFalse(AdvancementSummary.include("minecraft:story/mine_stone", true, false));
        assertFalse(AdvancementSummary.include("minecraft:story/mine_stone", false, true));
        assertTrue(AdvancementSummary.include("minecraft:story/mine_stone", true, true));

        LifeLog log =
                new LifeLog(dir.resolve("life.tsv"), 24, 50_000, EnumSet.of(LifeKind.TICKET));
        long now = 10_000L;
        log.record(UUID.randomUUID(), LifeKind.ACHIEVEMENT, "アンが実績を達成した", now);
        log.record(UUID.randomUUID(), LifeKind.TICKET, "アンがレアチケットを手に入れた", now);
        assertEquals(1, log.countAfter(0, now));
        assertEquals("アンがレアチケットを手に入れた", log.after(0, now).get(0).text());
        assertEquals(LifeKind.TICKET, log.after(0, now).get(0).kind());
        assertEquals(0, log.countAfter(now, now));
    }

    @Test
    void voiceIdsAreVcAndOtherDiscordStaysDc() {
        assertTrue(SummarySources.voiceChannel("123", java.util.Set.of("123")));
        assertFalse(SummarySources.voiceChannel("999", java.util.Set.of("123")));
        assertEquals("VC", SummarySources.label(SummarySources.VC));
        assertEquals("Discord", SummarySources.label(SummarySources.DC));
        assertEquals("ゲーム", SummarySources.label(SummarySources.MC));
        assertEquals("出来事", SummarySources.label(SummarySources.EVENT));
        assertTrue(SummarySources.chatSource("vc"));
        assertFalse(SummarySources.chatSource("ev"));
    }
}
