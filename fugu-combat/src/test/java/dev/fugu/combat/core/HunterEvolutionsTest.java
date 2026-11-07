package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

final class HunterEvolutionsTest {
    @Test
    void coversOriginalSixSkills() {
        Set<String> ids =
                HunterEvolutions.all().stream()
                        .map(HunterEvolutions.Evolution::skillId)
                        .collect(Collectors.toSet());
        assertEquals(6, ids.size());
        assertTrue(ids.contains(HunterSkills.RAPID));
        assertTrue(ids.contains(HunterSkills.TRAP));
        assertTrue(ids.contains(HunterSkills.MARK));
        assertTrue(ids.contains(HunterSkills.BACKSTEP));
        assertTrue(ids.contains(HunterSkills.RAIN));
        assertTrue(ids.contains(HunterSkills.ULT));
        assertFalse(ids.contains(HunterSkills.NET));
        assertFalse(ids.contains(HunterSkills.BLAST));
    }

    @Test
    void namesAreStable() {
        assertEquals("連弩", HunterEvolutions.name(HunterSkills.RAPID));
        assertEquals("捕縛罠", HunterEvolutions.name(HunterSkills.TRAP));
        assertEquals("狩猟印", HunterEvolutions.name(HunterSkills.MARK));
        assertEquals("残影", HunterEvolutions.name(HunterSkills.BACKSTEP));
        assertEquals("雷嵐", HunterEvolutions.name(HunterSkills.RAIN));
        assertEquals("百獣の王", HunterEvolutions.name(HunterSkills.ULT));
        assertNull(HunterEvolutions.name(HunterSkills.NET));
        assertNotNull(HunterEvolutions.description(HunterSkills.ULT));
        assertTrue(HunterEvolutions.has(HunterSkills.ULT));
    }
}
