package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class SkillForgeRulesTest {
    @Test
    void proofsByRarity() {
        assertEquals(1, SkillForgeRules.proofsFor(Rarity.COMMON));
        assertEquals(2, SkillForgeRules.proofsFor(Rarity.RARE));
        assertEquals(3, SkillForgeRules.proofsFor(Rarity.EPIC));
        assertEquals(4, SkillForgeRules.proofsFor(Rarity.LEGENDARY));
    }

    @Test
    void upgradeCostsTotalSeven() {
        int total = 0;
        for (int level = 1; level < SkillForgeRules.MAX_LEVEL; level++) {
            total += SkillForgeRules.upgradeCost(level);
        }
        assertEquals(7, total);
        assertEquals(0, SkillForgeRules.upgradeCost(5));
    }

    @Test
    void evolutionNeedsLevelFiveAndFourProofs() {
        assertFalse(SkillForgeRules.canEvolve(4, false, 99));
        assertFalse(SkillForgeRules.canEvolve(5, true, 99));
        assertFalse(SkillForgeRules.canEvolve(5, false, 3));
        assertTrue(SkillForgeRules.canEvolve(5, false, 4));
    }
}
