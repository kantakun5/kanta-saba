package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SlotStakeOddsTest {
    @Test
    void everyBandCashReturnIsNinetyEightPercent() {
        long[] stakes = {1L, 100L, 1_000L, 10_000L, 50_000L, 100_000L, 900_000L, 1_000_000L};
        for (long stake : stakes) {
            double rtp = cashReturn(stake);
            assertTrue(rtp >= 0.975 && rtp <= 0.985, "stake=" + stake + " rtp=" + rtp);
            assertEquals(0.98, rtp, 1.0e-12, "stake=" + stake);
        }
    }

    @Test
    void winPaysMultiplierInclusiveOfStake() {
        assertEquals(2, SlotMath.Symbol.APPLE.profitMultiplier());
        assertEquals(4, SlotMath.Symbol.EMERALD.profitMultiplier());
        assertEquals(8, SlotMath.Symbol.BELL.profitMultiplier());
        assertEquals(10, SlotMath.Symbol.FIREWORK.profitMultiplier());
        assertEquals(12, SlotMath.Symbol.DIAMOND.profitMultiplier());
        assertEquals(20, SlotMath.Symbol.GOLD.profitMultiplier());
        assertEquals(50, SlotMath.Symbol.TOTEM.profitMultiplier());
        long stake = 10_000L;
        for (SlotMath.Symbol symbol : SlotMath.Symbol.values()) {
            long mult = symbol.profitMultiplier();
            long payout = SlotMath.cashPayoutMinor(mult, stake);
            long extra = SlotMath.winProfitTransferMinor(mult, stake);
            assertEquals(mult * stake, payout, symbol.name());
            assertEquals(payout, stake + extra, symbol.name());
            assertTrue(stake + mult * stake > payout, symbol.name());
        }
        assertEquals(0L, SlotMath.cashPayoutMinor(0L, stake));
        assertEquals(0L, SlotMath.winProfitTransferMinor(0L, stake));
    }

    /** Exact table expectation: lose pays 0, a win pays multiplier × stake. */
    private static double cashReturn(long stake) {
        int[] wins = SlotStakeOdds.winWeights(stake);
        SlotMath.Symbol[] symbols = SlotMath.Symbol.values();
        long returned = 0L;
        int weight = 0;
        for (int i = 0; i < symbols.length; i++) {
            returned += (long) wins[i] * SlotMath.cashPayoutMinor(symbols[i].profitMultiplier(), stake);
            weight += wins[i];
        }
        int lose = SlotStakeOdds.loseWeight(stake);
        returned += (long) lose * SlotMath.cashPayoutMinor(0L, stake);
        weight += lose;
        assertEquals(SlotMath.DENOMINATOR, weight, "stake=" + stake);
        return returned / ((double) stake * SlotMath.DENOMINATOR);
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
        double dirt100 = SlotStakeOdds.ticketChancePct(dirt, 10_000L);
        double dirt10k = SlotStakeOdds.ticketChancePct(dirt, 1_000_000L);
        double ult100 = SlotStakeOdds.ticketChancePct(ultimate, 10_000L);
        double ult10k = SlotStakeOdds.ticketChancePct(ultimate, 1_000_000L);
        assertTrue(dirt100 < chestDirt);
        assertTrue(dirt10k < dirt100);
        assertTrue(ult100 > chestUlt);
        assertTrue(ult10k > ult100);
        assertTrue(ult10k / chestUlt <= 1.40, "ultimate boost too large: " + ult10k);
    }

    @Test
    void ticketChanceScalesDownProportionallyBelowReferenceStake() {
        GachaTicketItems.Rarity dirt = GachaTicketItems.Rarity.DIRT;
        GachaTicketItems.Rarity ultimate = GachaTicketItems.Rarity.ULTIMATE;
        double dirt1 = SlotStakeOdds.ticketChancePct(dirt, 100L);
        double dirt10 = SlotStakeOdds.ticketChancePct(dirt, 1_000L);
        double dirt100 = SlotStakeOdds.ticketChancePct(dirt, 10_000L);
        double ult1 = SlotStakeOdds.ticketChancePct(ultimate, 100L);
        double ult100 = SlotStakeOdds.ticketChancePct(ultimate, 10_000L);
        assertTrue(dirt1 > 0.0 && dirt1 < dirt10 && dirt10 < dirt100);
        assertTrue(ult1 > 0.0 && ult1 < ult100);
        double expectedDirt1 =
                GachaChestListener.chance(dirt, false)
                        * (1.0 + SlotStakeOdds.tilt(100L) * (SlotStakeOdds.ticketTilt(dirt) - 1.0))
                        * (100.0 / SlotStakeOdds.REFERENCE_STAKE_MINOR);
        assertEquals(expectedDirt1, dirt1, 1.0e-12);
        assertEquals(0.0, SlotStakeOdds.ticketChancePct(dirt, 0L));
        assertEquals(0.0, SlotStakeOdds.ticketChancePct(dirt, -100L));
    }

    @Test
    void validateStakeEnforcesMinimumAndMaximum() {
        assertEquals(
                "金額が不正です", SlotService.validateStake(0L, 10_000L, 1_000_000L, 2));
        assertEquals(
                "最低賭け金は 100.00 コインです",
                SlotService.validateStake(9_999L, 10_000L, 1_000_000L, 2));
        assertEquals(
                "最低賭け金は 100.00 コインです",
                SlotService.validateStake(100L, 10_000L, 1_000_000L, 2));
        assertEquals(null, SlotService.validateStake(10_000L, 10_000L, 1_000_000L, 2));
        assertEquals(null, SlotService.validateStake(1_000_000L, 10_000L, 1_000_000L, 2));
        assertEquals(
                "上限超過 最大=10000.00",
                SlotService.validateStake(1_000_001L, 10_000L, 1_000_000L, 2));
    }

    @Test
    void clampDefaultStakeEnforcesMinimum() {
        assertEquals(10_000L, SlotService.clampDefaultStake(1_000L, 10_000L));
        assertEquals(10_000L, SlotService.clampDefaultStake(10_000L, 10_000L));
        assertEquals(50_000L, SlotService.clampDefaultStake(50_000L, 10_000L));
    }

    @Test
    void oddsLinesMentionStakePersonality() {
        String joined = String.join("\n", SlotStakeOdds.oddsLines());
        assertTrue(joined.contains("低額ほど小当たり"));
        assertTrue(joined.contains("トーテム"));
        assertTrue(joined.contains("宝箱"));
        assertTrue(joined.contains("98.00"));
        assertTrue(joined.contains("賭け金込み"));
        assertTrue(joined.contains("100コイン"));
        assertTrue(joined.contains("(100 / 1000 / 10000)"));
        assertFalse(joined.contains("賭け金+"));
        assertFalse(joined.contains("(1 / 100 / 10000)"));
        assertFalse(joined.contains("§71コイン "));
        assertFalse(joined.contains("§710コイン "));
    }

    private static int sum(int[] weights) {
        int total = 0;
        for (int weight : weights) {
            total += weight;
        }
        return total;
    }
}
