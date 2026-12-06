package dev.fugu.lounge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.DartRules.Mode;
import dev.fugu.lounge.core.DartRules.ThrowOutcome;
import dev.fugu.lounge.core.DartboardScoring.HitResult;
import dev.fugu.lounge.core.DartboardScoring.Ring;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DartRulesTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000202");

    private static HitResult t20() {
        return new HitResult(Ring.TRIPLE, 20, 3, 60, "T20", "トリプル 20");
    }

    private static HitResult d20() {
        return new HitResult(Ring.DOUBLE, 20, 2, 40, "D20", "ダブル 20");
    }

    private static HitResult s1() {
        return new HitResult(Ring.OUTER_SINGLE, 1, 1, 1, "S1", "シングル 1");
    }

    private static HitResult s20() {
        return new HitResult(Ring.OUTER_SINGLE, 20, 1, 20, "S20", "シングル 20");
    }

    private static HitResult bull() {
        return new HitResult(Ring.OUTER_BULL, 25, 1, 25, "BULL", "ブル");
    }

    private static HitResult dbull() {
        return new HitResult(Ring.INNER_BULL, 25, 2, 50, "DBULL", "インナーブル");
    }

    @Test
    void fiveOhOneDoubleOutHandlesTon80BustAndCheckout() {
        DartRules game = new DartRules(Mode.X01_501, List.of(P1, P2), true);
        // P1 hits 180 -> remaining 321
        game.recordThrow(t20());
        game.recordThrow(t20());
        ThrowOutcome ton80 = game.recordThrow(t20());
        assertEquals("TON 80!", ton80.callout());
        assertEquals(1, game.oneEighties(0));
        assertEquals(321, game.score(0));
        assertEquals(P2, game.activePlayer());

        // P2 hits 3 bulls -> HAT TRICK!
        game.recordThrow(bull());
        game.recordThrow(dbull());
        ThrowOutcome hat = game.recordThrow(bull());
        assertEquals("HAT TRICK!", hat.callout());
        assertEquals(3, game.bullsHit(1));

        // Bring P1 down to 40: 321 - 180 = 141 -> T20 + T19 + S24? Let's use T20+T20+S20=140 -> 181 -> T20+T20+S1=121 -> T20+S20+S1=81 -> S1+S20+S20=41 -> wait
        // Easier: 321 - (T20+T20+T20=180) = 141
        game.recordThrow(t20());
        game.recordThrow(t20());
        game.recordThrow(t20()); // P1 = 141
        // P2 skips with misses
        HitResult miss = DartboardScoring.score(2.0, 0.0);
        game.recordThrow(miss);
        game.recordThrow(miss);
        game.recordThrow(miss);
        // P1 at 141: T20 (81) -> T19? Use S1 -> 80 -> S20 -> 60 -> wait: T20(60) -> 81; S1(1) -> 80; D20(40) -> 40
        game.recordThrow(t20()); // 81
        game.recordThrow(s1()); // 80
        game.recordThrow(d20()); // 40
        // P2 misses
        game.recordThrow(miss);
        game.recordThrow(miss);
        game.recordThrow(miss);
        // P1 at 40: hits S20 -> 20, then S19? If hits T20 -> bust back to 40!
        ThrowOutcome bust = game.recordThrow(t20());
        assertTrue(bust.busted());
        assertEquals("BUST!", bust.callout());
        assertEquals(40, game.score(0));
        assertEquals(P2, game.activePlayer());

        // P2 busts on purpose or misses
        game.recordThrow(miss);
        game.recordThrow(miss);
        game.recordThrow(miss);
        // P1 at 40: hits S20 (20), then S20 (0 without double -> bust back to 40!)
        game.recordThrow(s20());
        ThrowOutcome nonDoubleBust = game.recordThrow(s20());
        assertTrue(nonDoubleBust.busted());
        assertEquals(40, game.score(0));

        game.recordThrow(miss);
        game.recordThrow(miss);
        game.recordThrow(miss);
        // P1 hits D20 -> CHECKOUT!
        ThrowOutcome win = game.recordThrow(d20());
        assertTrue(win.won());
        assertTrue(game.isFinished());
        assertEquals(P1, game.winner());
        assertEquals(0, game.score(0));
    }

    @Test
    void threeOhOneSingleOutAllowsSingleZeroAndBustsOnOneWhenDoubleOut() {
        DartRules singleOut = new DartRules(Mode.X01_301, List.of(P1), false);
        assertEquals(301, singleOut.score(0));
        // 301 - 180 = 121 -> 121 - 60 - 60 - 1 = 0 (single S1 valid when doubleOut=false)
        singleOut.recordThrow(t20());
        singleOut.recordThrow(t20());
        singleOut.recordThrow(t20()); // 121
        singleOut.recordThrow(t20()); // 61
        singleOut.recordThrow(t20()); // 1
        ThrowOutcome win = singleOut.recordThrow(s1());
        assertTrue(win.won());
        assertTrue(singleOut.isFinished());

        DartRules doubleOut = new DartRules(Mode.X01_301, List.of(P1), true);
        doubleOut.recordThrow(t20());
        doubleOut.recordThrow(t20());
        doubleOut.recordThrow(t20()); // 121
        doubleOut.recordThrow(t20()); // 61
        ThrowOutcome bustAtOne = doubleOut.recordThrow(t20()); // remaining == 1 -> bust!
        assertTrue(bustAtOne.busted());
        assertEquals(121, doubleOut.score(0));
    }

    @Test
    void countUpCompletesEightRoundsAndHandlesTieBreakAndDraw() {
        DartRules cu = new DartRules(Mode.COUNT_UP, List.of(P1, P2), false);
        HitResult miss = DartboardScoring.score(2.0, 0.0);
        for (int r = 1; r <= 8; r++) {
            cu.recordThrow(r == 1 ? t20() : miss);
            cu.recordThrow(miss);
            cu.recordThrow(miss);
            // P2 scores 60 on round 8 via 20+20+20 -> same total (60) but lower bestRound (60 vs 60) -> draw!
            cu.recordThrow(r == 8 ? s20() : miss);
            cu.recordThrow(r == 8 ? s20() : miss);
            cu.recordThrow(r == 8 ? s20() : miss);
        }
        assertTrue(cu.isFinished());
        assertTrue(cu.isDraw());
        assertNull(cu.winner());

        // Tiebreak by best round: P1 gets 60 in round 1 (T20,miss,miss), P2 gets 20+20+20? Wait both are 60!
        // Make P1 get 60 in 1 round, P2 get 20+20+0 in r1 and 20+0+0 in r2 -> total 60, bestRound 40 -> P1 wins!
        DartRules tb = new DartRules(Mode.COUNT_UP, List.of(P1, P2), false);
        for (int r = 1; r <= 8; r++) {
            tb.recordThrow(r == 1 ? t20() : miss);
            tb.recordThrow(miss);
            tb.recordThrow(miss);
            tb.recordThrow(r <= 2 ? s20() : miss);
            tb.recordThrow(r == 1 ? s20() : miss);
            tb.recordThrow(miss);
        }
        assertTrue(tb.isFinished());
        assertFalse(tb.isDraw());
        assertEquals(P1, tb.winner());
    }

    @Test
    void cricketClosesTargetsScoresAgainstOpenOpponentAndWins() {
        DartRules cricket = new DartRules(Mode.CRICKET, List.of(P1, P2), false);
        // P1 hits T20 (closes 20), then T20 (scores 60 because P2 has 20 open!)
        cricket.recordThrow(t20());
        cricket.recordThrow(t20());
        assertEquals(3, cricket.cricketMarks(0, 0));
        assertEquals(60, cricket.score(0));
        // Close remaining 19, 18, 17, 16, 15, 25
        cricket.recordThrow(new HitResult(Ring.TRIPLE, 19, 3, 57, "T19", "")); // end turn
        // P2 misses
        HitResult miss = DartboardScoring.score(2.0, 0.0);
        cricket.recordThrow(miss);
        cricket.recordThrow(miss);
        cricket.recordThrow(miss);
        // P1 closes 18, 17, 16
        cricket.recordThrow(new HitResult(Ring.TRIPLE, 18, 3, 54, "T18", ""));
        cricket.recordThrow(new HitResult(Ring.TRIPLE, 17, 3, 51, "T17", ""));
        cricket.recordThrow(new HitResult(Ring.TRIPLE, 16, 3, 48, "T16", ""));
        // P2 misses
        cricket.recordThrow(miss);
        cricket.recordThrow(miss);
        cricket.recordThrow(miss);
        // P1 closes 15, then DBULL(2) + BULL(1) -> closes bull and wins!
        cricket.recordThrow(new HitResult(Ring.TRIPLE, 15, 3, 45, "T15", ""));
        cricket.recordThrow(dbull());
        ThrowOutcome win = cricket.recordThrow(bull());
        assertTrue(win.won());
        assertTrue(cricket.isFinished());
        assertEquals(P1, cricket.winner());
    }
}
