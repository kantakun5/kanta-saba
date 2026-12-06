package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** B-131: total (Bridge + vanilla Lv255) Fire/Frost caps. */
final class FireFrostTotalCapTest {
    @Test
    void fireTotalIsCappedButPreExistingLavaFireIsPreserved() {
        // Vanilla Lv255 saved Fire Aspect produced 20,399 ticks on an unlit victim.
        assertEquals(400, CombatEnchantListener.capAttackFireTicks(20_399, 0, 400));
        // Bridge-only values below the cap stay unchanged.
        assertEquals(300, CombatEnchantListener.capAttackFireTicks(300, 0, 400));
        // A lower configured cap still wins.
        assertEquals(250, CombatEnchantListener.capAttackFireTicks(20_399, 0, 250));
        // Pre-existing fire above the cap is not extinguished by the attack cap.
        assertEquals(1_000, CombatEnchantListener.capAttackFireTicks(20_399, 1_000, 400));
        // Negative/zero inputs never produce negative fire.
        assertEquals(0, CombatEnchantListener.capAttackFireTicks(-1, 0, 400));
    }

    @Test
    void frostTotalUsesTheSameBlockCircleAsTheBridge() {
        assertFalse(MovementEnchantListener.isOutsideFrostRadius(0, 0, 8));
        assertFalse(MovementEnchantListener.isOutsideFrostRadius(8, 0, 8));
        assertFalse(MovementEnchantListener.isOutsideFrostRadius(5, 5, 8));
        // Vanilla Lv255 formed ice up to x=25 from the center.
        assertTrue(MovementEnchantListener.isOutsideFrostRadius(25, 0, 8));
        assertTrue(MovementEnchantListener.isOutsideFrostRadius(13, 0, 8));
        assertTrue(MovementEnchantListener.isOutsideFrostRadius(6, 6, 8));
        assertTrue(MovementEnchantListener.isOutsideFrostRadius(0, 9, 8));
        assertTrue(MovementEnchantListener.isOutsideFrostRadius(0, 0, 0));
    }
}
