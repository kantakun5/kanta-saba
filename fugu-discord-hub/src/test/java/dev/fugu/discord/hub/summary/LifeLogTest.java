package dev.fugu.discord.hub.summary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.summary.LifeKind;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LifeLogTest {
    @TempDir Path dir;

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
    void asyncRecordIsImmediatelyVisibleFlushesCompactsAndSkipsDamagedRows() throws Exception {
        Path file = dir.resolve("async-life.tsv");
        long now = 25L * 3_600_000L;
        UUID existingPlayer = UUID.randomUUID();
        Files.writeString(
                file,
                "bad-row\n"
                        + "bad-ts\t"
                        + existingPlayer
                        + "\tTICKET\tignored\n"
                        + (now - 500L)
                        + "\t"
                        + existingPlayer
                        + "\tUNKNOWN_KIND\tignored\n"
                        + (now - 200L)
                        + "\t"
                        + existingPlayer
                        + "\tTICKET\t既存の出来事\n",
                StandardCharsets.UTF_8);
        List<String> warnings = new ArrayList<>();
        Logger logger = Logger.getLogger("fugu-life-log-test-" + UUID.randomUUID());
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
        LifeLog log =
                new LifeLog(
                        file,
                        24,
                        280,
                        EnumSet.of(LifeKind.TICKET, LifeKind.GACHA_RARE),
                        logger,
                        true);
        try {
            log.record(UUID.randomUUID(), LifeKind.GACHA_RARE, "ボブがガチャでレアを引いた", now);
            assertEquals(2, log.lines(now).size());
            assertEquals("ボブがガチャでレアを引いた", log.lines(now).get(1).text());

            log.record(UUID.randomUUID(), LifeKind.TICKET, "ア".repeat(70), now + 10);
            log.record(UUID.randomUUID(), LifeKind.GACHA_RARE, "イ".repeat(70), now + 20);
            log.flushSync();

            assertTrue(Files.size(file) <= 280);
            LifeLog reloaded =
                    new LifeLog(
                            file,
                            24,
                            280,
                            EnumSet.of(LifeKind.TICKET, LifeKind.GACHA_RARE),
                            logger,
                            false);
            assertEquals(log.lines(now + 20), reloaded.lines(now + 20));
            assertFalse(Files.exists(file.resolveSibling("async-life.tsv.tmp")));
            assertTrue(warnings.isEmpty());
        } finally {
            log.close();
        }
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
