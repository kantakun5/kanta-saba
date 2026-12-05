package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class HunterSkillsTest {
    @Test
    void hasSevenRegularSkillsAndUlt() {
        assertEquals(8, HunterSkills.all().size());
        assertEquals(7, HunterSkills.regular().size());
        assertEquals(4, HunterSkills.starter().size());
        assertTrue(HunterSkills.byId(HunterSkills.NET).isPresent());
        assertTrue(HunterSkills.byId(HunterSkills.BLAST).isPresent());
        assertTrue(HunterSkills.ult().ultimate());
    }

    @Test
    void newSkillsHaveExpectedCosts() {
        SkillDefinition net = HunterSkills.byId(HunterSkills.NET).orElseThrow();
        SkillDefinition blast = HunterSkills.byId(HunterSkills.BLAST).orElseThrow();
        assertEquals(8, net.soulCost());
        assertEquals(12.0, net.cooldownSeconds());
        assertEquals("自然", net.element());
        assertEquals(12, blast.soulCost());
        assertEquals(10.0, blast.cooldownSeconds());
        assertEquals("火", blast.element());
        assertEquals("火", ElementType.forSkill(HunterSkills.BLAST, false).display());
    }
}
