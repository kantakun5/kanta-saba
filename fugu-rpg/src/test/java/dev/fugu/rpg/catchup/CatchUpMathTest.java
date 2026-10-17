package dev.fugu.rpg.catchup;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CatchUpMathTest {
    @Test
    void graceDaysExpectNothing() {
        assertEquals(0L, CatchUpMath.expectedXp(1, 3, 500));
        assertEquals(0L, CatchUpMath.expectedXp(3, 3, 500));
        assertEquals(500L, CatchUpMath.expectedXp(4, 3, 500));
    }

    @Test
    void day11Expects4000AndDay60Expects28500() {
        assertEquals(4000L, CatchUpMath.expectedXp(11, 3, 500));
        assertEquals(28500L, CatchUpMath.expectedXp(60, 3, 500));
    }

    @Test
    void zeroRateOrHugeRate() {
        assertEquals(0L, CatchUpMath.expectedXp(11, 3, 0));
        assertEquals(Long.MAX_VALUE, CatchUpMath.expectedXp(10, 0, Long.MAX_VALUE / 2));
    }

    @Test
    void progressIsTheLargerNonNegativeLedger() {
        assertEquals(40L, CatchUpMath.progress(10, 40));
        assertEquals(10L, CatchUpMath.progress(10, 4));
        assertEquals(0L, CatchUpMath.progress(-5, -1));
    }

    @Test
    void bonusFadesLinearlyAndStopsAtTheCurve() {
        assertEquals(0.25d, CatchUpMath.bonusFraction(0, 4000, 25), 1e-9);
        assertEquals(0.125d, CatchUpMath.bonusFraction(2000, 4000, 25), 1e-9);
        assertEquals(0d, CatchUpMath.bonusFraction(4000, 4000, 25), 0);
        assertEquals(0d, CatchUpMath.bonusFraction(9000, 4000, 25), 0);
        assertEquals(0d, CatchUpMath.bonusFraction(0, 0, 25), 0);
    }

    @Test
    void percentCapIs25EvenIfAskedForMore() {
        assertEquals(0.25d, CatchUpMath.bonusFraction(0, 4000, 80), 1e-9);
        assertEquals(0.10d, CatchUpMath.bonusFraction(0, 4000, 10), 1e-9);
        assertEquals(0d, CatchUpMath.bonusFraction(0, 4000, 0), 0);
    }

    @Test
    void exactFractionDoesNotRollAndRemainderDoes() {
        assertEquals(1, CatchUpMath.extraCount(4, 0.25d, 0.0d));
        assertEquals(1, CatchUpMath.extraCount(4, 0.25d, 0.99d));
        assertEquals(2, CatchUpMath.extraCount(8, 0.25d, 0.99d));
        assertEquals(2, CatchUpMath.extraCount(5, 0.25d, 0.0d));
        assertEquals(1, CatchUpMath.extraCount(5, 0.25d, 0.25d));
        assertEquals(1, CatchUpMath.extraCount(1, 0.25d, 0.0d));
        assertEquals(0, CatchUpMath.extraCount(1, 0.25d, 0.25d));
        assertEquals(0, CatchUpMath.extraCount(0, 0.25d, 0.0d));
        assertEquals(0, CatchUpMath.extraCount(10, 0d, 0.0d));
        assertEquals(0, CatchUpMath.extraCount(-3, 0.25d, 0.0d));
        assertEquals(0, CatchUpMath.extraCount(10, Double.NaN, 0.0d));
    }

    @Test
    void mobDamageCutIsHalfTheXpBonusAndIgnoresOtherSources() {
        assertEquals(0.125d, CatchUpMath.mobDamageReduction(0.25d), 1e-9);
        assertEquals(0.05d, CatchUpMath.mobDamageReduction(0.10d), 1e-9);
        assertEquals(0d, CatchUpMath.mobDamageReduction(0d), 0);
        assertEquals(0d, CatchUpMath.mobDamageReduction(-0.2d), 0);
        assertEquals(0d, CatchUpMath.mobDamageReduction(Double.NaN), 0);
        assertEquals(0.125d, CatchUpMath.mobDamageReduction(0.40d), 1e-9);

        assertEquals(7d, CatchUpMath.incomingDamage(8d, 0.25d, true), 1e-9);
        assertEquals(95d, CatchUpMath.incomingDamage(100d, 0.10d, true), 1e-9);
        assertEquals(100d, CatchUpMath.incomingDamage(100d, 0d, true), 0);
        assertEquals(8d, CatchUpMath.incomingDamage(8d, 0.25d, false), 0);
        assertEquals(8d, CatchUpMath.reducedMobDamage(8d, 0d), 0);
        assertEquals(0d, CatchUpMath.reducedMobDamage(0d, 0.25d), 0);
        assertEquals(-3d, CatchUpMath.incomingDamage(-3d, 0.25d, true), 0);
        assertEquals(87.5d, CatchUpMath.incomingDamage(100d, 0.40d, true), 1e-9);
    }
}
