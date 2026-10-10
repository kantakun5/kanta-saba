package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GachaFishingOddsTest {
    @Test
    void baseGateIsOneInFifty() {
        assertEquals(0.02, GachaFishingOdds.ticketChance(0, false), 1e-12);
        assertEquals(GachaFishingOdds.BASE_CHANCE, GachaFishingOdds.ticketChance(0, true), 1e-12);
    }

    @Test
    void gateIsTenTimesBaseAtLuck2048() {
        assertEquals(
                GachaFishingOdds.BASE_CHANCE * GachaFishingOdds.GATE_MULTIPLIER_AT_MAX,
                GachaFishingOdds.ticketChance(GachaFishingOdds.LUCK_CAP, false),
                1e-12);
        assertEquals(0.20, GachaFishingOdds.ticketChance(2048, true), 1e-12);
    }

    @Test
    void luckScalesGateMonotonicallyTowardTenX() {
        double low = GachaFishingOdds.ticketChance(0, false);
        double mid = GachaFishingOdds.ticketChance(1024, false);
        double high = GachaFishingOdds.ticketChance(2048, false);
        assertTrue(low < mid);
        assertTrue(mid < high);
        assertEquals(0.02, low, 1e-12);
        assertEquals(0.11, mid, 1e-12); // 1 + 9*0.5 = 5.5× → 0.11
        assertEquals(0.20, high, 1e-12);
    }

    @Test
    void luckAboveCapDoesNotIncreaseFurther() {
        assertEquals(
                GachaFishingOdds.ticketChance(2048, false),
                GachaFishingOdds.ticketChance(99999, false),
                1e-12);
    }
}
