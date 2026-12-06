package dev.fugu.lounge.roulette;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.lounge.roulette.RouletteTableEngine.ActionResult;
import dev.fugu.lounge.roulette.RouletteTableEngine.Phase;
import dev.fugu.lounge.roulette.RouletteTableEngine.PlayerSeat;
import dev.fugu.lounge.roulette.RouletteTableEngine.SpinOutcome;
import dev.fugu.lounge.roulette.RouletteTableEngine.SpinPlayerSettlement;
import dev.fugu.lounge.roulette.RouletteWheel.PocketColor;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RouletteEngineTest {

    @Test
    void wheelContainsAll37PocketsExactlyOnceWithAuthenticColorsAndAngles() {
        List<Integer> seq = RouletteWheel.clockwiseSequence();
        assertEquals(37, seq.size());
        assertEquals(0, seq.getFirst());
        assertEquals(26, seq.getLast());
        assertEquals(37, new HashSet<>(seq).size());

        int green = 0;
        int red = 0;
        int black = 0;
        for (int p = 0; p < 37; p++) {
            assertTrue(RouletteWheel.isValidPocket(p));
            int idx = RouletteWheel.wheelIndex(p);
            assertEquals(p, RouletteWheel.pocketAtWheelIndex(idx));
            assertEquals(idx * (360.0 / 37.0), RouletteWheel.pocketAngleDegrees(p), 1e-9);

            PocketColor color = RouletteWheel.colorOf(p);
            switch (color) {
                case GREEN -> {
                    green++;
                    assertTrue(RouletteWheel.isGreen(p));
                    assertFalse(RouletteWheel.isRed(p));
                    assertFalse(RouletteWheel.isBlack(p));
                }
                case RED -> {
                    red++;
                    assertTrue(RouletteWheel.isRed(p));
                    assertFalse(RouletteWheel.isBlack(p));
                    assertFalse(RouletteWheel.isGreen(p));
                }
                case BLACK -> {
                    black++;
                    assertTrue(RouletteWheel.isBlack(p));
                    assertFalse(RouletteWheel.isRed(p));
                    assertFalse(RouletteWheel.isGreen(p));
                }
            }
        }
        assertEquals(1, green);
        assertEquals(18, red);
        assertEquals(18, black);
        assertEquals("緑 0", RouletteWheel.pocketLabelJp(0));
        assertEquals("赤 32", RouletteWheel.pocketLabelJp(32));
        assertEquals("黒 17", RouletteWheel.pocketLabelJp(17));
        assertEquals("黒 26", RouletteWheel.pocketLabelJp(26));

        assertFalse(RouletteWheel.isValidPocket(-1));
        assertFalse(RouletteWheel.isValidPocket(37));
        assertThrows(IllegalArgumentException.class, () -> RouletteWheel.colorOf(37));
        assertThrows(IllegalArgumentException.class, () -> RouletteWheel.pocketAtWheelIndex(-1));
        assertThrows(IllegalArgumentException.class, () -> RouletteWheel.pocketAtWheelIndex(37));

        Random deterministic = new Random(42L);
        for (int i = 0; i < 100; i++) {
            assertTrue(RouletteWheel.isValidPocket(RouletteWheel.spin(deterministic)));
        }
        assertTrue(RouletteWheel.isValidPocket(RouletteWheel.spin()));
    }

    @Test
    void all157SpotsAreRegisteredWithExactCoverageAndRtp36Over37() {
        assertEquals(157, RouletteBetSpot.ALL_SPOTS.size());
        assertEquals(157, RouletteBetSpot.BY_ID.size());

        Map<RouletteBetType, Integer> counts = new EnumMap<>(RouletteBetType.class);
        Set<String> seenIds = new HashSet<>();
        for (RouletteBetSpot spot : RouletteBetSpot.ALL_SPOTS) {
            assertTrue(seenIds.add(spot.id()), "Duplicate spot id: " + spot.id());
            counts.merge(spot.type(), 1, Integer::sum);

            int[] covered = spot.coveredNumbers();
            assertEquals(spot.type().coveredCount(), covered.length, spot.id());
            assertEquals(36 / spot.type().coveredCount(), spot.type().totalMultiplier());
            assertEquals(spot.type().totalMultiplier() - 1, spot.type().netProfitMultiplier());
            assertEquals(spot.type().coveredCount(), Long.bitCount(spot.pocketMask()), spot.id());

            // Verify sorted ascending and matches pocketMask
            for (int i = 0; i < covered.length; i++) {
                assertTrue(spot.covers(covered[i]));
                if (i > 0) {
                    assertTrue(covered[i - 1] < covered[i]);
                }
            }

            // Mathematical RTP proof: sum over all 37 pockets for 100-unit stake == 3600 (36/37 = 97.2973%)
            long totalReturned = 0L;
            for (int pocket = 0; pocket <= 36; pocket++) {
                long payout = spot.totalPayoutFor(100L, pocket);
                if (spot.covers(pocket)) {
                    assertEquals(100L * spot.type().totalMultiplier(), payout, spot.id() + " on " + pocket);
                } else {
                    assertEquals(0L, payout, spot.id() + " on " + pocket);
                }
                totalReturned += payout;
            }
            assertEquals(3600L, totalReturned, "RTP sum mismatch for " + spot.id());
        }

        assertEquals(37, counts.get(RouletteBetType.STRAIGHT));
        assertEquals(60, counts.get(RouletteBetType.SPLIT));
        assertEquals(14, counts.get(RouletteBetType.STREET));
        assertEquals(23, counts.get(RouletteBetType.CORNER));
        assertEquals(11, counts.get(RouletteBetType.SIX_LINE));
        assertEquals(3, counts.get(RouletteBetType.DOZEN));
        assertEquals(3, counts.get(RouletteBetType.COLUMN));
        assertEquals(6, counts.get(RouletteBetType.EVEN_MONEY));
    }

    @Test
    void aliasParserResolvesCanonicalAndFriendlyAliasesAndRejectsInvalidOnes() {
        assertEquals("S_17", RouletteBetSpot.parseUserAlias("17").orElseThrow().id());
        assertEquals("S_0", RouletteBetSpot.parseUserAlias("0").orElseThrow().id());
        assertEquals("S_17", RouletteBetSpot.parseUserAlias("s_17").orElseThrow().id());
        assertEquals("S_17", RouletteBetSpot.parseUserAlias("straight 17").orElseThrow().id());
        assertEquals("H_14_17", RouletteBetSpot.parseUserAlias("14/17").orElseThrow().id());
        assertEquals("H_14_17", RouletteBetSpot.parseUserAlias("half 14 17").orElseThrow().id());
        assertEquals("H_14_17", RouletteBetSpot.parseUserAlias("split 14-17").orElseThrow().id());
        assertEquals("H_0_2", RouletteBetSpot.parseUserAlias("0/2").orElseThrow().id());
        assertEquals("ST_0_1_2", RouletteBetSpot.parseUserAlias("0/1/2").orElseThrow().id());
        assertEquals("ST_1_2_3", RouletteBetSpot.parseUserAlias("1-3").orElseThrow().id());
        assertEquals("C_0_1_2_3", RouletteBetSpot.parseUserAlias("0/1/2/3").orElseThrow().id());
        assertEquals("C_1_2_4_5", RouletteBetSpot.parseUserAlias("1/2/4/5").orElseThrow().id());
        assertEquals("L_1_6", RouletteBetSpot.parseUserAlias("1-6").orElseThrow().id());
        assertEquals("RED", RouletteBetSpot.parseUserAlias("red").orElseThrow().id());
        assertEquals("RED", RouletteBetSpot.parseUserAlias("赤").orElseThrow().id());
        assertEquals("BLACK", RouletteBetSpot.parseUserAlias("black").orElseThrow().id());
        assertEquals("BLACK", RouletteBetSpot.parseUserAlias("黒").orElseThrow().id());
        assertEquals("EVEN", RouletteBetSpot.parseUserAlias("even").orElseThrow().id());
        assertEquals("EVEN", RouletteBetSpot.parseUserAlias("偶数").orElseThrow().id());
        assertEquals("ODD", RouletteBetSpot.parseUserAlias("odd").orElseThrow().id());
        assertEquals("ODD", RouletteBetSpot.parseUserAlias("奇数").orElseThrow().id());
        assertEquals("LOW", RouletteBetSpot.parseUserAlias("low").orElseThrow().id());
        assertEquals("LOW", RouletteBetSpot.parseUserAlias("1-18").orElseThrow().id());
        assertEquals("HIGH", RouletteBetSpot.parseUserAlias("high").orElseThrow().id());
        assertEquals("HIGH", RouletteBetSpot.parseUserAlias("19-36").orElseThrow().id());
        assertEquals("DOZ_1", RouletteBetSpot.parseUserAlias("1st12").orElseThrow().id());
        assertEquals("DOZ_1", RouletteBetSpot.parseUserAlias("doz1").orElseThrow().id());
        assertEquals("DOZ_2", RouletteBetSpot.parseUserAlias("doz2").orElseThrow().id());
        assertEquals("DOZ_3", RouletteBetSpot.parseUserAlias("doz3").orElseThrow().id());
        assertEquals("COL_1", RouletteBetSpot.parseUserAlias("col1").orElseThrow().id());
        assertEquals("COL_2", RouletteBetSpot.parseUserAlias("col2").orElseThrow().id());
        assertEquals("COL_3", RouletteBetSpot.parseUserAlias("col3").orElseThrow().id());

        assertTrue(RouletteBetSpot.parseUserAlias(null).isEmpty());
        assertTrue(RouletteBetSpot.parseUserAlias("   ").isEmpty());
        assertTrue(RouletteBetSpot.parseUserAlias("37").isEmpty());
        assertTrue(RouletteBetSpot.parseUserAlias("1/36").isEmpty());
        assertTrue(RouletteBetSpot.parseUserAlias("14/14").isEmpty());
        assertTrue(RouletteBetSpot.parseUserAlias("unknown_spot").isEmpty());
    }

    @Test
    void bettingControlsSupportMultiChipRemoveUndoClearDoubleAndRebetWithCapEnforcement() {
        RouletteTableEngine engine = new RouletteTableEngine();
        UUID p1 = UUID.randomUUID();
        assertTrue(engine.seatPlayer(p1, "Alice", false, 50_000L).ok());

        assertTrue(engine.placeBet(p1, "S_17", 1_000L, 100_000L, 100_000L).ok());
        assertTrue(engine.placeBet(p1, "S_17", 500L, 100_000L, 100_000L).ok());
        assertTrue(engine.placeBet(p1, "RED", 5_000L, 100_000L, 100_000L).ok());
        assertEquals(1_500L, engine.seat(p1).orElseThrow().stagedBets().get("S_17"));
        assertEquals(6_500L, engine.seat(p1).orElseThrow().totalStagedCoins());

        // Partial remove + undo restores it
        assertTrue(engine.removeBet(p1, "S_17", 500L).ok());
        assertEquals(1_000L, engine.seat(p1).orElseThrow().stagedBets().get("S_17"));
        assertTrue(engine.undoBet(p1).ok());
        assertEquals(1_500L, engine.seat(p1).orElseThrow().stagedBets().get("S_17"));

        // Full remove (chipCoins <= 0 removes entire spot)
        assertTrue(engine.removeBet(p1, "RED", 0L).ok());
        assertFalse(engine.seat(p1).orElseThrow().stagedBets().containsKey("RED"));

        // Double bets
        assertTrue(engine.doubleBets(p1, 100_000L, 100_000L).ok());
        assertEquals(3_000L, engine.seat(p1).orElseThrow().stagedBets().get("S_17"));

        // Clear
        assertTrue(engine.clearBets(p1).ok());
        assertEquals(0L, engine.seat(p1).orElseThrow().totalStagedCoins());
        assertFalse(engine.undoBet(p1).ok());

        // 50,000C cap enforcement and double overflow rejection
        for (int i = 0; i < 3; i++) {
            assertTrue(engine.placeBet(p1, "RED", 10_000L, 200_000L, 200_000L).ok());
        }
        assertEquals(30_000L, engine.seat(p1).orElseThrow().totalStagedCoins());
        ActionResult overDouble = engine.doubleBets(p1, 200_000L, 200_000L);
        assertFalse(overDouble.ok());
        assertEquals(30_000L, engine.seat(p1).orElseThrow().totalStagedCoins());

        // Spin once to populate lastSpinBets, then test Rebet
        assertTrue(engine.markReadyAndCheckStart(p1));
        engine.beginSpin(Set.of(p1), 32, 12345L); // 32 is Red
        SpinOutcome outcome = engine.finishSpin();
        assertEquals(Phase.RESULT, engine.phase());
        assertEquals(60_000L, outcome.settlements().getFirst().totalPayoutCoins());
        assertEquals(0L, engine.seat(p1).orElseThrow().totalStagedCoins());

        assertTrue(engine.rebet(p1, 200_000L, 200_000L).ok());
        assertEquals(Phase.BETTING, engine.phase());
        assertEquals(30_000L, engine.seat(p1).orElseThrow().totalStagedCoins());
    }

    @Test
    void enforcesRealBalanceDailyCapPracticeModeIsolationAndPracticeReset() {
        RouletteTableEngine engine = new RouletteTableEngine();
        UUID realPlayer = UUID.randomUUID();
        UUID practicePlayer = UUID.randomUUID();

        assertTrue(engine.seatPlayer(realPlayer, "Rich", false, 50_000L).ok());
        assertTrue(engine.seatPlayer(practicePlayer, "Tester", true, 50_000L).ok());

        // Real balance check
        assertFalse(engine.placeBet(realPlayer, "RED", 1_000L, 500L, 50_000L).ok());
        // Daily cap check
        assertFalse(engine.placeBet(realPlayer, "RED", 1_000L, 100_000L, 500L).ok());
        // Disallowed chip denomination check
        assertFalse(engine.placeBet(realPlayer, "RED", 250L, 100_000L, 100_000L).ok());
        // Valid real bet
        assertTrue(engine.placeBet(realPlayer, "RED", 1_000L, 5_000L, 5_000L).ok());

        // Practice player works with 0 real balance & 0 daily remaining
        assertTrue(engine.placeBet(practicePlayer, "S_0", 10_000L, 0L, 0L).ok());
        // Mode switch clears staged bets and ready flag
        assertTrue(engine.markReadyAndCheckStart(realPlayer) == false); // 2 seated, practicePlayer not ready
        assertTrue(engine.seat(realPlayer).orElseThrow().ready());
        assertTrue(engine.setMode(realPlayer, true).ok());
        assertTrue(engine.seat(realPlayer).orElseThrow().stagedBets().isEmpty());
        assertFalse(engine.seat(realPlayer).orElseThrow().ready());

        // Practice chip deduction, win payout, and reset
        assertTrue(engine.markReadyAndCheckStart(practicePlayer) == false);
        assertTrue(engine.placeBet(realPlayer, "RED", 1_000L, 0L, 0L).ok());
        assertTrue(engine.markReadyAndCheckStart(realPlayer));

        engine.beginSpin(Set.of(), 0, 999L); // 0 wins for practicePlayer, realPlayer (now practice) loses
        assertEquals(40_000L, engine.seat(practicePlayer).orElseThrow().practiceChips());
        SpinOutcome outcome = engine.finishSpin();
        assertEquals(360_000L, outcome.settlements().stream()
                .filter(s -> s.playerId().equals(practicePlayer)).findFirst().orElseThrow().totalPayoutCoins());
        assertEquals(400_000L, engine.seat(practicePlayer).orElseThrow().practiceChips());
        assertEquals(49_000L, engine.seat(realPlayer).orElseThrow().practiceChips());

        assertTrue(engine.resetPracticeChips(practicePlayer).ok());
        assertEquals(50_000L, engine.seat(practicePlayer).orElseThrow().practiceChips());
    }

    @Test
    void enforcesSixPlayerSeatCapAndSettlesMixedMultiplayerComboSpinAccurately() {
        RouletteTableEngine engine = new RouletteTableEngine();
        UUID[] players = new UUID[7];
        for (int i = 0; i < 6; i++) {
            players[i] = UUID.randomUUID();
            assertTrue(engine.seatPlayer(players[i], "P" + i, i % 2 == 1, 50_000L).ok());
        }
        players[6] = UUID.randomUUID();
        ActionResult seventh = engine.seatPlayer(players[6], "P6", false, 50_000L);
        assertFalse(seventh.ok());
        assertEquals(6, engine.seatCount());

        // P0 (real) plays Straight+Split+Corner+Dozen+Red all hitting on pocket 14 (Red, 2nd 12)
        UUID realId = players[0];
        assertTrue(engine.placeBet(realId, "S_14", 1_000L, 100_000L, 100_000L).ok());      // 36x = 36,000
        assertTrue(engine.placeBet(realId, "H_14_17", 1_000L, 100_000L, 100_000L).ok());   // 18x = 18,000
        assertTrue(engine.placeBet(realId, "C_10_11_13_14", 1_000L, 100_000L, 100_000L).ok()); // 9x = 9,000
        assertTrue(engine.placeBet(realId, "DOZ_2", 5_000L, 100_000L, 100_000L).ok());     // 3x = 15,000
        assertTrue(engine.placeBet(realId, "RED", 10_000L, 100_000L, 100_000L).ok());      // 2x = 20,000
        assertTrue(engine.placeBet(realId, "S_0", 1_000L, 100_000L, 100_000L).ok());       // miss = 0

        // P1 (practice) bets BLACK (misses on 14)
        UUID practiceId = players[1];
        assertTrue(engine.placeBet(practiceId, "BLACK", 5_000L, 0L, 0L).ok());

        // Only 2 of 6 seated players bet; markReady returns false until all seated ready, timer triggers beginSpin
        assertFalse(engine.markReadyAndCheckStart(realId));
        assertFalse(engine.markReadyAndCheckStart(practiceId));

        engine.beginSpin(Set.of(realId), 14, 777L);
        assertTrue(engine.isPlayerLockedInSpin(realId));
        assertTrue(engine.isPlayerLockedInSpin(practiceId));
        assertFalse(engine.unseatPlayer(realId).ok()); // real-coin participant cannot unseat mid-spin
        assertTrue(engine.unseatPlayer(practiceId).ok()); // practice participant deferred until finishSpin

        SpinOutcome outcome = engine.finishSpin();
        assertEquals(14, outcome.winningNumber());
        assertEquals(2, outcome.settlements().size());

        SpinPlayerSettlement realSettle = outcome.settlements().get(0);
        assertEquals(19_000L, realSettle.totalStakeCoins());
        assertEquals(98_000L, realSettle.totalPayoutCoins());
        assertEquals(79_000L, realSettle.netCoins());
        assertEquals(List.of("S_14", "H_14_17", "C_10_11_13_14", "DOZ_2", "RED"), realSettle.winningSpotIds());

        SpinPlayerSettlement practiceSettle = outcome.settlements().get(1);
        assertEquals(5_000L, practiceSettle.totalStakeCoins());
        assertEquals(0L, practiceSettle.totalPayoutCoins());
        assertEquals(-5_000L, practiceSettle.netCoins());
        assertTrue(practiceSettle.winningSpotIds().isEmpty());

        // Deferred practice player was unseated after settlement
        assertFalse(engine.isSeated(practiceId));
        assertTrue(engine.isSeated(realId));
    }

    @Test
    void computesWorstCaseRealTreasuryLiabilityExactly() {
        RouletteTableEngine engine = new RouletteTableEngine();
        UUID real1 = UUID.randomUUID();
        UUID practice1 = UUID.randomUUID();
        assertTrue(engine.seatPlayer(real1, "Real1", false, 50_000L).ok());
        assertTrue(engine.seatPlayer(practice1, "Practice1", true, 50_000L).ok());

        // Practice bets never count toward real treasury liability
        for (int i = 0; i < 5; i++) {
            assertTrue(engine.placeBet(practice1, "S_0", 10_000L, 0L, 0L).ok());
        }
        assertEquals(0L, engine.computeWorstCaseRealTreasuryLiabilityCoins());

        // 1,000C RED + 1,000C BLACK => 0C worst-case net profit on any pocket
        assertTrue(engine.placeBet(real1, "RED", 1_000L, 100_000L, 100_000L).ok());
        assertTrue(engine.placeBet(real1, "BLACK", 1_000L, 100_000L, 100_000L).ok());
        assertEquals(0L, engine.computeWorstCaseRealTreasuryLiabilityCoins());

        // Clear and place 50,000C Straight => 50,000 * 36 - 50,000 = 1,750,000C
        assertTrue(engine.clearBets(real1).ok());
        for (int i = 0; i < 5; i++) {
            assertTrue(engine.placeBet(real1, "S_17", 10_000L, 100_000L, 100_000L).ok());
        }
        assertEquals(1_750_000L, engine.computeWorstCaseRealTreasuryLiabilityCoins());
    }

    @Test
    void tracksHistoryMax20DeterministicHotColdAndAbortRefundsPractice() {
        RouletteTableEngine engine = new RouletteTableEngine();
        UUID p = UUID.randomUUID();
        assertTrue(engine.seatPlayer(p, "Spinner", true, 50_000L).ok());

        // Fewer than 5 spins => hot/cold return empty
        int[] firstFour = {7, 7, 17, 32};
        for (int pocket : firstFour) {
            assertTrue(engine.placeBet(p, "RED", 100L, 0L, 0L).ok());
            engine.beginSpin(Set.of(), pocket, 1L);
            engine.finishSpin();
        }
        assertTrue(engine.hotNumbers(5).isEmpty());
        assertTrue(engine.coldNumbers(5).isEmpty());

        // 5th spin enables hot/cold
        assertTrue(engine.placeBet(p, "RED", 100L, 0L, 0L).ok());
        engine.beginSpin(Set.of(), 7, 1L);
        engine.finishSpin();
        List<Integer> hot5 = engine.hotNumbers(5);
        assertEquals(5, hot5.size());
        assertEquals(7, hot5.get(0));  // 3 hits
        assertEquals(17, hot5.get(1)); // 1 hit, smaller pocket than 32
        assertEquals(32, hot5.get(2)); // 1 hit
        assertEquals(0, hot5.get(3));  // 0 hits, smallest pocket
        assertEquals(1, hot5.get(4));  // 0 hits
        assertEquals(List.of(0, 1, 2, 3, 4), engine.coldNumbers(5));

        // Push 20 more spins (total 25) and verify history ring buffer keeps newest 20
        for (int i = 0; i < 20; i++) {
            assertTrue(engine.placeBet(p, "RED", 100L, 0L, 0L).ok());
            engine.beginSpin(Set.of(), i, i);
            engine.finishSpin();
        }
        assertEquals(20, engine.history().size());
        assertEquals(19, engine.history().getFirst());
        assertEquals(0, engine.history().getLast());

        // Abort mid-spin refunds practice chips cleanly
        long chipsBeforeSpin = engine.seat(p).orElseThrow().practiceChips();
        assertTrue(engine.placeBet(p, "S_17", 5_000L, 0L, 0L).ok());
        engine.beginSpin(Set.of(), 17, 55L);
        assertEquals(chipsBeforeSpin - 5_000L, engine.seat(p).orElseThrow().practiceChips());
        engine.abortSpinRefundPractice();
        assertEquals(Phase.BETTING, engine.phase());
        assertEquals(chipsBeforeSpin, engine.seat(p).orElseThrow().practiceChips());
    }
}
