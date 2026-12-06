package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** B-131: Sweeping Edge splash damage must not re-enter the sweep cone. */
final class SweepRecursionTest {
    @AfterEach
    void reset() {
        CombatEnchantListener.resetSweepDepth();
    }

    @Test
    void onlyTheFirstGenerationCanSweep() {
        assertTrue(CombatEnchantListener.canApplySweeping(false, 0));
        assertFalse(CombatEnchantListener.canApplySweeping(false, 1));
        assertFalse(CombatEnchantListener.canApplySweeping(false, 2));
        assertFalse(CombatEnchantListener.canApplySweeping(true, 0));
        assertFalse(CombatEnchantListener.canApplySweeping(true, 1));
        assertEquals(1, CombatEnchantListener.MAX_SWEEP_DEPTH);
    }

    @Test
    void depthIsOneDuringTheGuardedCallAndRestoredAfter() {
        assertEquals(0, CombatEnchantListener.sweepDepth());
        int result =
                CombatEnchantListener.guardedSweepDepth(
                        () -> {
                            assertEquals(1, CombatEnchantListener.sweepDepth());
                            assertFalse(
                                    CombatEnchantListener.canApplySweeping(
                                            false, CombatEnchantListener.sweepDepth()));
                            return 7;
                        });
        assertEquals(7, result);
        assertEquals(0, CombatEnchantListener.sweepDepth());
    }

    @Test
    void finallyRestoresDepthWhenTheSweepThrows() {
        assertEquals(0, CombatEnchantListener.sweepDepth());
        assertThrows(
                IllegalStateException.class,
                () ->
                        CombatEnchantListener.guardedSweepDepth(
                                () -> {
                                    assertEquals(1, CombatEnchantListener.sweepDepth());
                                    throw new IllegalStateException("boom");
                                }));
        assertEquals(0, CombatEnchantListener.sweepDepth());
    }

    @Test
    void nestedGuardDoesNotAccumulateDepth() {
        int result =
                CombatEnchantListener.guardedSweepDepth(
                        () ->
                                CombatEnchantListener.guardedSweepDepth(
                                        () -> CombatEnchantListener.sweepDepth()));
        assertEquals(2, result);
        assertEquals(0, CombatEnchantListener.sweepDepth());
    }
}
