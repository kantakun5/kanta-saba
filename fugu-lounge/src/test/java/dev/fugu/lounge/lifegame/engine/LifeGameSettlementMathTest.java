package dev.fugu.lounge.lifegame.engine;

import static dev.fugu.lounge.lifegame.engine.LifeGameModels.*;
import static org.junit.jupiter.api.Assertions.*;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class LifeGameSettlementMathTest {

    private static LifeGameSettlementMath.ParticipantInput cashOnly(int seat, boolean human, long cash) {
        return new LifeGameSettlementMath.ParticipantInput(seat, human, cash, 0L, 0, 0L, 0L, 0, false, false);
    }

    @Test
    void finalAssetFormulaIncludingRelicMultiplierAndForfeit() {
        // 100k cash + 15k goal + 3 pins*15k + 20k property + 10k relic - 2 notes*25k = 140k
        assertEquals(140_000L, LifeGameSettlementMath.computeFinalAsset(
                100_000L, 15_000L, 3, 20_000L, 10_000L, 2, false, false));
        // Abyss explorer: relic 10,001 * 1.5 floor = 15,001 -> total 145,001
        assertEquals(145_001L, LifeGameSettlementMath.computeFinalAsset(
                100_000L, 15_000L, 3, 20_000L, 10_001L, 2, false, true));
        // Forfeit deduction
        assertEquals(40_000L, LifeGameSettlementMath.computeFinalAsset(
                100_000L, 15_000L, 3, 20_000L, 10_000L, 2, true, false));
        // Heavy debt goes deeply negative (no clamping in asset space)
        assertEquals(-250_000L, LifeGameSettlementMath.computeFinalAsset(
                0L, 0L, 0, 0L, 0L, 10, false, false));
    }

    @Test
    void roundSymHalfUpOnAbsoluteValue() {
        assertEquals(BigInteger.valueOf(3), LifeGameSettlementMath.roundSymDiv(BigInteger.valueOf(5), BigInteger.valueOf(2)));
        assertEquals(BigInteger.valueOf(-3), LifeGameSettlementMath.roundSymDiv(BigInteger.valueOf(-5), BigInteger.valueOf(2)));
        assertEquals(BigInteger.valueOf(2), LifeGameSettlementMath.roundSymDiv(BigInteger.valueOf(3), BigInteger.valueOf(2)));
        assertEquals(BigInteger.valueOf(0), LifeGameSettlementMath.roundSymDiv(BigInteger.valueOf(1), BigInteger.valueOf(3)));
        assertEquals(BigInteger.valueOf(1), LifeGameSettlementMath.roundSymDiv(BigInteger.valueOf(2), BigInteger.valueOf(3)));
        assertEquals(BigInteger.valueOf(-1), LifeGameSettlementMath.roundSymDiv(BigInteger.valueOf(-2), BigInteger.valueOf(3)));
        assertEquals(BigInteger.ZERO, LifeGameSettlementMath.roundSymDiv(BigInteger.ZERO, BigInteger.valueOf(7)));
    }

    @Test
    void zeroSumAndCapAndFundingForAllSizesTiersAndDistributions() {
        Random rnd = new Random(12345L);
        for (int h = 2; h <= 6; h++) {
            for (RateTier tier : RateTier.values()) {
                for (int trial = 0; trial < 60; trial++) {
                    List<LifeGameSettlementMath.ParticipantInput> inputs = new ArrayList<>();
                    for (int i = 0; i < h; i++) {
                        long assets = rnd.nextLong(-2_000_000L, 2_000_000L);
                        inputs.add(cashOnly(i, true, assets));
                    }
                    // add a bot with extreme assets; must not affect human nets
                    inputs.add(cashOnly(h, false, 999_000_000L));
                    LifeGameSettlementMath.SettlementPlan plan =
                            LifeGameSettlementMath.plan(inputs, tier);
                    assertEquals(0L, plan.totalNetMinor(), "h=" + h + " tier=" + tier);
                    long cap = plan.effectiveCapMinor();
                    long winnerTotal = 0L;
                    for (LifeGameSettlementMath.ParticipantResult r : plan.results()) {
                        if (!r.human()) {
                            assertEquals(0L, r.netMinor());
                            assertEquals(0L, r.payoutMinor());
                            continue;
                        }
                        assertTrue(Math.abs(r.netMinor()) <= cap,
                                "cap violated h=" + h + " tier=" + tier + " net=" + r.netMinor());
                        assertEquals(cap + r.netMinor(), r.payoutMinor());
                        if (r.netMinor() > 0) {
                            winnerTotal += r.netMinor();
                        }
                    }
                    // Per-winner receipt must equal net[winner] exactly (P0-1).
                    long[] received = new long[inputs.size()];
                    for (LifeGameSettlementMath.LoserFunding f : plan.loserFunding()) {
                        for (LifeGameSettlementMath.WinnerSlice w : f.slices()) {
                            // slices carry seatIndex; map back to participant position
                            for (int pi = 0; pi < inputs.size(); pi++) {
                                if (inputs.get(pi).seatIndex() == w.winnerSeatIndex()) {
                                    received[pi] += w.amountMinor();
                                }
                            }
                        }
                    }
                    for (int pi = 0; pi < inputs.size(); pi++) {
                        var r0 = plan.results().get(pi);
                        if (r0.netMinor() > 0) {
                            assertEquals(r0.netMinor(), received[pi],
                                    "winner receipts must equal net h=" + h + " tier=" + tier);
                        } else {
                            assertEquals(0L, received[pi]);
                        }
                    }
                    long sliceTotal = 0L;
                    for (LifeGameSettlementMath.LoserFunding f : plan.loserFunding()) {
                        assertEquals(cap, f.capturedMinor());
                        assertEquals(-f.distributableMinor(),
                                plan.resultFor(f.seatIndex()).netMinor());
                        assertEquals(f.capturedMinor(), f.refundMinor() + f.sliceSum(),
                                "funding must sum exactly to captured hold");
                        assertEquals(f.distributableMinor(), f.sliceSum());
                        sliceTotal += f.sliceSum();
                        for (LifeGameSettlementMath.WinnerSlice w : f.slices()) {
                            assertTrue(plan.resultFor(w.winnerSeatIndex()).netMinor() > 0);
                            assertTrue(w.amountMinor() > 0);
                        }
                    }
                    assertEquals(winnerTotal, sliceTotal, "winner slices must equal total winner net");
                }
            }
        }
    }

    @Test
    void extremeAssetsDoNotOverflowAndClampExactly() {
        long big = Long.MAX_VALUE / 4L;
        LifeGameSettlementMath.SettlementPlan plan = LifeGameSettlementMath.plan(
                List.of(cashOnly(0, true, big), cashOnly(1, true, -big), cashOnly(2, true, 0L)),
                RateTier.WHALE);
        assertEquals(0L, plan.totalNetMinor());
        long cap = plan.effectiveCapMinor();
        assertEquals(5_000_000L, cap);
        for (LifeGameSettlementMath.ParticipantResult r : plan.results()) {
            assertTrue(Math.abs(r.netMinor()) <= cap);
        }
        // two-player extreme: exactly clamped to the cap
        LifeGameSettlementMath.SettlementPlan p2 = LifeGameSettlementMath.plan(
                List.of(cashOnly(0, true, big), cashOnly(1, true, -big)), RateTier.STANDARD);
        assertEquals(500_000L, p2.resultFor(0).netMinor());
        assertEquals(-500_000L, p2.resultFor(1).netMinor());
        assertEquals(1_000_000L, p2.resultFor(0).payoutMinor());
        assertEquals(0L, p2.resultFor(1).payoutMinor());
        assertEquals(1, p2.loserFunding().size());
        assertEquals(500_000L, p2.loserFunding().get(0).sliceSum());
    }

    @Test
    void fourPlayerCounterexampleWinnerReceiptsExact() {
        // Patrol P0-1 counterexample: LIGHT, assets below -> net [+5,+1,-3,-3].
        LifeGameSettlementMath.SettlementPlan plan = LifeGameSettlementMath.plan(
                List.of(cashOnly(0, true, 100_060L), cashOnly(1, true, 100_040L),
                        cashOnly(2, true, 100_000L), cashOnly(3, true, 100_000L)),
                RateTier.LIGHT);
        assertEquals(33_333L, plan.perPairCapMinor());
        assertEquals(5L, plan.resultFor(0).netMinor());
        assertEquals(1L, plan.resultFor(1).netMinor());
        assertEquals(-3L, plan.resultFor(2).netMinor());
        assertEquals(-3L, plan.resultFor(3).netMinor());
        long[] received = new long[4];
        for (var f : plan.loserFunding()) {
            assertEquals(plan.effectiveCapMinor(), f.refundMinor() + f.sliceSum());
            for (var w : f.slices()) {
                received[w.winnerSeatIndex()] += w.amountMinor();
            }
        }
        assertEquals(5L, received[0], "seat0 must receive exactly its net");
        assertEquals(1L, received[1], "seat1 must receive exactly its net");
        assertEquals(0L, received[2]);
        assertEquals(0L, received[3]);
    }

    @Test
    void perPairCapFloorRemaindersForAllHumanCounts() {
        // LIGHT cap = 100,000 minor. M = floor(100000 / (h-1)); with assets spaced
        // by 2,000,000 every pair clamps, so top net == (h-1)*M exactly.
        int[][] expected = {
                {3, 50_000, 100_000},
                {4, 33_333, 99_999},
                {5, 25_000, 100_000},
                {6, 20_000, 100_000},
        };
        for (int[] row : expected) {
            int h = row[0];
            List<LifeGameSettlementMath.ParticipantInput> inputs = new ArrayList<>();
            for (int i = 0; i < h; i++) {
                inputs.add(cashOnly(i, true, (long) (h - 1 - i) * 2_000_000L));
            }
            var plan = LifeGameSettlementMath.plan(inputs, RateTier.LIGHT);
            assertEquals(row[1], plan.perPairCapMinor(), "h=" + h);
            assertEquals(row[2], plan.resultFor(0).netMinor(), "h=" + h + " top net == (h-1)*M");
            assertEquals(-row[2], plan.resultFor(h - 1).netMinor(), "h=" + h);
            assertEquals(0L, plan.totalNetMinor());
            long[] received = new long[h];
            for (var f : plan.loserFunding()) {
                for (var w : f.slices()) {
                    received[w.winnerSeatIndex()] += w.amountMinor();
                }
            }
            for (int i = 0; i < h; i++) {
                long net = plan.resultFor(i).netMinor();
                assertEquals(net > 0 ? net : 0L, received[i], "winner receipt h=" + h + " seat=" + i);
            }
        }
    }

    @Test
    void tiesProduceZeroNetsAndNoFunding() {
        LifeGameSettlementMath.SettlementPlan plan = LifeGameSettlementMath.plan(
                List.of(cashOnly(0, true, 100_000L), cashOnly(1, true, 100_000L),
                        cashOnly(2, true, 100_000L)),
                RateTier.HIGH);
        for (LifeGameSettlementMath.ParticipantResult r : plan.results()) {
            assertEquals(0L, r.netMinor());
            assertEquals(2_000_000L, r.payoutMinor());
        }
        assertTrue(plan.loserFunding().isEmpty());
    }

    @Test
    void freeTierAndSingleHumanForceZero() {
        LifeGameSettlementMath.SettlementPlan free = LifeGameSettlementMath.plan(
                List.of(cashOnly(0, true, 1_000_000L), cashOnly(1, true, -1_000_000L)),
                RateTier.FREE);
        assertEquals(0L, free.effectiveCapMinor());
        for (LifeGameSettlementMath.ParticipantResult r : free.results()) {
            assertEquals(0L, r.netMinor());
            assertEquals(0L, r.payoutMinor());
        }
        assertTrue(free.loserFunding().isEmpty());

        // 1 human + bots: forced free regardless of selected tier
        LifeGameSettlementMath.SettlementPlan solo = LifeGameSettlementMath.plan(
                List.of(cashOnly(0, true, 5_000_000L), cashOnly(1, false, -5_000_000L),
                        cashOnly(2, false, 0L)),
                RateTier.WHALE);
        assertEquals(0L, solo.effectiveCapMinor());
        assertEquals(0L, solo.resultFor(0).netMinor());
        assertEquals(0L, solo.totalNetMinor());

        // 0 humans
        LifeGameSettlementMath.SettlementPlan none = LifeGameSettlementMath.plan(
                List.of(cashOnly(0, false, 123L), cashOnly(1, false, 456L)), RateTier.HIGH);
        assertEquals(0L, none.effectiveCapMinor());
        assertEquals(0L, none.totalNetMinor());
    }

    @Test
    void debtAndForfeitInputsFlowThrough() {
        LifeGameSettlementMath.ParticipantInput poor = new LifeGameSettlementMath.ParticipantInput(
                0, true, 0L, 0L, 1, 0L, 0L, 12, false, false); // asset = 15k - 300k
        LifeGameSettlementMath.ParticipantInput rich = new LifeGameSettlementMath.ParticipantInput(
                1, true, 500_000L, 50_000L, 6, 0L, 0L, 0, false, false);
        LifeGameSettlementMath.ParticipantInput quitter = new LifeGameSettlementMath.ParticipantInput(
                2, true, 200_000L, 0L, 2, 0L, 30_000L, 0, true, false);
        LifeGameSettlementMath.SettlementPlan plan = LifeGameSettlementMath.plan(
                List.of(poor, rich, quitter), RateTier.LIGHT);
        assertEquals(-285_000L, plan.resultFor(0).finalAsset());
        assertEquals(640_000L, plan.resultFor(1).finalAsset());
        assertEquals(160_000L, plan.resultFor(2).finalAsset()); // 200k+30k pins+30k relic-100k forfeit
        assertEquals(0L, plan.totalNetMinor());
        assertTrue(plan.resultFor(0).netMinor() < 0);
        assertTrue(plan.resultFor(1).netMinor() > 0);
    }

    @Test
    void botAssetsDoNotAffectHumanNets() {
        List<LifeGameSettlementMath.ParticipantInput> base = List.of(
                cashOnly(0, true, 300_000L), cashOnly(1, true, 100_000L), cashOnly(2, false, 0L));
        List<LifeGameSettlementMath.ParticipantInput> withRichBot = List.of(
                cashOnly(0, true, 300_000L), cashOnly(1, true, 100_000L), cashOnly(2, false, Long.MAX_VALUE / 4L));
        var p1 = LifeGameSettlementMath.plan(base, RateTier.STANDARD);
        var p2 = LifeGameSettlementMath.plan(withRichBot, RateTier.STANDARD);
        assertEquals(p1.resultFor(0).netMinor(), p2.resultFor(0).netMinor());
        assertEquals(p1.resultFor(1).netMinor(), p2.resultFor(1).netMinor());
    }
}
