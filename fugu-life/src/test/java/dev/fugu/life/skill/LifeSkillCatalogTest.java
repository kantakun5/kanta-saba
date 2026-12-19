package dev.fugu.life.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.life.core.LifeJobId;
import org.junit.jupiter.api.Test;

class LifeSkillCatalogTest {

    @Test
    void catalogHas14SkillsInResolvedIdOrder() {
        assertEquals(14, LifeSkillCatalog.values().length);
        for (LifeSkillCatalog skill : LifeSkillCatalog.values()) {
            assertEquals(LifeSkillCatalog.resolvedSkillId(skill.jobId(), skill.slot()), skill.skillId());
            assertEquals(skill.jobOrdinal() * 2 + skill.skillOrdinal(), skill.skillId());
            assertEquals(skill, LifeSkillCatalog.bySkillId(skill.skillId()));
            assertEquals(skill, LifeSkillCatalog.of(skill.jobId(), skill.slot()));
        }
        assertEquals(LifeJobId.MINER, LifeSkillCatalog.bySkillId(0).jobId());
        assertEquals(2, LifeSkillCatalog.bySkillId(1).slot());
        assertEquals(1, LifeSkillCatalog.bySkillId(1).skillOrdinal());
        assertEquals(LifeJobId.EXPLORER, LifeSkillCatalog.bySkillId(13).jobId());
        assertEquals(2, LifeSkillCatalog.bySkillId(13).slot());
    }

    @Test
    void cooldownsFollowSpecTable() {
        assertEquals(45_000L, LifeSkillCatalog.bySkillId(0).cooldownMs(false));
        assertEquals(10_000L, LifeSkillCatalog.bySkillId(0).cooldownMs(true));
        assertEquals(90_000L, LifeSkillCatalog.bySkillId(1).cooldownMs(false));
        assertEquals(45_000L, LifeSkillCatalog.bySkillId(1).cooldownMs(true));
        assertEquals(120_000L, LifeSkillCatalog.bySkillId(6).cooldownMs(false));
        assertEquals(120_000L, LifeSkillCatalog.bySkillId(8).cooldownMs(false));
        assertEquals(60_000L, LifeSkillCatalog.bySkillId(8).cooldownMs(true));
        assertEquals(500L, LifeSkillCatalog.bySkillId(10).cooldownMs(false));
        assertEquals(90_000L, LifeSkillCatalog.bySkillId(11).cooldownMs(false));
        assertEquals(45_000L, LifeSkillCatalog.bySkillId(11).cooldownMs(true));
        assertEquals(300_000L, LifeSkillCatalog.bySkillId(13).cooldownMs(false));
        assertEquals(180_000L, LifeSkillCatalog.bySkillId(13).cooldownMs(true));
    }

    @Test
    void effectiveCooldownAppliesMasteryReductionOnly() {
        // rank 0 leaves both forms unchanged
        assertEquals(45_000L, LifeSkillCatalog.ORE_SONAR.effectiveCooldownMs(false, 0));
        assertEquals(10_000L, LifeSkillCatalog.ORE_SONAR.effectiveCooldownMs(true, 0));
        // rank 5 = -5%, rank 10 = -10% (floor), normal and evolved independently
        assertEquals(42_750L, LifeSkillCatalog.ORE_SONAR.effectiveCooldownMs(false, 5));
        assertEquals(9_500L, LifeSkillCatalog.ORE_SONAR.effectiveCooldownMs(true, 5));
        assertEquals(40_500L, LifeSkillCatalog.ORE_SONAR.effectiveCooldownMs(false, 10));
        assertEquals(9_000L, LifeSkillCatalog.ORE_SONAR.effectiveCooldownMs(true, 10));
        assertEquals(81_000L, LifeSkillCatalog.VEIN_OVERDRIVE.effectiveCooldownMs(false, 10));
        assertEquals(40_500L, LifeSkillCatalog.VEIN_OVERDRIVE.effectiveCooldownMs(true, 10));
        // floor behaviour on steps the catalog documents (500ms at rank 1 -> 495)
        assertEquals(495L, LifeSkillCatalog.ARCHITECT_WAND.effectiveCooldownMs(false, 1));
        assertThrows(IllegalArgumentException.class,
                () -> LifeSkillCatalog.ORE_SONAR.effectiveCooldownMs(false, -1));
        assertThrows(IllegalArgumentException.class,
                () -> LifeSkillCatalog.ORE_SONAR.effectiveCooldownMs(true, 11));
    }

    @Test
    void slot2UnlocksAtLv25AndEvolutionNeedsLv40Main() {
        assertTrue(LifeSkillCatalog.bySkillId(1).isUnlockedAt(25));
        assertFalse(LifeSkillCatalog.bySkillId(1).isUnlockedAt(24));
        assertTrue(LifeSkillCatalog.bySkillId(0).isUnlockedAt(1));
        assertFalse(LifeSkillCatalog.isEvolved(39, true));
        assertTrue(LifeSkillCatalog.isEvolved(40, true));
        assertFalse(LifeSkillCatalog.isEvolved(40, false));
        assertFalse(LifeSkillCatalog.isEvolved(100, false));
        assertTrue(LifeSkillCatalog.isEvolved(100, true));
    }

    @Test
    void assignmentConsistencyFollowsLockedAndSwappedRules() {
        // Below Lv25 both ordinals must be 0 and slot 2 cannot be expected.
        assertTrue(LifeSkillCatalog.isAssignmentConsistent(24, 1, 0, 0, 0));
        assertFalse(LifeSkillCatalog.isAssignmentConsistent(24, 1, 1, 1, 0));
        assertFalse(LifeSkillCatalog.isAssignmentConsistent(24, 2, 1, 0, 0));
        // At Lv25+ the two ordinals must differ; swaps are valid assignments.
        assertTrue(LifeSkillCatalog.isAssignmentConsistent(25, 1, 0, 0, 1));
        assertTrue(LifeSkillCatalog.isAssignmentConsistent(25, 2, 1, 0, 1));
        assertTrue(LifeSkillCatalog.isAssignmentConsistent(40, 1, 1, 1, 0));
        assertTrue(LifeSkillCatalog.isAssignmentConsistent(40, 2, 0, 1, 0));
        assertFalse(LifeSkillCatalog.isAssignmentConsistent(25, 1, 0, 0, 0));
        assertFalse(LifeSkillCatalog.isAssignmentConsistent(25, 2, 0, 0, 1));
        // Expected id must belong to the requested job/slot assignment.
        assertFalse(LifeSkillCatalog.isAssignmentConsistent(40, 1, 5, 0, 1));
    }

    @Test
    void invalidIdsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> LifeSkillCatalog.bySkillId(14));
        assertThrows(IllegalArgumentException.class, () -> LifeSkillCatalog.bySkillId(-1));
        assertThrows(IllegalArgumentException.class, () -> LifeSkillCatalog.resolvedSkillId(7, 0));
        assertThrows(IllegalArgumentException.class, () -> LifeSkillCatalog.of(LifeJobId.MINER, 3));
    }
}
