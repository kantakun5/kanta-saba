package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GachaFishingOddsTest {
    @Test
    void baseGateIsOneInFifty() {
        assertEquals(0.02, GachaFishingOdds.ticketChance(0), 1e-12);
        assertEquals(GachaFishingOdds.BASE_CHANCE, GachaFishingOdds.ticketChance(0), 1e-12);
    }

    @Test
    void gateIsTenTimesBaseAtLuck2048() {
        assertEquals(
                GachaFishingOdds.BASE_CHANCE * GachaFishingOdds.GATE_MULTIPLIER_AT_MAX,
                GachaFishingOdds.ticketChance(GachaFishingOdds.LUCK_CAP),
                1e-12);
        assertEquals(0.20, GachaFishingOdds.ticketChance(2048), 1e-12);
    }

    @Test
    void luckScalesGateMonotonicallyTowardTenX() {
        double low = GachaFishingOdds.ticketChance(0);
        double mid = GachaFishingOdds.ticketChance(1024);
        double high = GachaFishingOdds.ticketChance(2048);
        assertTrue(low < mid);
        assertTrue(mid < high);
        assertEquals(0.02, low, 1e-12);
        assertEquals(0.11, mid, 1e-12); // 1 + 9*0.5 = 5.5× → 0.11
        assertEquals(0.20, high, 1e-12);
    }

    @Test
    void luckAboveCapDoesNotIncreaseFurther() {
        assertEquals(
                GachaFishingOdds.ticketChance(2048),
                GachaFishingOdds.ticketChance(99999),
                1e-12);
    }

    @Test
    void rarityAbsoluteChanceIsGateTimesWeightShare() {
        double normalDirt = GachaFishingOdds.rarityAbsoluteChance(
                2048, false, GachaTicketItems.Rarity.DIRT);
        assertEquals(0.11265, normalDirt, 0.00001);
        assertEquals(
                0.20 * GachaChestListener.chance(GachaTicketItems.Rarity.DIRT, false)
                        / GachaFishingOdds.weightSum(false),
                normalDirt,
                1e-12);

        double endDirt = GachaFishingOdds.rarityAbsoluteChance(
                2048, true, GachaTicketItems.Rarity.DIRT);
        assertEquals(0.11668, endDirt, 0.00001);
    }

    @Test
    void allRarityChancesAddUpToTheGate() {
        for (boolean endLike : new boolean[] {false, true}) {
            double sum = 0.0;
            for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
                if (rarity.chestLoot()) {
                    sum += GachaFishingOdds.rarityAbsoluteChance(1024, endLike, rarity);
                }
            }
            assertEquals(GachaFishingOdds.ticketChance(1024), sum, 1e-12);
        }
    }
}
