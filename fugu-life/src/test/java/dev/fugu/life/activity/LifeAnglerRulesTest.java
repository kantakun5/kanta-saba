package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * B-245b Slice 3: water-only vanilla fishing rule truth table.
 */
class LifeAnglerRulesTest {

    @Test
    void onlyPresentHookInWaterCounts() {
        assertTrue(LifeAnglerRules.isWaterOnlyCatch(true, true, true));
        assertTrue(LifeAnglerRules.isWaterOnlyCatch(true, true, false));
        assertTrue(LifeAnglerRules.isWaterOnlyCatch(true, false, true));
        assertFalse(LifeAnglerRules.isWaterOnlyCatch(true, false, false),
                "air/lava hook without water is excluded");
        assertFalse(LifeAnglerRules.isWaterOnlyCatch(false, true, true),
                "missing hook is excluded even in water");
        assertFalse(LifeAnglerRules.isWaterOnlyCatch(false, true, false));
        assertFalse(LifeAnglerRules.isWaterOnlyCatch(false, false, true));
        assertFalse(LifeAnglerRules.isWaterOnlyCatch(false, false, false));
    }
}
