package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

final class HunterEvolutionsTest {
    @Test
    void coversAllEightSkills() {
        Set<String> ids =
                HunterEvolutions.all().stream()
                        .map(HunterEvolutions.Evolution::skillId)
                        .collect(Collectors.toSet());
        assertEquals(8, ids.size());
        assertTrue(ids.contains(HunterSkills.RAPID));
        assertTrue(ids.contains(HunterSkills.TRAP));
        assertTrue(ids.contains(HunterSkills.MARK));
        assertTrue(ids.contains(HunterSkills.BACKSTEP));
        assertTrue(ids.contains(HunterSkills.RAIN));
        assertTrue(ids.contains(HunterSkills.NET));
        assertTrue(ids.contains(HunterSkills.BLAST));
        assertTrue(ids.contains(HunterSkills.ULT));
    }

    @Test
    void namesAreStable() {
        assertEquals("連弩", HunterEvolutions.name(HunterSkills.RAPID));
        assertEquals("捕縛罠", HunterEvolutions.name(HunterSkills.TRAP));
        assertEquals("狩猟印", HunterEvolutions.name(HunterSkills.MARK));
        assertEquals("残影", HunterEvolutions.name(HunterSkills.BACKSTEP));
        assertEquals("雷嵐", HunterEvolutions.name(HunterSkills.RAIN));
        assertEquals("縛雷網", HunterEvolutions.name(HunterSkills.NET));
        assertEquals("連環爆矢", HunterEvolutions.name(HunterSkills.BLAST));
        assertEquals("百獣の王", HunterEvolutions.name(HunterSkills.ULT));
        assertNotNull(HunterEvolutions.description(HunterSkills.NET));
        assertNotNull(HunterEvolutions.description(HunterSkills.BLAST));
        assertNotNull(HunterEvolutions.description(HunterSkills.ULT));
        assertTrue(HunterEvolutions.has(HunterSkills.NET));
        assertTrue(HunterEvolutions.has(HunterSkills.BLAST));
        assertTrue(HunterEvolutions.has(HunterSkills.ULT));
    }
}
