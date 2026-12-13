package dev.fugu.companion.client.combat.motion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.ParticleEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class MotionPoseBlenderTest {
    private static MotionTimeline clip(
            String id,
            int totalFrames,
            List<HitboxEvent> hitboxes,
            Map<String, List<BoneKeyframe>> bones) {
        return new MotionTimeline(
                1,
                id,
                id,
                JobVisualProfile.normalizeJobId(id),
                60,
                totalFrames,
                "DIAMOND_SWORD",
                List.of(0, totalFrames),
                bones,
                List.of(),
                List.of(),
                hitboxes,
                List.of(),
                List.of(),
                List.of());
    }

    @Test
    void wrapsAngleDeltasAlongShortestSignedArcAndHandlesNonFinite() {
        assertEquals(20.0f, MotionPoseBlender.wrapAngleDeltaDeg(170.0f, -170.0f), 1.0e-4f);
        assertEquals(-20.0f, MotionPoseBlender.wrapAngleDeltaDeg(-170.0f, 170.0f), 1.0e-4f);
        assertEquals(0.0f, MotionPoseBlender.wrapAngleDeltaDeg(0.0f, 720.0f), 1.0e-4f);
        assertEquals(-90.0f, MotionPoseBlender.wrapAngleDeltaDeg(45.0f, -45.0f), 1.0e-4f);
        assertEquals(0.0f, MotionPoseBlender.wrapAngleDeltaDeg(Float.NaN, 45.0f), 1.0e-6f);
        assertEquals(0.0f, MotionPoseBlender.wrapAngleDeltaDeg(45.0f, Float.POSITIVE_INFINITY), 1.0e-6f);
    }

    @Test
    void blendsBonePoseWithShortestAngleAndPreservesTargetSpace() {
        BonePose from =
                new BonePose(
                        new Vec3f(0f, 1f, 0f),
                        new Vec3f(170f, -175f, 10f),
                        new Vec3f(1f, 1f, 1f),
                        MotionTimeline.SPACE_HAND);
        BonePose to =
                new BonePose(
                        new Vec3f(2f, 3f, -2f),
                        new Vec3f(-170f, 175f, 30f),
                        new Vec3f(2f, 1f, 3f),
                        MotionTimeline.SPACE_ROOT);

        BonePose mid = MotionPoseBlender.blendBonePose(from, to, 0.5f);
        assertEquals(1.0f, mid.pos().x(), 1.0e-5f);
        assertEquals(2.0f, mid.pos().y(), 1.0e-5f);
        assertEquals(-1.0f, mid.pos().z(), 1.0e-5f);
        assertEquals(180.0f, mid.rot().x(), 1.0e-4f);
        assertEquals(-180.0f, mid.rot().y(), 1.0e-4f);
        assertEquals(20.0f, mid.rot().z(), 1.0e-4f);
        assertEquals(1.5f, mid.scale().x(), 1.0e-5f);
        assertEquals(2.0f, mid.scale().z(), 1.0e-5f);
        assertEquals(MotionTimeline.SPACE_ROOT, mid.space());

        BonePose clampedLow = MotionPoseBlender.blendBonePose(from, to, -0.5f);
        assertEquals(from.pos(), clampedLow.pos());
        assertEquals(MotionTimeline.SPACE_ROOT, clampedLow.space());

        BonePose clampedHigh = MotionPoseBlender.blendBonePose(from, to, 1.5f);
        assertEquals(to, clampedHigh);
    }

    @Test
    void blendsFramesOverUnionBonesAndPreservesToEventsAndUnionFlags() {
        EvaluatedFrame from =
                new EvaluatedFrame(
                        5.0,
                        Map.of(
                                "rightArm",
                                new BonePose(Vec3f.ZERO, new Vec3f(-60f, 0f, 0f)),
                                "extraOldBone",
                                new BonePose(new Vec3f(1f, 0f, 0f), new Vec3f(20f, 0f, 0f))),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of(),
                        true,
                        false);
        TrailEvent trail = new TrailEvent("t1", 0, 5, 0.35f, "#38BDF8", "#E0F7FF", 8, "weapon", 90f);
        ParticleEvent particle = new ParticleEvent("p1", 0, 5, "spark", "weapon", Vec3f.ZERO, 4, 1f, 0.2f, "#FFFFFF", 0f);
        HitboxEvent hitbox = new HitboxEvent("h1", 0, 5, "box", Vec3f.ZERO, Vec3f.ONE, 2);
        CutinEvent cutin = new CutinEvent("c1", 0, 5, "ULT", "", 0.14f, "#FFB830", 1f, "");
        CameraSample cam = new CameraSample(new Vec3f(0.1f, 0f, 0f), 2f, -1f, -3f, 0.2f);
        EvaluatedFrame to =
                new EvaluatedFrame(
                        1.5,
                        Map.of(
                                "rightArm",
                                new BonePose(Vec3f.ZERO, new Vec3f(0f, 0f, 0f)),
                                "leftWeapon",
                                new BonePose(Vec3f.ZERO, new Vec3f(40f, 0f, 0f), Vec3f.ONE, MotionTimeline.SPACE_ROOT)),
                        List.of(trail),
                        List.of(particle),
                        List.of(hitbox),
                        cam,
                        true,
                        List.of(cutin),
                        false,
                        true);

        EvaluatedFrame blended = MotionPoseBlender.blendFrames(from, to, 0.5f);
        assertEquals(1.5, blended.frame(), 1.0e-6);
        assertEquals(-30.0f, blended.bone("rightArm").rot().x(), 1.0e-4f);
        assertEquals(0.5f, blended.bone("extraOldBone").pos().x(), 1.0e-4f);
        assertEquals(10.0f, blended.bone("extraOldBone").rot().x(), 1.0e-4f);
        assertEquals(20.0f, blended.bone("leftWeapon").rot().x(), 1.0e-4f);
        assertEquals(MotionTimeline.SPACE_ROOT, blended.bone("leftWeapon").space());
        assertEquals(List.of(trail), blended.activeTrails());
        assertEquals(List.of(particle), blended.activeParticles());
        assertEquals(List.of(hitbox), blended.activeHitboxes());
        assertEquals(cam, blended.camera());
        assertTrue(blended.hasCameraEffect());
        assertEquals(List.of(cutin), blended.activeCutins());
        assertTrue(blended.clipHasRootPos());
        assertTrue(blended.clipHasLeftWeapon());
    }

    @Test
    void detectsSameJobComboFollowUpsAndComputesEntryStartFrame() {
        assertTrue(MotionPoseBlender.isComboFollowUp("warrior_basic_1", "warrior_basic_2"));
        assertTrue(MotionPoseBlender.isComboFollowUp("warrior_basic_2", "warrior_basic_3"));
        assertTrue(MotionPoseBlender.isComboFollowUp("hunter_basic_2", "hunter_heavy"));
        assertTrue(MotionPoseBlender.isComboFollowUp("hunter_basic_3", "hunter_heavy_combo"));
        assertTrue(MotionPoseBlender.isComboFollowUp("assassin_dash_attack", "assassin_basic_1"));
        assertTrue(MotionPoseBlender.isComboFollowUp("mage_basic_1", "mage_fireball"));

        assertFalse(MotionPoseBlender.isComboFollowUp(null, "warrior_basic_2"));
        assertFalse(MotionPoseBlender.isComboFollowUp("", "warrior_basic_2"));
        assertFalse(MotionPoseBlender.isComboFollowUp("warrior_basic_1", "mage_basic_2"));
        assertFalse(MotionPoseBlender.isComboFollowUp("warrior_basic_1", "warrior_dodge"));
        assertFalse(MotionPoseBlender.isComboFollowUp("warrior_basic_1", "warrior_just_dodge"));
        assertFalse(MotionPoseBlender.isComboFollowUp("warrior_dodge", "warrior_basic_1"));
        assertFalse(MotionPoseBlender.isComboFollowUp("warrior_basic_1", "warrior_guard"));
        assertFalse(MotionPoseBlender.isComboFollowUp("warrior_guard", "warrior_basic_1"));
        assertFalse(MotionPoseBlender.isComboFollowUp("warrior_basic_1", "warrior_basic_1"));

        MotionTimeline comboClip =
                clip(
                        "warrior_basic_2",
                        24,
                        List.of(new HitboxEvent("hb", 6.0, 10.0, "box", Vec3f.ZERO, Vec3f.ONE, 2)),
                        Map.of());
        assertEquals(2.1, MotionPoseBlender.comboEntryStartFrame(comboClip), 1.0e-5);

        MotionTimeline cappedClip =
                clip(
                        "warrior_heavy",
                        30,
                        List.of(new HitboxEvent("hb", 12.0, 16.0, "box", Vec3f.ZERO, Vec3f.ONE, 5)),
                        Map.of());
        assertEquals(2.2, MotionPoseBlender.comboEntryStartFrame(cappedClip), 1.0e-5);

        MotionTimeline fastClip =
                clip(
                        "assassin_basic_2",
                        18,
                        List.of(new HitboxEvent("hb", 2.0, 5.0, "box", Vec3f.ZERO, Vec3f.ONE, 1)),
                        Map.of());
        assertEquals(0.0, MotionPoseBlender.comboEntryStartFrame(fastClip), 1.0e-6);

        MotionTimeline shortClip =
                clip(
                        "assassin_basic_1",
                        10,
                        List.of(new HitboxEvent("hb", 5.0, 8.0, "box", Vec3f.ZERO, Vec3f.ONE, 1)),
                        Map.of());
        assertEquals(0.0, MotionPoseBlender.comboEntryStartFrame(shortClip), 1.0e-6);
    }

    @Test
    void computesDynamicLegBlendWeightForMovingVsPlantingClips() {
        MotionTimeline basic =
                clip(
                        "warrior_basic_1",
                        20,
                        List.of(new HitboxEvent("hb", 5.0, 8.0, "box", Vec3f.ZERO, Vec3f.ONE, 2)),
                        Map.of());
        MotionTimeline heavy =
                clip(
                        "warrior_heavy",
                        28,
                        List.of(new HitboxEvent("hb", 10.0, 14.0, "box", Vec3f.ZERO, Vec3f.ONE, 5)),
                        Map.of());
        MotionTimeline dodge = clip("warrior_dodge", 18, List.of(), Map.of());
        MotionTimeline lunge =
                clip(
                        "assassin_flurry",
                        24,
                        List.of(new HitboxEvent("hb", 6.0, 10.0, "box", Vec3f.ZERO, Vec3f.ONE, 2)),
                        Map.of(
                                "root",
                                List.of(
                                        new BoneKeyframe(0, new Vec3f(0f, 0f, 0.4f), Vec3f.ZERO, Easing.LINEAR),
                                        new BoneKeyframe(12, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))));

        // Standing still preserves full clip blend weight
        assertEquals(0.9f, MotionPoseBlender.computeClipLegBlendWeight(basic, 6.0, 0.9f, 0.05f), 1.0e-5f);

        // Running light attack drops leg weight to 0.18x
        assertEquals(0.18f, MotionPoseBlender.computeClipLegBlendWeight(basic, 6.0, 1.0f, 0.6f), 1.0e-4f);

        // Running heavy attack plants during windup/impact (0.88x) then frees legs in recovery (0.18x)
        assertEquals(0.88f, MotionPoseBlender.computeClipLegBlendWeight(heavy, 10.0, 1.0f, 0.6f), 1.0e-4f);
        assertEquals(0.18f, MotionPoseBlender.computeClipLegBlendWeight(heavy, 20.0, 1.0f, 0.6f), 1.0e-4f);

        // Dodge and root-displaced lunge always plant firmly
        assertEquals(0.88f, MotionPoseBlender.computeClipLegBlendWeight(dodge, 5.0, 1.0f, 0.6f), 1.0e-4f);
        assertEquals(0.88f, MotionPoseBlender.computeClipLegBlendWeight(lunge, 2.0, 1.0f, 0.6f), 1.0e-4f);
        assertEquals(0.18f, MotionPoseBlender.computeClipLegBlendWeight(lunge, 15.0, 1.0f, 0.6f), 1.0e-4f);
    }
}
