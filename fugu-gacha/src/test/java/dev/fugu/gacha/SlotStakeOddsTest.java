package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SlotStakeOddsTest {
    @Test
    void everyBandKeepsRtp() {
        for (long stake : SlotStakeOdds.STAKE_MINOR) {
            double rtp = SlotStakeOdds.rtpNumerator(stake) * 100.0 / SlotMath.DENOMINATOR;
            assertEquals(98.70, rtp, 0.001, "stake=" + stake);
        }
    }

    @Test
    void cheapBetsHitMoreOftenExpensiveBetsHitTotemMore() {
        int[] cheap = SlotStakeOdds.winWeights(100L);
        int[] mid = SlotStakeOdds.winWeights(10_000L);
        int[] rich = SlotStakeOdds.winWeights(1_000_000L);
        int apple = SlotMath.Symbol.APPLE.ordinal();
        int totem = SlotMath.Symbol.TOTEM.ordinal();
        assertTrue(sum(cheap) > sum(mid));
        assertTrue(sum(mid) > sum(rich));
        assertTrue(cheap[apple] > mid[apple]);
        assertTrue(mid[apple] > rich[apple]);
        assertTrue(cheap[totem] < mid[totem]);
        assertTrue(mid[totem] < rich[totem]);
    }

    @Test
    void nearestPresetPicksBand() {
        assertEquals(0, SlotStakeOdds.bandIndex(100L));
        assertEquals(0, SlotStakeOdds.bandIndex(1L));
        assertEquals(1, SlotStakeOdds.bandIndex(1_000L));
        assertEquals(2, SlotStakeOdds.bandIndex(10_000L));
        assertEquals(2, SlotStakeOdds.bandIndex(SlotStakeOdds.REFERENCE_STAKE_MINOR));
        assertEquals(4, SlotStakeOdds.bandIndex(1_000_000L));
        assertEquals(4, SlotStakeOdds.bandIndex(900_000L));
    }

    @Test
    void ticketsLeanOffChestAndHarderAtHighStake() {
        GachaTicketItems.Rarity dirt = GachaTicketItems.Rarity.DIRT;
        GachaTicketItems.Rarity ultimate = GachaTicketItems.Rarity.ULTIMATE;
        double chestDirt = GachaChestListener.chance(dirt, false);
        double chestUlt = GachaChestListener.chance(ultimate, false);
        double dirt1 = SlotStakeOdds.ticketChancePct(dirt, 100L);
        double dirt100 = SlotStakeOdds.ticketChancePct(dirt, 10_000L);
        double dirt10k = SlotStakeOdds.ticketChancePct(dirt, 1_000_000L);
        double ult1 = SlotStakeOdds.ticketChancePct(ultimate, 100L);
        double ult10k = SlotStakeOdds.ticketChancePct(ultimate, 1_000_000L);
        assertTrue(dirt1 < chestDirt);
        assertTrue(dirt10k < dirt100);
        assertTrue(dirt100 < dirt1);
        assertTrue(ult1 > chestUlt);
        assertTrue(ult10k > ult1);
        assertTrue(ult10k / chestUlt <= 1.40, "ultimate boost too large: " + ult10k);
    }

    @Test
    void oddsLinesMentionStakePersonality() {
        String joined = String.join("\n", SlotStakeOdds.oddsLines());
        assertTrue(joined.contains("低額ほど小当たり"));
        assertTrue(joined.contains("トーテム"));
        assertTrue(joined.contains("宝箱"));
    }

    private static int sum(int[] weights) {
        int total = 0;
        for (int weight : weights) {
            total += weight;
        }
        return total;
    }
}
