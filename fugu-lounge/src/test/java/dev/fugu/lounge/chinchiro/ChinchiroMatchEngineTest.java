package dev.fugu.lounge.chinchiro;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.lounge.chinchiro.ChinchiroMatchEngine.DuelOutcome;
import dev.fugu.lounge.chinchiro.ChinchiroMatchEngine.TurnResult;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChinchiroMatchEngineTest {

    @Test
    void rollTurnStopsEarlyOnValidRankAndCapsAtThreeOnMenashi() {
        Random seeded = new Random(20261210L);
        int multiRollCount = 0;
        for (int i = 0; i < 300; i++) {
            TurnResult res = ChinchiroMatchEngine.rollTurn(seeded);
            assertTrue(res.rolls().size() >= 1 && res.rolls().size() <= ChinchiroMatchEngine.MAX_ROLLS_PER_TURN);
            for (int r = 0; r < res.rolls().size() - 1; r++) {
                assertEquals(ChinchiroRank.MENASHI, res.rolls().get(r).rank());
            }
            if (res.rolls().size() > 1) {
                multiRollCount++;
            }
        }
        assertTrue(multiRollCount > 10, "Expected some multi-roll turns on MENASHI");
    }

    @Test
    void resolveDuelComputesExactPayoutAndTieRefund() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        long baseStakeMinor = 100_000L; // 1,000 coins

        DuelOutcome pinWin = ChinchiroMatchEngine.resolveDuel(
                a, ChinchiroHand.evaluate(1, 1, 1, false),
                b, ChinchiroHand.evaluate(6, 6, 6, false),
                baseStakeMinor);
        assertFalse(pinWin.tie());
        assertEquals(a, pinWin.winner());
        assertEquals(b, pinWin.loser());
        assertEquals(5, pinWin.multiplier());
        assertEquals(500_000L, pinWin.payoutMinor());

        DuelOutcome hifumiLoss = ChinchiroMatchEngine.resolveDuel(
                a, ChinchiroHand.evaluate(1, 2, 3, false),
                b, ChinchiroHand.evaluate(2, 4, 6, false), // MENASHI beats HIFUMI for 2x
                baseStakeMinor);
        assertFalse(hifumiLoss.tie());
        assertEquals(b, hifumiLoss.winner());
        assertEquals(2, hifumiLoss.multiplier());
        assertEquals(200_000L, hifumiLoss.payoutMinor());

        DuelOutcome tie = ChinchiroMatchEngine.resolveDuel(
                a, ChinchiroHand.evaluate(2, 2, 5, false),
                b, ChinchiroHand.evaluate(3, 5, 3, false),
                baseStakeMinor);
        assertTrue(tie.tie());
        assertNull(tie.winner());
        assertEquals(0, tie.multiplier());
        assertEquals(0L, tie.payoutMinor());
    }
}
