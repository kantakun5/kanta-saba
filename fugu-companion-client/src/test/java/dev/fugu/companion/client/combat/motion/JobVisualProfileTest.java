package dev.fugu.companion.client.combat.motion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.FirstPersonFeelDelta;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.FirstPersonJobPose;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.OffhandKind;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.OffhandSpringState;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.WeaponPresence;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import java.util.HashSet;
import java.util.List;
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
    void evaluatesDistinctIdleAndCombatRunningStancesWithCounterRotatedHeads() {
        assertNull(JobVisualProfile.evaluateCombatIdleStance("unknown", 1.0f, 0.0f, false, false));
        Set<Vec3f> runRightArms = new HashSet<>();
        Set<Vec3f> runBodies = new HashSet<>();
        for (String job : JobVisualProfile.CANONICAL_JOBS) {
            assertNull(JobVisualProfile.evaluateCombatIdleStance(job, 1.0f, 0.0f, true, false));
            EvaluatedFrame idle = JobVisualProfile.evaluateCombatIdleStance(job, 0.7f, 0.0f, false, false);
            assertNotNull(idle);
            assertTrue(idle.clipHasRootPos());
            assertFiniteFrame(idle);

            EvaluatedFrame running = JobVisualProfile.evaluateCombatIdleStance(job, 0.7f, 0.6f, false, true);
            assertNotNull(running);
            assertFiniteFrame(running);
            assertEquals(Vec3f.ZERO, running.bone("rightLeg").rot());
            assertEquals(Vec3f.ZERO, running.bone("leftLeg").rot());
            runRightArms.add(running.bone("rightArm").rot());
            runBodies.add(running.bone("body").rot());

            // Head counter-rotates opposite to body pitch & yaw so gaze stays forward while running
            BonePose body = running.bone("body");
            BonePose head = running.bone("head");
            if (Math.abs(body.rot().x()) > 3.0f) {
                assertTrue(Math.signum(head.rot().x()) != Math.signum(body.rot().x()), job + " head pitch counter");
            }
            if (Math.abs(body.rot().y()) > 3.0f) {
                assertTrue(Math.signum(head.rot().y()) != Math.signum(body.rot().y()), job + " head yaw counter");
            }
        }
        assertEquals(6, runRightArms.size(), "All 6 jobs should have distinct combat running arm stances");
        assertEquals(6, runBodies.size(), "All 6 jobs should have distinct combat running torso stances");

        // Casters have detached root-space floating off-hand bones in both idle and run
        for (String caster : new String[] {"mage", "priest", "necromancer"}) {
            for (float walk : new float[] {0.0f, 0.6f}) {
                EvaluatedFrame f = JobVisualProfile.evaluateCombatIdleStance(caster, 0.5f, walk, false, false);
                assertNotNull(f);
                BonePose lw = f.bone("leftWeapon");
                assertEquals(MotionTimeline.SPACE_ROOT, lw.space());
                assertTrue(lw.rot().x() <= -80.0f && lw.rot().x() >= -95.0f, caster + " upright xRot");
                assertTrue(lw.pos().x() >= 0.70f && lw.pos().y() >= 1.40f, caster + " forearm clearance");
            }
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

    @Test
    void offhandSpringInertiaIsBoundedConvergesAndResetsOnTeleport() {
        OffhandSpringState state = OffhandSpringState.INITIAL.step(0f, 64f, 0f, 0f, 0.05f, false);
        assertTrue(state.initialized());
        assertEquals(0f, state.lagX(), 1.0e-5f);

        // Rapid forward sprint + turn produces bounded lag
        for (int i = 1; i <= 10; i++) {
            state = state.step(i * 0.45f, 64f, i * 0.35f, i * 18.0f, 0.05f, false);
            double lagMag = Math.hypot(state.lagX(), Math.hypot(state.lagY(), state.lagZ()));
            assertTrue(lagMag <= JobVisualProfile.MAX_OFFHAND_LAG_METERS + 1.0e-4);
            assertTrue(Math.abs(state.yawLagDeg()) <= JobVisualProfile.MAX_OFFHAND_YAW_LAG_DEG + 1.0e-4f);
        }
        double peakLag = Math.hypot(state.lagX(), Math.hypot(state.lagY(), state.lagZ()));
        assertTrue(peakLag > 0.02, "Moving should induce noticeable spring lag");

        // Stopping converges back toward 0
        for (int i = 0; i < 30; i++) {
            state = state.step(state.lastWorldX(), 64f, state.lastWorldZ(), state.lastYawDeg(), 0.05f, false);
        }
        double settledLag = Math.hypot(state.lagX(), Math.hypot(state.lagY(), state.lagZ()));
        assertTrue(settledLag < 0.01, "Spring should converge to rest: " + settledLag);
        assertTrue(Math.abs(state.yawLagDeg()) < 0.2f);

        // Teleport > 6m resets lag cleanly
        state = state.step(state.lastWorldX() + 0.5f, 64f, state.lastWorldZ(), 35f, 0.05f, false);
        state = state.step(state.lastWorldX() + 12.0f, 64f, state.lastWorldZ(), 35f, 0.05f, false);
        assertEquals(0f, state.lagX(), 1.0e-5f);
        assertEquals(0f, state.lagY(), 1.0e-5f);
        assertEquals(0f, state.lagZ(), 1.0e-5f);
        assertEquals(0f, state.yawLagDeg(), 1.0e-5f);

        // reduceMotion zeroes spring lag
        OffhandSpringState rm = state.step(state.lastWorldX() + 1.0f, 64f, state.lastWorldZ(), 90f, 0.05f, true);
        assertEquals(0f, rm.lagX(), 1.0e-5f);
        assertEquals(0f, rm.yawLagDeg(), 1.0e-5f);
    }

    @Test
    void drawBlendDrawBurstAndJobAmbientParticlesWorkAcrossAllJobs() {
        assertEquals(0.0f, JobVisualProfile.drawBlend(0.0f), 1.0e-5f);
        assertEquals(0.0f, JobVisualProfile.drawBlend(-1.0f), 1.0e-5f);
        float mid = JobVisualProfile.drawBlend(JobVisualProfile.DRAW_TRANSITION_SEC * 0.5f);
        assertTrue(mid > 0.5f && mid < 1.0f);
        assertEquals(1.0f, JobVisualProfile.drawBlend(JobVisualProfile.DRAW_TRANSITION_SEC), 1.0e-5f);

        for (String job : JobVisualProfile.CANONICAL_JOBS) {
            List<ParticleSprite> burst =
                    JobVisualProfile.buildDrawBurstParticles(job, 0.15f, 0f, 64f, 0f, 0f, VfxDensity.FULL, false);
            assertFalse(burst.isEmpty(), job + " draw burst");
            assertTrue(burst.size() >= 6 && burst.size() <= 14);
            assertTrue(
                    JobVisualProfile.buildDrawBurstParticles(job, 0.15f, 0f, 64f, 0f, 0f, VfxDensity.LOW, false)
                            .isEmpty());
            assertTrue(
                    JobVisualProfile.buildDrawBurstParticles(job, 0.50f, 0f, 64f, 0f, 0f, VfxDensity.FULL, false)
                            .isEmpty());

            assertTrue(
                    JobVisualProfile.buildJobAmbientParticles(
                                    job, 1.0f, 0f, 64f, 0f, 0f, 0, false, VfxDensity.LOW, false)
                            .isEmpty());
            List<ParticleSprite> baseAura =
                    JobVisualProfile.buildJobAmbientParticles(
                            job, 1.0f, 0f, 64f, 0f, 0f, 0, false, VfxDensity.FULL, false);
            List<ParticleSprite> comboAura =
                    JobVisualProfile.buildJobAmbientParticles(
                            job, 1.0f, 0f, 64f, 0f, 0f, 2, false, VfxDensity.FULL, false);
            List<ParticleSprite> ultAura =
                    JobVisualProfile.buildJobAmbientParticles(
                            job, 1.0f, 0f, 64f, 0f, 0f, 0, true, VfxDensity.FULL, false);
            assertFalse(baseAura.isEmpty(), job + " ambient aura");
            assertTrue(comboAura.size() >= baseAura.size(), job + " combo aura boost");
            assertTrue(ultAura.size() >= baseAura.size(), job + " ult aura boost");
            List<ParticleSprite> cleanAura =
                    JobVisualProfile.buildJobAmbientParticles(
                            job, 1.0f, 0f, 64f, 0f, 0f, 0, false, VfxDensity.CLEAN, false);
            assertFalse(cleanAura.isEmpty(), job + " clean ambient aura");
            for (ParticleSprite p : ultAura) {
                assertFiniteVec(p.worldPos());
                assertTrue(Float.isFinite(p.size()) && p.size() >= 0.11f);
            }
        }
    }

    @Test
    void jobAmbientParticlesUseDistinctNonZeroAtlasTilesAndUpperAssassinBand() {
        Set<Integer> jobAtlases = new HashSet<>();
        for (String job : JobVisualProfile.CANONICAL_JOBS) {
            List<ParticleSprite> aura =
                    JobVisualProfile.buildJobAmbientParticles(
                            job, 1.0f, 0f, 64f, 0f, 0f, 0, false, VfxDensity.FULL, false);
            assertFalse(aura.isEmpty(), job + " aura should not be empty");
            int expectedAtlas = aura.get(0).atlasIndex();
            assertTrue(
                    expectedAtlas > 0 && expectedAtlas < 16,
                    job + " should map to a distinct non-zero atlas tile, got " + expectedAtlas);
            assertTrue(jobAtlases.add(expectedAtlas), "Duplicate ambient atlas index for " + job);
            for (ParticleSprite p : aura) {
                assertEquals(expectedAtlas, p.atlasIndex(), job + " consistent atlas index");
                if ("assassin".equals(job)) {
                    assertTrue(
                            p.worldPos().y() - 64.0f >= 0.75f,
                            "Assassin aura must orbit in upper band >= 0.75, got " + (p.worldPos().y() - 64.0f));
                    assertTrue(p.size() >= 0.23f, "Assassin aura size should be >= 0.23, got " + p.size());
                }
            }
        }
        assertEquals(6, jobAtlases.size());
    }

    @Test
    void firstPersonJobPosesAreDistinctAndCrosshairSafe() {
        assertEquals(FirstPersonJobPose.IDENTITY, JobVisualProfile.firstPersonPose("unknown", 1.0f, false));
        Set<FirstPersonJobPose> poses = new HashSet<>();
        for (String job : JobVisualProfile.CANONICAL_JOBS) {
            FirstPersonJobPose pose = JobVisualProfile.firstPersonPose(job, 0.5f, false);
            poses.add(pose);
            assertTrue(Math.abs(pose.mainTx()) <= 0.12f, job + " mainTx crosshair-safe");
            assertTrue(Math.abs(pose.mainTy()) <= 0.10f, job + " mainTy crosshair-safe");
            assertTrue(pose.swingSharpness() >= 0.95f && pose.swingSharpness() <= 1.25f, job + " swingSharpness");
            if ("warrior".equals(job)) {
                assertEquals(0.0f, pose.offPeekScale(), 1.0e-5f);
            } else {
                assertTrue(pose.offPeekScale() > 0.30f && pose.offPeekScale() <= 0.55f, job + " offPeekScale");
                assertTrue(pose.offPeekTx() <= -0.18f, job + " offPeekTx tucked lower-left");
                assertTrue(pose.offPeekTy() <= -0.15f, job + " offPeekTy tucked lower-left");
            }
            // reduceMotion freezes sway
            FirstPersonJobPose rm1 = JobVisualProfile.firstPersonPose(job, 0.1f, true);
            FirstPersonJobPose rm2 = JobVisualProfile.firstPersonPose(job, 1.9f, true);
            assertEquals(rm1, rm2);
        }
        assertEquals(6, poses.size(), "All 6 jobs should have distinct 1st-person poses");
    }

    private static void assertFiniteFrame(EvaluatedFrame frame) {
        for (BonePose bp : frame.bones().values()) {
            assertFiniteVec(bp.pos());
            assertFiniteVec(bp.rot());
            assertFiniteVec(bp.scale());
        }
    }

    @Test
    void weaponWeightFollowThroughAppliesDampedJobOvershootOnlyInRecovery() {
        MotionTimeline clip =
                new MotionTimeline(
                        1,
                        "warrior_basic_1",
                        "B1",
                        "warrior",
                        60,
                        24,
                        "DIAMOND_SWORD",
                        List.of(0, 24),
                        java.util.Map.of(),
                        List.of(),
                        List.of(),
                        List.of(new HitboxEvent("hb", 6.0, 12.0, "box", Vec3f.ZERO, Vec3f.ONE, 2)),
                        List.of(),
                        List.of(),
                        List.of());
        EvaluatedFrame base = MotionTimelineEvaluator.evaluate(clip, 15.0);

        // Unchanged before recovery, with reduceMotion, or with null/no-hitbox
        assertEquals(base, JobVisualProfile.applyWeaponWeightFollowThrough("warrior", clip, base, 10.0, false));
        assertEquals(base, JobVisualProfile.applyWeaponWeightFollowThrough("warrior", clip, base, 15.0, true));
        assertNull(JobVisualProfile.applyWeaponWeightFollowThrough("warrior", clip, null, 15.0, false));

        // Warrior heavy positive blade dip during recovery
        EvaluatedFrame warriorRec =
                JobVisualProfile.applyWeaponWeightFollowThrough("warrior", clip, base, 15.5, false);
        assertTrue(warriorRec.bone("weapon").rot().x() > 4.0f);
        assertTrue(warriorRec.bone("rightArm").rot().x() > 1.5f);

        // Assassin crisp negative wrist flick settle
        EvaluatedFrame assassinRec =
                JobVisualProfile.applyWeaponWeightFollowThrough("assassin", clip, base, 15.5, false);
        assertTrue(assassinRec.bone("weapon").rot().x() < -2.0f);

        // Mage / Priest / Hunter subtle positive arc/recoil settle
        assertTrue(JobVisualProfile.applyWeaponWeightFollowThrough("mage", clip, base, 15.5, false).bone("weapon").rot().x() > 1.5f);
        assertTrue(JobVisualProfile.applyWeaponWeightFollowThrough("priest", clip, base, 15.5, false).bone("weapon").rot().x() > 1.5f);
        assertTrue(JobVisualProfile.applyWeaponWeightFollowThrough("hunter", clip, base, 15.5, false).bone("weapon").rot().x() > 1.5f);
    }

    @Test
    void firstPersonFeelDeltaIsBoundedJobTunedAndZeroUnderReduceMotion() {
        assertEquals(
                FirstPersonFeelDelta.ZERO,
                JobVisualProfile.computeFirstPersonFeel("warrior", 1.2f, 0.8f, 1.0f, 0.7f, true, 0.045f, true));

        FirstPersonFeelDelta warriorStrafe =
                JobVisualProfile.computeFirstPersonFeel("warrior", 0.0f, 0.0f, 1.0f, 0.0f, false, 0.0f, false);
        FirstPersonFeelDelta mageStrafe =
                JobVisualProfile.computeFirstPersonFeel("mage", 0.0f, 0.0f, 1.0f, 0.0f, false, 0.0f, false);
        assertTrue(Math.abs(warriorStrafe.rzDeg()) <= 2.2f);
        assertTrue(Math.abs(warriorStrafe.rzDeg()) > Math.abs(mageStrafe.rzDeg()));

        FirstPersonFeelDelta landing =
                JobVisualProfile.computeFirstPersonFeel("warrior", 0.0f, 0.0f, 0.0f, 1.0f, false, 0.0f, false);
        assertTrue(landing.ty() < -0.01f && landing.rxDeg() < -1.0f);

        FirstPersonFeelDelta hitstopBite =
                JobVisualProfile.computeFirstPersonFeel("assassin", 0.0f, 0.0f, 0.0f, 0.0f, true, 0.045f, false);
        assertTrue(Math.abs(hitstopBite.tx()) <= 0.0091f && Math.abs(hitstopBite.tx()) > 0.005f);
        assertTrue(Math.abs(hitstopBite.tz()) <= 0.0091f && hitstopBite.tz() < 0.0f);
        assertTrue(Math.abs(hitstopBite.rxDeg()) <= 1.41f && Math.abs(hitstopBite.rxDeg()) > 0.5f);

        FirstPersonFeelDelta extreme =
                JobVisualProfile.computeFirstPersonFeel(
                        "warrior", Float.NaN, 99.0f, -99.0f, 99.0f, true, 99.0f, false);
        assertTrue(Float.isFinite(extreme.tx()) && Float.isFinite(extreme.ty()) && Float.isFinite(extreme.tz()));
        assertTrue(Float.isFinite(extreme.rxDeg()) && Float.isFinite(extreme.ryDeg()) && Float.isFinite(extreme.rzDeg()));
        assertTrue(Math.abs(extreme.rzDeg()) <= 2.2f);
    }

    private static void assertFiniteVec(Vec3f v) {
        assertTrue(Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z()));
    }
}
