package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

final class SkillItemTest {
    @Test
    void evolvedDefaultsFalseAndFiveArgConstructorStillWorks() {
        SkillItem base =
                new SkillItem(HunterSkills.RAPID, 1, Rarity.RARE, 1, Map.of());
        assertFalse(base.evolved());
        SkillItem evolved =
                new SkillItem(HunterSkills.RAPID, 5, Rarity.RARE, 1, Map.of(), true);
        assertTrue(evolved.evolved());
        assertEquals(5, evolved.level());
    }

    @Test
    void levelIsClamped() {
        assertEquals(
                5,
                new SkillItem(HunterSkills.RAPID, 99, Rarity.COMMON, 0, Map.of()).level());
        assertEquals(
                1,
                new SkillItem(HunterSkills.RAPID, -5, Rarity.COMMON, 0, Map.of()).level());
    }
}
