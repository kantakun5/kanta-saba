package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class CraftEnchantMathTest {
    @Test
    void sameEnchantTakesMaxInsteadOfAddingRegardlessOfCase() {
        Map<String, Integer> levels = new LinkedHashMap<>();
        CraftEnchantMath.mergeMax(levels, "minecraft:efficiency", 2);
        CraftEnchantMath.mergeMax(levels, "MINECRAFT:EFFICIENCY", 5);
        CraftEnchantMath.mergeMax(levels, "minecraft:efficiency", 3);
        assertEquals(5, levels.get("minecraft:efficiency"));
    }

    @Test
    void combineLevelTakesMaxAndClampsOverflow() {
        assertEquals(10, CraftEnchantMath.combineLevel(4, 10));
        assertEquals(12, CraftEnchantMath.combineLevel(12, 5));
        assertEquals(0, CraftEnchantMath.combineLevel(-3, 0));
        assertEquals(
                CraftEnchantMath.MAX_TRANSFER_LEVEL,
                CraftEnchantMath.combineLevel(Integer.MAX_VALUE, 100));
    }

    @Test
    void vanillaStoreKeeps255AndNeverZero() {
        assertEquals(255, CraftEnchantMath.vanillaStore(300));
        assertEquals(255, CraftEnchantMath.vanillaStore(255));
        assertEquals(1, CraftEnchantMath.vanillaStore(0));
        assertEquals(1, CraftEnchantMath.vanillaStore(-5));
    }

    @Test
    void ignoresBlankKeysAndNonPositiveLevels() {
        Map<String, Integer> levels = new LinkedHashMap<>();
        CraftEnchantMath.mergeMax(levels, "", 5);
        CraftEnchantMath.mergeMax(levels, null, 5);
        CraftEnchantMath.mergeMax(levels, "minecraft:sharpness", 0);
        CraftEnchantMath.mergeMax(levels, "minecraft:sharpness", -2);
        assertEquals(0, levels.size());
    }
}
