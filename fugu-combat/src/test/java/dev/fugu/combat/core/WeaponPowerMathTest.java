package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class WeaponPowerMathTest {
    @Test
    void baseMaterialsAndFloor() {
        assertEquals(9.0, WeaponPowerMath.compute("CROSSBOW", 0, 0, 0, 0, 0), 0.0001);
        assertEquals(9.0, WeaponPowerMath.compute("NETHERITE_SWORD", 0, 0, 0, 0, 0), 0.0001);
        assertEquals(8.5, WeaponPowerMath.compute("BOW", 0, 0, 0, 0, 0), 0.0001);
        assertEquals(8.0, WeaponPowerMath.compute("DIAMOND_SWORD", 0, 0, 0, 0, 0), 0.0001);
        assertEquals(6.0, WeaponPowerMath.compute("WOODEN_SWORD", 0, 0, 0, 0, 0), 0.0001);
        assertEquals(6.0, WeaponPowerMath.compute("PAPER", 0, 0, 0, 0, 0), 0.0001);
        assertEquals(6.0, WeaponPowerMath.compute(null, 0, 0, 0, 0, 0), 0.0001);
    }

    @Test
    void enchantmentsAndCraftingAffixScaleUpToSoftCap() {
        double plainCrossbow = WeaponPowerMath.compute("CROSSBOW", 0, 0, 0, 0, 0);
        double piercingCrossbow = WeaponPowerMath.compute("CROSSBOW", 0, 0, 4, 0, 0);
        double craftedCrossbow = WeaponPowerMath.compute("CROSSBOW", 0, 0, 4, 0, 50);
        assertTrue(piercingCrossbow > plainCrossbow);
        assertTrue(craftedCrossbow > piercingCrossbow);
        assertTrue(craftedCrossbow <= WeaponPowerMath.MAX_POWER);

        double extreme = WeaponPowerMath.compute("NETHERITE_AXE", 30, 20, 20, 20, 500);
        assertTrue(extreme > 25.0);
        assertTrue(extreme <= WeaponPowerMath.MAX_POWER);
    }

    @Test
    void parsesCraftingAffixBodySafely() {
        assertEquals(18, WeaponPowerMath.parseCraftingAttackPercent("durability=10,attack=18"));
        assertEquals(0, WeaponPowerMath.parseCraftingAttackPercent("durability=20"));
        assertEquals(0, WeaponPowerMath.parseCraftingAttackPercent("attack=-5"));
        assertEquals(0, WeaponPowerMath.parseCraftingAttackPercent("attack=bad"));
        assertEquals(0, WeaponPowerMath.parseCraftingAttackPercent(null));
        assertTrue(WeaponPowerMath.isWeaponMaterial("DIAMOND_SWORD"));
        assertTrue(WeaponPowerMath.isWeaponMaterial("CROSSBOW"));
        assertFalse(WeaponPowerMath.isWeaponMaterial("PAPER"));
    }
}
