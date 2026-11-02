package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class CraftEnchantMathTest {
    @Test
    void sameEnchantAddsRegardlessOfCase() {
        Map<String, Integer> levels = new LinkedHashMap<>();
        CraftEnchantMath.add(levels, "minecraft:efficiency", 2);
        CraftEnchantMath.add(levels, "MINECRAFT:EFFICIENCY", 3);
        assertEquals(5, levels.get("minecraft:efficiency"));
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
        CraftEnchantMath.add(levels, "", 5);
        CraftEnchantMath.add(levels, null, 5);
        CraftEnchantMath.add(levels, "minecraft:sharpness", 0);
        assertEquals(0, levels.size());
    }
}
