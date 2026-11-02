package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class CooldownMathTest {
    @Test
    void effectiveMillisUsesCap() {
        assertEquals(10_000L, CooldownMath.effectiveMillis(10_000L, 0, 60));
        assertEquals(6_300L, CooldownMath.effectiveMillis(10_000L, 37, 60));
        assertEquals(4_000L, CooldownMath.effectiveMillis(10_000L, 90, 60));
    }

    @Test
    void remaining() {
        assertEquals(500L, CooldownMath.remainingMillis(1_500L, 1_000L));
        assertEquals(0L, CooldownMath.remainingMillis(900L, 1_000L));
        assertTrue(CooldownMath.ready(900L, 1_000L));
        assertFalse(CooldownMath.ready(1_500L, 1_000L));
    }

    @Test
    void reducedExpiryNeverGoesBelowNow() {
        assertEquals(5_000L, CooldownMath.reducedExpiry(15_000L, 10_000L, 1_000L));
        assertEquals(1_000L, CooldownMath.reducedExpiry(15_000L, 30_000L, 1_000L));
        assertEquals(15_000L, CooldownMath.reducedExpiry(15_000L, 0L, 1_000L));
    }
}
