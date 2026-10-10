package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class SlotMathTest {
    @Test
    void threeOfAKindPaysCoins() {
        SlotMath.SpinResult result =
                new SlotMath.SpinResult(
                        new SlotMath.Symbol[] {
                            SlotMath.Symbol.TOTEM, SlotMath.Symbol.TOTEM, SlotMath.Symbol.TOTEM
                        },
                        50L,
                        SlotMath.OutcomeKind.THREE_OF_A_KIND,
                        List.of(),
                        true);
        assertTrue(result.coinWin());
        assertEquals(50L, result.profitMultiplier());
        assertTrue(SlotMath.isThreeOfAKind(result.reels()));
        assertTrue(result.peka());
    }

    @Test
    void losingReelsAreNotTriple() {
        Random r = new Random(99L);
        int nearMiss = 0;
        for (int i = 0; i < 400; i++) {
            SlotMath.SpinResult result = SlotMath.roll(r);
            if (result.kind() == SlotMath.OutcomeKind.LOSE) {
                assertFalse(SlotMath.isThreeOfAKind(result.reels()));
                assertEquals(0L, result.profitMultiplier());
                if (twoMatch(result.reels())) {
                    nearMiss++;
                }
            }
        }
        assertTrue(nearMiss > 0);
    }

    private static boolean twoMatch(SlotMath.Symbol[] reels) {
        return reels[0] == reels[1] || reels[1] == reels[2] || reels[0] == reels[2];
    }

    @Test
    void rollProducesItemTripleFromTable() {
        Random r = new Random(42L);
        boolean sawTriple = false;
        for (int i = 0; i < 100_000; i++) {
            SlotMath.SpinResult result = SlotMath.roll(r);
            if (result.kind() == SlotMath.OutcomeKind.THREE_OF_A_KIND) {
                sawTriple = true;
                assertTrue(SlotMath.isThreeOfAKind(result.reels()));
                assertTrue(result.profitMultiplier() > 0L);
            }
        }
        assertTrue(sawTriple);
    }

    @Test
    void rtpNearTarget() {
        double rtp = SlotMath.rtpNumerator() * 100.0 / SlotMath.rtpDenominator();
        assertTrue(rtp >= 97.0 && rtp <= 100.0, "rtp=" + rtp);
    }

    @Test
    void ticketInPlayDirtRateBelowChestAtReferenceStake() {
        Random r = new Random(7L);
        int inPlay = 0;
        int n = 40_000;
        for (int i = 0; i < n; i++) {
            if (SlotMath.rollInPlay(r, 1.0) == GachaTicketItems.Rarity.DIRT) {
                inPlay++;
            }
        }
        double rate = inPlay * 100.0 / n;
        double expected =
                SlotStakeOdds.ticketChancePct(
                        GachaTicketItems.Rarity.DIRT, SlotStakeOdds.REFERENCE_STAKE_MINOR);
        assertTrue(rate > expected - 1.5 && rate < expected + 1.5, "dirt in-play rate=" + rate);
        assertTrue(expected < GachaChestListener.chance(GachaTicketItems.Rarity.DIRT, false));
    }

    @Test
    void ticketPayOnlyWhenThreeAlign() {
        Random r = new Random(11L);
        int paid = 0;
        int teased = 0;
        int n = 40_000;
        for (int i = 0; i < n; i++) {
            SlotMath.TicketRoll scene = SlotMath.rollTicketScene(r, SlotLuck.NONE, false);
            int faces = 0;
            for (int f = 0; f < 3; f++) {
                if (scene.faces()[f] != null) {
                    faces++;
                }
            }
            if (scene.paid().contains(GachaTicketItems.Rarity.DIRT)) {
                paid++;
                assertEquals(3, faces);
            } else if (faces > 0 && faces < 3) {
                teased++;
                assertTrue(scene.paid().isEmpty());
            }
        }
        double payRate = paid * 100.0 / n;
        assertTrue(payRate > 2.5 && payRate < 5.5, "dirt pay rate=" + payRate);
        assertTrue(teased > 1_000, "tease=" + teased);
    }

    @Test
    void ticketBonusWeightsDivergeFromChestTowardRares() {
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                assertEquals(0, SlotMath.weightPpm(rarity));
                continue;
            }
            int slot = SlotMath.weightPpm(rarity);
            int chest = (int) Math.round(GachaChestListener.chance(rarity, false) * 10_000.0);
            if (SlotStakeOdds.ticketTilt(rarity) < 1.0) {
                assertTrue(slot < chest, rarity.name() + " slot=" + slot + " chest=" + chest);
            } else if (SlotStakeOdds.ticketTilt(rarity) > 1.0) {
                assertTrue(slot > chest, rarity.name() + " slot=" + slot + " chest=" + chest);
            }
        }
    }

    @Test
    void ticketHitShowsTicketLineNotCoinSymbols() {
        SlotMath.SpinResult result =
                new SlotMath.SpinResult(
                        new SlotMath.Symbol[] {
                            SlotMath.Symbol.BELL, SlotMath.Symbol.TOTEM, SlotMath.Symbol.APPLE
                        },
                        0L,
                        SlotMath.OutcomeKind.LOSE,
                        List.of(GachaTicketItems.Rarity.POTETO),
                        false);
        assertEquals(GachaTicketItems.Rarity.POTETO, result.bestTicket());
        assertTrue(result.visualLine().contains("ポテト"));
        assertFalse(result.visualLine().contains("ベル"));
        assertTrue(result.displayLine().contains("ベル"));
    }

    @Test
    void twoTicketFacesAreMiss() {
        SlotMath.SpinResult result =
                new SlotMath.SpinResult(
                        new SlotMath.Symbol[] {
                            SlotMath.Symbol.APPLE, SlotMath.Symbol.BELL, SlotMath.Symbol.TOTEM
                        },
                        0L,
                        SlotMath.OutcomeKind.LOSE,
                        List.of(),
                        false,
                        new GachaTicketItems.Rarity[] {
                            GachaTicketItems.Rarity.DIRT, GachaTicketItems.Rarity.DIRT, null
                        });
        assertFalse(result.hasTicketBonus());
        assertTrue(result.showsTicket(0));
        assertTrue(result.showsTicket(1));
        assertFalse(result.showsTicket(2));
        assertTrue(result.visualLine().contains("ダート"));
        assertTrue(result.visualLine().contains("トーテム"));
    }

    @Test
    void totemNearMissIsNotJackpot() {
        Random r = new Random(1L);
        for (int i = 0; i < 50; i++) {
            SlotMath.Symbol[] reels = SlotMath.totemNearMiss(r);
            assertFalse(SlotMath.isThreeOfAKind(reels));
            int totems = 0;
            for (SlotMath.Symbol s : reels) {
                if (s == SlotMath.Symbol.TOTEM) {
                    totems++;
                }
            }
            assertEquals(2, totems);
        }
    }

    @Test
    void spectacleRanksRarerHitsHigher() {
        assertTrue(SlotMath.coinSpectacle(SlotMath.Symbol.TOTEM) > SlotMath.coinSpectacle(SlotMath.Symbol.GOLD));
        assertTrue(SlotMath.coinSpectacle(SlotMath.Symbol.GOLD) > SlotMath.coinSpectacle(SlotMath.Symbol.APPLE));
        assertTrue(SlotMath.coinSpectacle(SlotMath.Symbol.FIREWORK) > SlotMath.coinSpectacle(SlotMath.Symbol.DIAMOND));
        assertTrue(
                SlotMath.ticketSpectacle(GachaTicketItems.Rarity.MORIMORI)
                        > SlotMath.ticketSpectacle(GachaTicketItems.Rarity.ULTIMATE));
        assertTrue(SlotMath.ultimateOrAbove(GachaTicketItems.Rarity.ULTIMATE));
        assertTrue(SlotMath.ultimateOrAbove(GachaTicketItems.Rarity.GODLIKE));
        assertFalse(SlotMath.ultimateOrAbove(GachaTicketItems.Rarity.EPIC));
        assertTrue(new SlotMath.SpinResult(
                        new SlotMath.Symbol[] {
                            SlotMath.Symbol.BELL, SlotMath.Symbol.BELL, SlotMath.Symbol.BELL
                        },
                        8L,
                        SlotMath.OutcomeKind.THREE_OF_A_KIND,
                        java.util.List.of(),
                        false)
                .hypeCoin());
        assertFalse(new SlotMath.SpinResult(
                        new SlotMath.Symbol[] {
                            SlotMath.Symbol.APPLE, SlotMath.Symbol.APPLE, SlotMath.Symbol.APPLE
                        },
                        2L,
                        SlotMath.OutcomeKind.THREE_OF_A_KIND,
                        java.util.List.of(),
                        false)
                .hypeCoin());
    }

    @Test
    void goldAndTotemWinsAlwaysPeka() {
        Random r = new Random(3L);
        int gold = 0;
        int totem = 0;
        for (int i = 0; i < 200_000; i++) {
            SlotMath.SpinResult result = SlotMath.roll(r);
            if (result.kind() != SlotMath.OutcomeKind.THREE_OF_A_KIND) {
                continue;
            }
            if (result.reels()[0] == SlotMath.Symbol.GOLD) {
                gold++;
                assertTrue(result.peka());
            }
            if (result.reels()[0] == SlotMath.Symbol.TOTEM) {
                totem++;
                assertTrue(result.peka());
            }
        }
        assertTrue(gold > 0 && totem > 0, "gold=" + gold + " totem=" + totem);
    }

    @Test
    void oddsLinesNonEmpty() {
        assertFalse(SlotMath.oddsLines().isEmpty());
    }
}
