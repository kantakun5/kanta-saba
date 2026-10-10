package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SlotLuckTest {
    @AfterEach
    void resetLive() {
        SlotLuck.current().reset();
    }

    @Test
    void parseBoostAndPercent() {
        assertEquals(10.0, SlotLuck.parseBoost("x10"));
        assertEquals(2.5, SlotLuck.parseBoost("2.5x"));
        assertEquals(50.0, SlotLuck.parsePercent("50%"));
        assertTrue(SlotLuck.parseSymbol("トーテム").orElseThrow() == SlotMath.Symbol.TOTEM);
        assertTrue(SlotLuck.parseTicket("ultimate").orElseThrow() == GachaTicketItems.Rarity.ULTIMATE);
    }

    @Test
    void applyForceTotem() {
        SlotLuck luck = SlotLuck.isolated();
        luck.apply(new String[] {"totem"});
        assertEquals(SlotMath.Symbol.TOTEM, luck.forceSymbol());
        Random r = new Random(1L);
        for (int i = 0; i < 30; i++) {
            SlotMath.SpinResult result = SlotMath.roll(r, luck);
            assertTrue(result.coinWin());
            assertEquals(50L, result.profitMultiplier());
            assertEquals(SlotMath.Symbol.TOTEM, result.reels()[0]);
        }
    }

    @Test
    void applyWinPercentHitsOften() {
        SlotLuck luck = SlotLuck.isolated();
        luck.apply(new String[] {"100%"});
        Random r = new Random(2L);
        int wins = 0;
        int n = 200;
        for (int i = 0; i < n; i++) {
            if (SlotMath.roll(r, luck).coinWin()) {
                wins++;
            }
        }
        assertEquals(n, wins);
    }

    @Test
    void applyBoostRaisesHitRate() {
        SlotLuck luck = SlotLuck.isolated();
        luck.apply(new String[] {"x5"});
        Random r = new Random(3L);
        int wins = 0;
        int n = 8_000;
        for (int i = 0; i < n; i++) {
            if (SlotMath.roll(r, luck).coinWin()) {
                wins++;
            }
        }
        double rate = wins * 100.0 / n;
        assertTrue(rate > 40.0 && rate < 70.0, "boosted win rate=" + rate);
    }

    @Test
    void forceTicketAlwaysIncluded() {
        SlotLuck luck = SlotLuck.isolated();
        luck.apply(new String[] {"ticket", "ultimate"});
        Random r = new Random(4L);
        for (int i = 0; i < 40; i++) {
            assertTrue(
                    SlotMath.rollTicketBonuses(r, luck).contains(GachaTicketItems.Rarity.ULTIMATE));
        }
    }

    @Test
    void forcePekaOverrides() {
        SlotLuck luck = SlotLuck.isolated();
        luck.apply(new String[] {"peka", "on"});
        luck.apply(new String[] {"apple"});
        Random r = new Random(5L);
        for (int i = 0; i < 20; i++) {
            assertTrue(SlotMath.roll(r, luck).peka());
        }
        luck.apply(new String[] {"peka", "off"});
        for (int i = 0; i < 20; i++) {
            assertFalse(SlotMath.roll(r, luck).peka());
        }
    }

    @Test
    void seededProductionRollIgnoresLiveLuck() {
        SlotLuck.current().apply(new String[] {"totem"});
        Random r = new Random(42L);
        int totem = 0;
        for (int i = 0; i < 2_000; i++) {
            SlotMath.SpinResult result = SlotMath.roll(r);
            if (result.coinWin() && result.reels()[0] == SlotMath.Symbol.TOTEM) {
                totem++;
            }
        }
        assertTrue(totem < 40, "production totem hits=" + totem);
    }

    @Test
    void offRestoresLive() {
        SlotLuck luck = SlotLuck.isolated();
        luck.apply(new String[] {"x10"});
        assertTrue(luck.active());
        luck.apply(new String[] {"off"});
        assertFalse(luck.active());
    }

    @Test
    void noneCannotBeMutated() {
        List<String> lines = SlotLuck.NONE.apply(new String[] {"totem"});
        assertFalse(SlotLuck.NONE.active());
        assertTrue(lines.get(0).contains("変更できません"));
    }
}
