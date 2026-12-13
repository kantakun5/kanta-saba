package dev.fugu.companion.client.combat.motion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.JobVisualProfile.OffhandKind;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.WeaponPresence;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class JobVisualProfileTest {
    @Test
    void normalizesJobIdsAndClipPrefixesAcrossAllSixJobs() {
        assertEquals("warrior", JobVisualProfile.normalizeJobId("warrior"));
        assertEquals("warrior", JobVisualProfile.normalizeJobId("WARRIOR"));
        assertEquals("assassin", JobVisualProfile.normalizeJobId("assassin_flurry"));
        assertEquals("necromancer", JobVisualProfile.normalizeJobId("necromancer_ult"));
        assertEquals("hunter", JobVisualProfile.normalizeJobId("hunter-rapid"));
        assertEquals("mage", JobVisualProfile.normalizeJobId(" mage:fireball "));
        assertEquals("priest", JobVisualProfile.normalizeJobId("priest_sanctum"));
        assertEquals("", JobVisualProfile.normalizeJobId(null));
        assertEquals("", JobVisualProfile.normalizeJobId(""));
        assertEquals("", JobVisualProfile.normalizeJobId("blacksmith"));
    }

    @Test
    void mapsDistinctOffhandKindsAndVisibilityRulesForAllSixJobs() {
        assertEquals(OffhandKind.GUARD_BUCKLER, JobVisualProfile.offhandKind("warrior"));
        assertEquals(OffhandKind.TWIN_BLADE, JobVisualProfile.offhandKind("assassin"));
        assertEquals(OffhandKind.QUIVER_ARROW, JobVisualProfile.offhandKind("hunter"));
        assertEquals(OffhandKind.ARCANE_GRIMOIRE, JobVisualProfile.offhandKind("mage"));
        assertEquals(OffhandKind.HOLY_RELIC, JobVisualProfile.offhandKind("priest"));
        assertEquals(OffhandKind.SOUL_LANTERN, JobVisualProfile.offhandKind("necromancer"));
        assertEquals(OffhandKind.NONE, JobVisualProfile.offhandKind("unknown"));

        // Warrior buckler only appears when leftWeapon bone is active (e.g. warrior_guard)
        assertFalse(JobVisualProfile.shouldShowVirtualOffhand("warrior", false, true));
        assertFalse(JobVisualProfile.shouldShowVirtualOffhand("warrior", false, false));
        assertTrue(JobVisualProfile.shouldShowVirtualOffhand("warrior", true, false));

        // Other 5 jobs show in both combat idle and active combat clips
        for (String job : JobVisualProfile.CANONICAL_JOBS) {
            if ("warrior".equals(job)) {
                continue;
            }
            assertTrue(JobVisualProfile.shouldShowVirtualOffhand(job, false, true), job + " idle");
            assertTrue(JobVisualProfile.shouldShowVirtualOffhand(job, false, false), job + " active");
            assertTrue(JobVisualProfile.shouldShowVirtualOffhand(job, true, false), job + " leftBone");
        }

        assertFalse(JobVisualProfile.shouldShowVirtualOffhand("unknown", true, true));
    }

    @Test
    void weaponPresenceValuesAreFiniteAndDistinct() {
        Set<WeaponPresence> mainSet = new HashSet<>();
        for (String job : JobVisualProfile.CANONICAL_JOBS) {
            WeaponPresence main = JobVisualProfile.mainHandPresence(job);
            WeaponPresence off = JobVisualProfile.offHandPresence(job);
            assertTrue(main.scaleX() > 0.5f && main.scaleY() > 0.5f && main.scaleZ() > 0.5f);
            assertTrue(off.scaleX() > 0.5f && off.scaleY() > 0.5f && off.scaleZ() > 0.5f);
            mainSet.add(main);
        }
        assertEquals(6, mainSet.size());
        assertEquals(WeaponPresence.IDENTITY, JobVisualProfile.mainHandPresence("unknown"));
        assertEquals(WeaponPresence.IDENTITY, JobVisualProfile.offHandPresence("unknown"));
    }

    @Test
    void evaluatesDistinctFiniteIdleStancesForAllSixJobsAndHandlesEdgeStates() {
        assertNull(JobVisualProfile.evaluateCombatIdleStance("unknown", 1.0f, 0.0f, false, false));
        for (String job : JobVisualProfile.CANONICAL_JOBS) {
            assertNull(JobVisualProfile.evaluateCombatIdleStance(job, 1.0f, 0.0f, true, false));
            EvaluatedFrame idle = JobVisualProfile.evaluateCombatIdleStance(job, 0.7f, 0.0f, false, false);
            assertNotNull(idle);
            assertTrue(idle.clipHasRootPos());
            assertFiniteFrame(idle);
        }

        // Casters have detached root-space floating off-hand bones in idle, upright and cleared
        for (String caster : new String[] {"mage", "priest", "necromancer"}) {
            EvaluatedFrame f = JobVisualProfile.evaluateCombatIdleStance(caster, 0.5f, 0.0f, false, false);
            assertNotNull(f);
            BonePose lw = f.bone("leftWeapon");
            assertEquals(MotionTimeline.SPACE_ROOT, lw.space());
            assertTrue(lw.rot().x() <= -80.0f && lw.rot().x() >= -95.0f, caster + " upright xRot");
            assertTrue(lw.pos().x() >= 0.70f && lw.pos().y() >= 1.40f, caster + " forearm clearance");
        }

        // Walking attenuates legs & root.pos cleanly while preserving upper-body weapon-ready pose
        EvaluatedFrame standWarrior =
                JobVisualProfile.evaluateCombatIdleStance("warrior", 0.5f, 0.0f, false, true);
        EvaluatedFrame walkWarrior =
                JobVisualProfile.evaluateCombatIdleStance("warrior", 0.5f, 0.6f, false, true);
        assertNotNull(standWarrior);
        assertNotNull(walkWarrior);
        assertEquals(0.0f, walkWarrior.bone("root").pos().y(), 1.0e-5f);
        assertEquals(Vec3f.ZERO, walkWarrior.bone("rightLeg").rot());
        assertEquals(Vec3f.ZERO, walkWarrior.bone("leftLeg").rot());
        assertEquals(Vec3f.ZERO, walkWarrior.bone("rightShin").rot());
        assertEquals(Vec3f.ZERO, walkWarrior.bone("leftShin").rot());
        assertNotEquals(Vec3f.ZERO, walkWarrior.bone("rightArm").rot());
        assertTrue(Math.abs(standWarrior.bone("rightLeg").rot().x()) > 1.0f);

        assertEquals(1.0f, JobVisualProfile.standFactor(0.0f), 1.0e-5f);
        assertEquals(0.5f, JobVisualProfile.standFactor(0.2f), 1.0e-5f);
        assertEquals(0.0f, JobVisualProfile.standFactor(0.4f), 1.0e-5f);
        assertEquals(0.0f, JobVisualProfile.standFactor(1.0f), 1.0e-5f);
        assertEquals(1.0f, JobVisualProfile.standFactor(Float.NaN), 1.0e-5f);

        // reduceMotion freezes breathing oscillation
        EvaluatedFrame rmA = JobVisualProfile.evaluateCombatIdleStance("mage", 0.2f, 0.0f, false, true);
        EvaluatedFrame rmB = JobVisualProfile.evaluateCombatIdleStance("mage", 1.4f, 0.0f, false, true);
        assertNotNull(rmA);
        assertNotNull(rmB);
        assertEquals(rmA.bone("leftWeapon"), rmB.bone("leftWeapon"));
        assertEquals(rmA.bone("rightArm"), rmB.bone("rightArm"));
    }

    private static void assertFiniteFrame(EvaluatedFrame frame) {
        for (BonePose bp : frame.bones().values()) {
            assertFiniteVec(bp.pos());
            assertFiniteVec(bp.rot());
            assertFiniteVec(bp.scale());
        }
    }

    private static void assertFiniteVec(Vec3f v) {
        assertTrue(Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z()));
    }
}
