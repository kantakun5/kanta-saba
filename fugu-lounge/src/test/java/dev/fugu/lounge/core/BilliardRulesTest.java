package dev.fugu.lounge.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.core.BilliardPhysics.BallState;
import dev.fugu.lounge.core.BilliardPhysics.ShotTelemetry;
import dev.fugu.lounge.core.BilliardRules.Group;
import dev.fugu.lounge.core.BilliardRules.Mode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BilliardRulesTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000102");

    private static BallState ball(int id, boolean pocketed) {
        return new BallState(id, 0, 0, 0, 0, pocketed, 0, 0, 0, 1);
    }

    @Test
    void eightBallAssignsGroupsAndWinsOnCleanEightBall() {
        BilliardRules rules = new BilliardRules(Mode.EIGHT_BALL, List.of(P1, P2));
        // Break pots ball 2 -> table stays OPEN, P1 keeps turn
        rules.evaluateShot(
                new ShotTelemetry(1, true, List.of(2), List.of()),
                List.of(ball(0, false), ball(1, false), ball(8, false), ball(9, false)));
        assertEquals(P1, rules.activePlayer());
        assertEquals(Group.OPEN, rules.groupForPlayer(0));

        // P1 pots solid 1 -> assigns SOLIDS to P1, STRIPES to P2
        rules.evaluateShot(
                new ShotTelemetry(1, true, List.of(1), List.of()),
                List.of(ball(0, false), ball(8, false), ball(9, false)));
        assertEquals(Group.SOLIDS, rules.groupForPlayer(0));
        assertEquals(Group.STRIPES, rules.groupForPlayer(1));
        assertEquals(P1, rules.activePlayer());

        // Solids cleared (only 8 and 9 remain); P1 hits 8 first and pots 8 cleanly -> WIN!
        rules.evaluateShot(
                new ShotTelemetry(8, false, List.of(8), List.of()),
                List.of(ball(0, false), ball(8, true), ball(9, false)));
        assertTrue(rules.isFinished());
        assertEquals(P1, rules.winner());
    }

    @Test
    void eightBallEarlyOrScratchOnEightCausesInstantLoss() {
        BilliardRules early = new BilliardRules(Mode.EIGHT_BALL, List.of(P1, P2));
        early.evaluateShot(new ShotTelemetry(1, true, List.of(), List.of()), List.of(ball(1, false), ball(8, false)));
        // Now P2's turn, pots 8 early while table OPEN
        early.evaluateShot(new ShotTelemetry(8, false, List.of(8), List.of()), List.of(ball(1, false), ball(8, true)));
        assertTrue(early.isFinished());
        assertEquals(P1, early.winner());

        // Scratch on final 8-ball -> loss
        BilliardRules scratch8 = new BilliardRules(Mode.EIGHT_BALL, List.of(P1, P2));
        scratch8.evaluateShot(new ShotTelemetry(1, true, List.of(), List.of()), List.of(ball(1, false), ball(8, false)));
        // P2 assigns SOLIDS with 1 potted (no solids left!) -> next shot P2 shoots 8 + scratches
        scratch8.evaluateShot(new ShotTelemetry(1, true, List.of(1), List.of()), List.of(ball(8, false), ball(9, false)));
        scratch8.evaluateShot(new ShotTelemetry(8, false, List.of(8, 0), List.of()), List.of(ball(8, true), ball(9, false)));
        assertTrue(scratch8.isFinished());
        assertEquals(P1, scratch8.winner());
    }

    @Test
    void eightBallBreakRulesHandleKitchenScratchAndEightRespot() {
        BilliardRules rules = new BilliardRules(Mode.EIGHT_BALL, List.of(P1, P2));
        // Break pots 8 cleanly -> respot 8, keep playing
        rules.evaluateShot(new ShotTelemetry(1, true, List.of(8), List.of()), List.of(ball(1, false), ball(8, true)));
        assertFalse(rules.isFinished());
        assertEquals(List.of(8), rules.ballsToRespot());

        // Break scratch -> kitchen-only ball-in-hand for P2
        BilliardRules brkScratch = new BilliardRules(Mode.EIGHT_BALL, List.of(P1, P2));
        brkScratch.evaluateShot(new ShotTelemetry(1, true, List.of(0), List.of()), List.of(ball(1, false), ball(8, false)));
        assertEquals(P2, brkScratch.activePlayer());
        assertTrue(brkScratch.isBallInHand());
        assertTrue(brkScratch.isKitchenOnly());
    }

    @Test
    void nineBallEnforcesLowestHitComboWinRespotAndThreeFouls() {
        BilliardRules rules = new BilliardRules(Mode.NINE_BALL, List.of(P1, P2));
        // Legal combo: hit 1 (lowest), pot 9 -> P1 wins!
        rules.evaluateShot(
                new ShotTelemetry(1, false, List.of(9), List.of()),
                List.of(ball(1, false), ball(2, false), ball(9, true)));
        assertTrue(rules.isFinished());
        assertEquals(P1, rules.winner());

        // Foul potting 9 -> 9 must respot and P2 gets ball-in-hand
        BilliardRules foul9 = new BilliardRules(Mode.NINE_BALL, List.of(P1, P2));
        foul9.evaluateShot(
                new ShotTelemetry(2, true, List.of(9), List.of()),
                List.of(ball(1, false), ball(2, false), ball(9, true)));
        assertFalse(foul9.isFinished());
        assertEquals(List.of(9), foul9.ballsToRespot());
        assertTrue(foul9.isBallInHand());
        assertEquals(P2, foul9.activePlayer());

        // 3 consecutive fouls by P1 -> loss
        BilliardRules threeFouls = new BilliardRules(Mode.NINE_BALL, List.of(P1, P2));
        List<BallState> rem = List.of(ball(1, false), ball(9, false));
        threeFouls.evaluateShot(new ShotTelemetry(-1, false, List.of(), List.of()), rem); // P1 foul 1
        threeFouls.evaluateShot(new ShotTelemetry(1, true, List.of(), List.of()), rem); // P2 legal
        threeFouls.evaluateShot(new ShotTelemetry(-1, false, List.of(), List.of()), rem); // P1 foul 2
        threeFouls.evaluateShot(new ShotTelemetry(1, true, List.of(), List.of()), rem); // P2 legal
        threeFouls.evaluateShot(new ShotTelemetry(-1, false, List.of(), List.of()), rem); // P1 foul 3 -> loss
        assertTrue(threeFouls.isFinished());
        assertEquals(P2, threeFouls.winner());
    }

    @Test
    void practiceModeNeverFinishesAndRespawnsScratch() {
        BilliardRules practice = new BilliardRules(Mode.PRACTICE, List.of(P1));
        practice.evaluateShot(new ShotTelemetry(1, false, List.of(0), List.of()), List.of(ball(1, false)));
        assertFalse(practice.isFinished());
        assertNull(practice.winner());
        assertTrue(practice.isBallInHand());
        assertEquals(P1, practice.activePlayer());
    }
}
