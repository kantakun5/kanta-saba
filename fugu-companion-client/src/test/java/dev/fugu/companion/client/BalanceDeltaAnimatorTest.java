package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BalanceDeltaAnimatorTest {
    @Test
    void formatsSignedDelta() {
        assertEquals("+1,234.56", BalanceDeltaAnimator.formatDelta(123456L, 2));
        assertEquals("-45.00", BalanceDeltaAnimator.formatDelta(-4500L, 2));
    }

    @Test
    void mergesSameSignWithinWindow() {
        BalanceDeltaAnimator animator = new BalanceDeltaAnimator();
        animator.onDelta(100L, 2, 1_000L);
        animator.onDelta(50L, 2, 1_050L);
        animator.tick(1_200L, 2);
        var lines = animator.visibleLines(1_200L);
        assertEquals(1, lines.size());
        assertEquals("+1.50", lines.get(0).text());
        assertTrue(lines.get(0).positive());
    }

    @Test
    void floatRisesAndFades() {
        assertTrue(BalanceDeltaAnimator.floatOffsetY(0f, false) > BalanceDeltaAnimator.floatOffsetY(0.5f, false));
        assertTrue(BalanceDeltaAnimator.floatAlpha(0.5f, false) < BalanceDeltaAnimator.floatAlpha(0.1f, false));
        assertEquals(255, BalanceDeltaAnimator.floatAlpha(0f, false));
    }

    @Test
    void reduceMotionLimitsDrift() {
        assertTrue(
                Math.abs(BalanceDeltaAnimator.floatOffsetY(1f, true))
                        < Math.abs(BalanceDeltaAnimator.floatOffsetY(1f, false)));
    }

    @Test
    void jackpotThresholdIsTenThousandMajor() {
        assertEquals(1_000_000L, BalanceDeltaAnimator.jackpotThresholdMinor(2));
        assertFalse(BalanceDeltaAnimator.isJackpotDelta(999_999L, 2));
        assertTrue(BalanceDeltaAnimator.isJackpotDelta(1_000_000L, 2));
        assertFalse(BalanceDeltaAnimator.isJackpotDelta(-1_000_000L, 2));
    }

    @Test
    void jackpotStaysRainbowForTwentySeconds() {
        BalanceDeltaAnimator animator = new BalanceDeltaAnimator();
        animator.onDelta(1_000_000L, 2, 1_000L);
        animator.tick(1_200L, 2);
        var lines = animator.visibleLines(1_200L);
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).rainbow());
        assertEquals("+10,000.00", lines.get(0).text());
        assertEquals(1, animator.visibleLines(1_000L + 19_000L).size());
        assertTrue(animator.visibleLines(1_000L + 21_000L).isEmpty());
        assertEquals(255, BalanceDeltaAnimator.floatAlpha(0.5f, false, true));
        assertTrue(BalanceDeltaAnimator.floatAlpha(0.95f, false, true) < 200);
    }

    @Test
    void rainbowCyclesDistinctColors() {
        int a = BalanceDeltaAnimator.rainbowRgb(0L);
        int b = BalanceDeltaAnimator.rainbowRgb(900L);
        assertTrue(a != b);
        assertEquals(0, a & 0xFF000000);
    }
}
