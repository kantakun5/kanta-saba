package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    @Test
    void promoteRerollAndUltCraftRules() {
        assertEquals(2, SkillForgeRules.REROLL_COST);
        assertEquals(15, SkillForgeRules.ULT_CRAFT_COST);

        assertEquals(6, SkillForgeRules.promoteCost(Rarity.COMMON));
        assertEquals(12, SkillForgeRules.promoteCost(Rarity.RARE));
        assertEquals(24, SkillForgeRules.promoteCost(Rarity.EPIC));
        assertEquals(0, SkillForgeRules.promoteCost(Rarity.LEGENDARY));

        assertEquals(Rarity.RARE, SkillForgeRules.nextRarity(Rarity.COMMON));
        assertEquals(Rarity.EPIC, SkillForgeRules.nextRarity(Rarity.RARE));
        assertEquals(Rarity.LEGENDARY, SkillForgeRules.nextRarity(Rarity.EPIC));
        assertNull(SkillForgeRules.nextRarity(Rarity.LEGENDARY));

        assertTrue(SkillForgeRules.canPromote(Rarity.COMMON, 6));
        assertFalse(SkillForgeRules.canPromote(Rarity.COMMON, 5));
        assertFalse(SkillForgeRules.canPromote(Rarity.LEGENDARY, 99));

        assertFalse(SkillForgeRules.canReroll(0, 10));
        assertFalse(SkillForgeRules.canReroll(1, 1));
        assertTrue(SkillForgeRules.canReroll(1, 2));

        assertFalse(SkillForgeRules.canCraftUlt(14));
        assertTrue(SkillForgeRules.canCraftUlt(15));
    }
}
