package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CameraEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.MotionTimelineJson;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.AfterimageGhost;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.TrailQuad;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.FirstPersonDelta;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.RootTransform;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.WeaponTransform;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class MotionEngineV2Test {
    @Test
    void exposesAllThirteenCanonicalBonesAndPopulatesDefaultsInEvaluator() {
        List<String> expected =
                List.of(
                        "root",
                        "head",
                        "body",
                        "rightArm",
                        "rightForearm",
                        "leftArm",
                        "leftForearm",
                        "rightLeg",
                        "rightShin",
                        "leftLeg",
                        "leftShin",
                        "weapon",
                        "leftWeapon");
        assertEquals(13, MotionTimeline.BONE_NAMES.size());
        assertEquals(expected, MotionTimeline.BONE_NAMES);
        assertEquals("hand", MotionTimeline.SPACE_HAND);
        assertEquals("root", MotionTimeline.SPACE_ROOT);

        MotionTimeline minimal =
                new MotionTimeline(
                        1,
                        "v2_thirteen_bones",
                        "Thirteen Bones",
                        "warrior",
                        60,
                        20,
                        "GREATSWORD",
                        List.of(0, 20),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        EvaluatedFrame ef = MotionTimelineEvaluator.evaluate(minimal, 10.0);
        for (String bone : expected) {
            assertTrue(ef.bones().containsKey(bone), "Missing evaluated bone: " + bone);
            BonePose pose = ef.bone(bone);
            assertEquals(Vec3f.ZERO, pose.pos(), bone);
            assertEquals(Vec3f.ZERO, pose.rot(), bone);
            assertEquals(Vec3f.ONE, pose.scale(), bone);
            assertEquals(MotionTimeline.SPACE_HAND, pose.space(), bone);
        }
    }

    @Test
    void evaluatesAllSevenNewCombatEasingsAndParsesCamelAndSnakeCase() {
        assertEquals(17, Easing.values().length);

        List<Easing> newEasings =
                List.of(
                        Easing.EASE_IN_CUBIC,
                        Easing.EASE_IN_QUART,
                        Easing.EASE_OUT_QUART,
                        Easing.EASE_IN_BACK,
                        Easing.EASE_IN_OUT_EXPO,
                        Easing.EASE_OUT_ELASTIC,
                        Easing.SNAP_OUT);
        for (Easing e : newEasings) {
            assertEquals(0.0, e.apply(0.0), 1e-6, e.name() + " at 0");
            assertEquals(1.0, e.apply(1.0), 1e-6, e.name() + " at 1");
            assertEquals(0.0, e.apply(-0.5), 1e-6, e.name() + " clamp < 0");
            assertEquals(1.0, e.apply(1.5), 1e-6, e.name() + " clamp > 1");
            assertEquals(0.0, e.apply(Double.NaN), 1e-6, e.name() + " NaN");
            assertTrue(Double.isFinite(e.apply(0.5)), e.name() + " finite at 0.5");
        }

        assertEquals(0.125, Easing.EASE_IN_CUBIC.apply(0.5), 1e-6);
        assertEquals(0.0625, Easing.EASE_IN_QUART.apply(0.5), 1e-6);
        assertEquals(0.9375, Easing.EASE_OUT_QUART.apply(0.5), 1e-6);
        assertTrue(Easing.EASE_IN_BACK.apply(0.3) < 0.0, "easeInBack must undershoot < 0");
        assertEquals(0.5, Easing.EASE_IN_OUT_EXPO.apply(0.5), 1e-6);
        assertTrue(Easing.EASE_IN_OUT_EXPO.apply(0.25) < 0.05);
        assertTrue(Easing.EASE_IN_OUT_EXPO.apply(0.75) > 0.95);
        assertTrue(Easing.EASE_OUT_ELASTIC.apply(0.2) > 1.0, "easeOutElastic must overshoot > 1");
        assertEquals(1.0 - Math.pow(0.5, 5.0), Easing.SNAP_OUT.apply(0.5), 1e-6);

        assertEquals(Easing.EASE_IN_CUBIC, Easing.fromString("easeInCubic"));
        assertEquals(Easing.EASE_IN_CUBIC, Easing.fromString("ease_in_cubic"));
        assertEquals(Easing.EASE_IN_QUART, Easing.fromString("easeInQuart"));
        assertEquals(Easing.EASE_IN_QUART, Easing.fromString("ease_in_quart"));
        assertEquals(Easing.EASE_OUT_QUART, Easing.fromString("easeOutQuart"));
        assertEquals(Easing.EASE_OUT_QUART, Easing.fromString("ease_out_quart"));
        assertEquals(Easing.EASE_IN_BACK, Easing.fromString("easeInBack"));
        assertEquals(Easing.EASE_IN_BACK, Easing.fromString("ease_in_back"));
        assertEquals(Easing.EASE_IN_OUT_EXPO, Easing.fromString("easeInOutExpo"));
        assertEquals(Easing.EASE_IN_OUT_EXPO, Easing.fromString("ease_in_out_expo"));
        assertEquals(Easing.EASE_OUT_ELASTIC, Easing.fromString("easeOutElastic"));
        assertEquals(Easing.EASE_OUT_ELASTIC, Easing.fromString("ease_out_elastic"));
        assertEquals(Easing.SNAP_OUT, Easing.fromString("snapOut"));
        assertEquals(Easing.SNAP_OUT, Easing.fromString("snap_out"));
    }

    @Test
    void roundTripsV2JsonFieldsAndOmitsDefaultsAndClampsCameraRollAndBoneScale() {
        // Backward-compatible 4-arg BoneKeyframe & 9-arg CameraEvent
        BoneKeyframe legacyKf = new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(10f, 0f, 0f), Easing.LINEAR);
        assertEquals(Vec3f.ONE, legacyKf.scale());
        assertEquals(MotionTimeline.SPACE_HAND, legacyKf.space());

        CameraEvent legacyCam =
                new CameraEvent(
                        "cam_legacy", 0, 10, Vec3f.ZERO, 5f, -3f, -6f, 0.2f, Easing.EASE_OUT_QUAD);
        assertEquals(0f, legacyCam.rollDelta(), 1e-6f);

        // Clamping checks
        BoneKeyframe clampedKf =
                new BoneKeyframe(
                        5,
                        Vec3f.ZERO,
                        Vec3f.ZERO,
                        Easing.SNAP_OUT,
                        new Vec3f(0.01f, 9.5f, 1.5f),
                        "  ROOT ");
        assertEquals(new Vec3f(0.1f, 4.0f, 1.5f), clampedKf.scale());
        assertEquals(MotionTimeline.SPACE_ROOT, clampedKf.space());

        BoneKeyframe nullScaleKf =
                new BoneKeyframe(5, Vec3f.ZERO, Vec3f.ZERO, Easing.EASE_IN_BACK, null, "invalid");
        assertEquals(Vec3f.ONE, nullScaleKf.scale());
        assertEquals(MotionTimeline.SPACE_HAND, nullScaleKf.space());

        CameraEvent clampedRollHi =
                new CameraEvent("c_hi", 0, 10, Vec3f.ZERO, 0f, 0f, 0f, 0f, Easing.LINEAR, 90f);
        CameraEvent clampedRollLo =
                new CameraEvent("c_lo", 0, 10, Vec3f.ZERO, 0f, 0f, 0f, 0f, Easing.LINEAR, -120f);
        assertEquals(45f, clampedRollHi.rollDelta(), 1e-6f);
        assertEquals(-45f, clampedRollLo.rollDelta(), 1e-6f);

        // Cutin cameraMode trimming
        for (String mode :
                List.of("", "dramatic_front", "low_hero", "orbit_slash", "overhead_drop", "side_dash")) {
            CutinEvent ce = new CutinEvent("cut", 0, 10, "T", "S", 0.14f, "#FFB830", 0.4f, "  " + mode + "  ");
            assertEquals(mode, ce.cameraMode());
        }

        // Serialization omits defaults
        MotionTimeline defaultOnly =
                new MotionTimeline(
                        1,
                        "v2_defaults",
                        "Defaults",
                        "warrior",
                        60,
                        20,
                        "SWORD",
                        List.of(0, 10),
                        Map.of("weapon", List.of(legacyKf)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(legacyCam),
                        List.of(),
                        List.of());
        String defaultJson = MotionTimelineJson.toJson(defaultOnly);
        assertFalse(defaultJson.contains("\"scale\""));
        assertFalse(defaultJson.contains("\"space\""));
        assertFalse(defaultJson.contains("\"rollDelta\""));
        assertEquals(defaultOnly, MotionTimelineJson.parse(defaultJson));

        // Full V2 roundtrip with all 7 new easings, scale, space="root", rollDelta, cameraMode
        MotionTimeline v2Clip =
                new MotionTimeline(
                        1,
                        "v2_full_roundtrip",
                        "V2 Roundtrip",
                        "assassin",
                        60,
                        60,
                        "DAGGER",
                        List.of(0, 10, 20, 30, 40, 50, 60),
                        Map.of(
                                "root",
                                List.of(
                                        new BoneKeyframe(
                                                0,
                                                Vec3f.ZERO,
                                                Vec3f.ZERO,
                                                Easing.EASE_IN_CUBIC,
                                                new Vec3f(1.1f, 0.8f, 1.1f),
                                                MotionTimeline.SPACE_HAND),
                                        new BoneKeyframe(
                                                20,
                                                new Vec3f(0f, 2.4f, 1.2f),
                                                new Vec3f(360f, 0f, 0f),
                                                Easing.EASE_OUT_QUART,
                                                Vec3f.ONE,
                                                MotionTimeline.SPACE_HAND)),
                                "weapon",
                                List.of(
                                        new BoneKeyframe(
                                                0,
                                                new Vec3f(0f, 1.1f, 0.5f),
                                                new Vec3f(0f, 0f, 0f),
                                                Easing.EASE_IN_BACK,
                                                new Vec3f(1.0f, 1.0f, 2.2f),
                                                MotionTimeline.SPACE_ROOT),
                                        new BoneKeyframe(
                                                15,
                                                new Vec3f(1.5f, 1.3f, 2.0f),
                                                new Vec3f(0f, 180f, 0f),
                                                Easing.EASE_IN_QUART,
                                                new Vec3f(1.2f, 1.2f, 2.5f),
                                                MotionTimeline.SPACE_ROOT),
                                        new BoneKeyframe(
                                                30,
                                                Vec3f.ZERO,
                                                Vec3f.ZERO,
                                                Easing.EASE_IN_OUT_EXPO,
                                                Vec3f.ONE,
                                                MotionTimeline.SPACE_HAND)),
                                "rightForearm",
                                List.of(
                                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(-45f, 0f, 0f), Easing.EASE_OUT_ELASTIC),
                                        new BoneKeyframe(30, Vec3f.ZERO, new Vec3f(-90f, 0f, 0f), Easing.SNAP_OUT))),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(
                                new CameraEvent(
                                        "dutch",
                                        5,
                                        25,
                                        new Vec3f(0.4f, 0.2f, -0.5f),
                                        12f,
                                        -5f,
                                        -8f,
                                        0.35f,
                                        Easing.SNAP_OUT,
                                        -18.5f)),
                        List.of(
                                new CutinEvent(
                                        "ult",
                                        0,
                                        20,
                                        "AERO SLASH",
                                        "V2",
                                        0.16f,
                                        "#C084FC",
                                        0.35f,
                                        "orbit_slash")),
                        List.of());
        String v2Json = MotionTimelineJson.toJson(v2Clip);
        assertTrue(v2Json.contains("\"scale\": [1, 1, 2.2]"));
        assertTrue(v2Json.contains("\"space\": \"root\""));
        assertTrue(v2Json.contains("\"rollDelta\": -18.5"));
        assertTrue(v2Json.contains("\"ease\": \"snapOut\""));
        assertTrue(v2Json.contains("\"ease\": \"easeOutElastic\""));
        assertEquals(v2Clip, MotionTimelineJson.parse(v2Json));
    }

    @Test
    void evaluatesBoneScaleSpaceAndCameraRollAccumulationAndClamping() {
        MotionTimeline clip =
                new MotionTimeline(
                        1,
                        "v2_eval_test",
                        "Eval",
                        "hunter",
                        60,
                        30,
                        "BOW",
                        List.of(0, 10, 20),
                        Map.of(
                                "weapon",
                                List.of(
                                        new BoneKeyframe(
                                                0,
                                                Vec3f.ZERO,
                                                Vec3f.ZERO,
                                                Easing.LINEAR,
                                                new Vec3f(1f, 1f, 1f),
                                                MotionTimeline.SPACE_ROOT),
                                        new BoneKeyframe(
                                                10,
                                                new Vec3f(0f, 1f, 2f),
                                                new Vec3f(0f, 90f, 0f),
                                                Easing.LINEAR,
                                                new Vec3f(1f, 1f, 3f),
                                                MotionTimeline.SPACE_HAND))),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(
                                new CameraEvent("r1", 0, 20, Vec3f.ZERO, 0f, 0f, 0f, 0f, Easing.LINEAR, 30f),
                                new CameraEvent("r2", 0, 20, Vec3f.ZERO, 0f, 0f, 0f, 0f, Easing.LINEAR, 30f)),
                        List.of(),
                        List.of());

        // At frame 5 (u = 0.5): scale lerps to (1,1,2), space stays k0.space ("root")
        BonePose mid = MotionTimelineEvaluator.evaluate(clip, 5.0).bone("weapon");
        assertEquals(new Vec3f(1f, 1f, 2f), mid.scale());
        assertEquals(MotionTimeline.SPACE_ROOT, mid.space());

        // At frame 10 (u = 1.0): scale = (1,1,3), space switches to k1.space ("hand")
        BonePose end = MotionTimelineEvaluator.evaluate(clip, 10.0).bone("weapon");
        assertEquals(new Vec3f(1f, 1f, 3f), end.scale());
        assertEquals(MotionTimeline.SPACE_HAND, end.space());

        // Camera roll accumulates 30*0.8 + 30*0.8 = 48 -> clamped to 45 at frame 16 (u=0.8)
        CameraSample camPeak = MotionTimelineEvaluator.evaluate(clip, 16.0).camera();
        assertEquals(45f, camPeak.rollDelta(), 1e-4f);

        // At frame 5 (u=0.25): 30*0.25 + 30*0.25 = 15
        CameraSample camMid = MotionTimelineEvaluator.evaluate(clip, 5.0).camera();
        assertEquals(15f, camMid.rollDelta(), 1e-4f);

        // Legacy 5-arg CameraSample constructor defaults rollDelta to 0
        CameraSample legacySample = new CameraSample(Vec3f.ZERO, 1f, 2f, 3f, 0.5f);
        assertEquals(0f, legacySample.rollDelta(), 1e-6f);
    }

    @Test
    void mapsRootTransformSomersault32BlockJumpV1FallbackAndWeaponTransformAndFirstPerson() {
        assertEquals(3.2f, RigPoseMapper.MAX_ROOT_WORLD_OFFSET, 1e-6f);
        assertEquals(0.90f, RigPoseMapper.ROOT_ROTATION_PIVOT_Y, 1e-6f);
        assertEquals(0.55f, RigPoseMapper.MIN_ROOT_SCALE, 1e-6f);
        assertEquals(1.85f, RigPoseMapper.MAX_ROOT_SCALE, 1e-6f);
        assertEquals(0.25f, RigPoseMapper.MIN_WEAPON_SCALE, 1e-6f);
        assertEquals(3.0f, RigPoseMapper.MAX_WEAPON_SCALE, 1e-6f);

        // 1. Somersault 360/720 deg + 3.2-block aerial jump + scale clamp
        EvaluatedFrame aerialFrame =
                new EvaluatedFrame(
                        10.0,
                        Map.of(
                                "root",
                                new BonePose(
                                        new Vec3f(0.5f, 3.0f, 4.5f),
                                        new Vec3f(360f, 720f, -180f),
                                        new Vec3f(0.3f, 2.5f, 1.4f),
                                        MotionTimeline.SPACE_HAND),
                                "body",
                                new BonePose(new Vec3f(9f, 9f, 9f), Vec3f.ZERO)),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        // yaw = 90 deg -> wx = -lz = -4.5 -> clamped to -3.2; wy = 3.0; wz = lx = 0.5
        RootTransform normalRoot = RigPoseMapper.toRootTransform(aerialFrame, 90f, 1.0f, false);
        assertEquals(-3.2f, normalRoot.wx(), 1e-4f);
        assertEquals(3.0f, normalRoot.wy(), 1e-4f);
        assertEquals(0.5f, normalRoot.wz(), 1e-4f);
        assertEquals(360f, normalRoot.rxDeg(), 1e-4f);
        assertEquals(720f, normalRoot.ryDeg(), 1e-4f);
        assertEquals(-180f, normalRoot.rzDeg(), 1e-4f);
        assertEquals(RigPoseMapper.MIN_ROOT_SCALE, normalRoot.sx(), 1e-5f);
        assertEquals(RigPoseMapper.MAX_ROOT_SCALE, normalRoot.sy(), 1e-5f);
        assertEquals(1.4f, normalRoot.sz(), 1e-5f);

        // Under reduceMotion: trans * 0.6, rot * 0.5, scale lerped by 0.5
        RootTransform reducedRoot = RigPoseMapper.toRootTransform(aerialFrame, 0f, 1.0f, true);
        assertEquals(0.5f * 0.6f, reducedRoot.wx(), 1e-4f);
        assertEquals(3.0f * 0.6f, reducedRoot.wy(), 1e-4f);
        assertEquals(4.5f * 0.6f, reducedRoot.wz(), 1e-4f);
        assertEquals(180f, reducedRoot.rxDeg(), 1e-4f);
        assertEquals(360f, reducedRoot.ryDeg(), 1e-4f);
        assertEquals(-90f, reducedRoot.rzDeg(), 1e-4f);
        assertEquals(1.0f + (0.3f - 1.0f) * 0.5f, reducedRoot.sx(), 1e-4f);
        assertEquals(1.0f + (2.5f - 1.0f) * 0.5f, reducedRoot.sy(), 1e-4f);
        assertEquals(1.0f + (1.4f - 1.0f) * 0.5f, reducedRoot.sz(), 1e-4f);

        // 2. V1 fallback to body.pos when root.pos is zero
        EvaluatedFrame v1FallbackFrame =
                new EvaluatedFrame(
                        5.0,
                        Map.of(
                                "root",
                                BonePose.ZERO,
                                "body",
                                new BonePose(new Vec3f(0.2f, 0.4f, 1.5f), Vec3f.ZERO)),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        RootTransform fallbackRoot = RigPoseMapper.toRootTransform(v1FallbackFrame, 0f, 1.0f, false);
        assertEquals(0.2f, fallbackRoot.wx(), 1e-5f);
        assertEquals(0.4f, fallbackRoot.wy(), 1e-5f);
        assertEquals(1.5f, fallbackRoot.wz(), 1e-5f);
        assertEquals(1.0f, fallbackRoot.sx(), 1e-5f);
        assertEquals(RootTransform.IDENTITY, RigPoseMapper.toRootTransform(aerialFrame, 0f, 0f, false));

        // 3. WeaponTransform: rootSpace + smear scale clamping normal vs reduceMotion
        BonePose detachedSmear =
                new BonePose(
                        new Vec3f(0.4f, 1.2f, 2.0f),
                        new Vec3f(15f, 180f, -30f),
                        new Vec3f(0.15f, 1.5f, 3.8f),
                        MotionTimeline.SPACE_ROOT);
        WeaponTransform wtNormal = RigPoseMapper.toWeaponTransform(detachedSmear, 1.0f, false);
        assertTrue(wtNormal.rootSpace());
        assertEquals(0.4f, wtNormal.tx(), 1e-5f);
        assertEquals(1.2f, wtNormal.ty(), 1e-5f);
        assertEquals(2.0f, wtNormal.tz(), 1e-5f);
        assertEquals(180f, wtNormal.ryDeg(), 1e-5f);
        assertEquals(RigPoseMapper.MIN_WEAPON_SCALE, wtNormal.sx(), 1e-5f);
        assertEquals(1.5f, wtNormal.sy(), 1e-5f);
        assertEquals(RigPoseMapper.MAX_WEAPON_SCALE, wtNormal.sz(), 1e-5f);

        WeaponTransform wtReduced = RigPoseMapper.toWeaponTransform(detachedSmear, 1.0f, true);
        assertTrue(wtReduced.rootSpace());
        assertEquals(0.65f, wtReduced.sx(), 1e-5f);
        assertEquals(1.5f, wtReduced.sy(), 1e-5f);
        assertEquals(1.8f, wtReduced.sz(), 1e-5f);
        assertEquals(WeaponTransform.IDENTITY, RigPoseMapper.toWeaponTransform(detachedSmear, 0f, false));

        // 4. First-person delta: main-hand rightForearm (0.35 rot weight) + off-hand leftWeapon
        EvaluatedFrame fpForearmOnly =
                new EvaluatedFrame(
                        5.0,
                        Map.of("rightForearm", new BonePose(Vec3f.ZERO, new Vec3f(-40f, 20f, -10f))),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        FirstPersonDelta fpMainForearm = RigPoseMapper.toFirstPersonDelta(fpForearmOnly, 1.0f, true, false);
        assertEquals(-40f * 0.35f, fpMainForearm.rxDeg(), 1e-4f);
        assertEquals(-20f * 0.35f, fpMainForearm.ryDeg(), 1e-4f);
        assertEquals(10f * 0.35f, fpMainForearm.rzDeg(), 1e-4f);

        EvaluatedFrame fpDualWield =
                new EvaluatedFrame(
                        5.0,
                        Map.of(
                                "leftArm",
                                new BonePose(new Vec3f(0.1f, 0.05f, 0f), new Vec3f(-20f, 10f, 0f)),
                                "leftForearm",
                                new BonePose(Vec3f.ZERO, new Vec3f(-30f, 0f, 0f)),
                                "leftWeapon",
                                new BonePose(new Vec3f(0.05f, 0.1f, -0.05f), new Vec3f(-25f, 15f, 10f))),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        EvaluatedFrame fpShieldStable =
                new EvaluatedFrame(
                        5.0,
                        Map.of(
                                "leftArm",
                                new BonePose(new Vec3f(0.1f, 0.05f, 0f), new Vec3f(-20f, 10f, 0f))),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        FirstPersonDelta offDual = RigPoseMapper.toFirstPersonDelta(fpDualWield, 1.0f, false, false);
        FirstPersonDelta offShield = RigPoseMapper.toFirstPersonDelta(fpShieldStable, 1.0f, false, false);
        assertNotEquals(offShield, offDual);
        assertTrue(Math.abs(offDual.rxDeg()) > Math.abs(offShield.rxDeg()));

        // Left-handed 1st-person mirroring cleanly negates tx/ryDeg/rzDeg while keeping ty/tz/rxDeg
        FirstPersonDelta rightHandMain = RigPoseMapper.toFirstPersonDelta(fpForearmOnly, 1.0f, true, false, false);
        FirstPersonDelta leftHandMain = RigPoseMapper.toFirstPersonDelta(fpForearmOnly, 1.0f, true, false, true);
        assertEquals(fpMainForearm, rightHandMain);
        assertEquals(-rightHandMain.tx(), leftHandMain.tx(), 1e-5f);
        assertEquals(rightHandMain.ty(), leftHandMain.ty(), 1e-5f);
        assertEquals(rightHandMain.tz(), leftHandMain.tz(), 1e-5f);
        assertEquals(rightHandMain.rxDeg(), leftHandMain.rxDeg(), 1e-5f);
        assertEquals(-rightHandMain.ryDeg(), leftHandMain.ryDeg(), 1e-5f);
        assertEquals(-rightHandMain.rzDeg(), leftHandMain.rzDeg(), 1e-5f);

        // 5. Clip-wide hasAnyRootPos disables V1 body.pos fallback even when frame 0 has root.pos == 0
        MotionTimeline v2ClipWithZeroStartRoot =
                new MotionTimeline(
                        1,
                        "v2_clip_root_wide",
                        "V2RootWide",
                        "warrior",
                        60,
                        20,
                        "SWORD",
                        List.of(0, 10),
                        Map.of(
                                "root",
                                List.of(
                                        new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR),
                                        new BoneKeyframe(10, new Vec3f(0f, 1.0f, 0f), Vec3f.ZERO, Easing.LINEAR)),
                                "body",
                                List.of(
                                        new BoneKeyframe(0, new Vec3f(0.3f, -0.2f, 0.5f), Vec3f.ZERO, Easing.LINEAR))),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        assertTrue(v2ClipWithZeroStartRoot.hasAnyRootPos());
        EvaluatedFrame f0V2 = MotionTimelineEvaluator.evaluate(v2ClipWithZeroStartRoot, 0.0);
        assertTrue(f0V2.hasAnyRootPos());
        RootTransform rtAtF0 = RigPoseMapper.toRootTransform(f0V2, 0f, 1.0f, false);
        assertEquals(0f, rtAtF0.wx(), 1e-5f);
        assertEquals(0f, rtAtF0.wy(), 1e-5f);
        assertEquals(0f, rtAtF0.wz(), 1e-5f);
    }

    @Test
    void resolvesV2FkAnchorsDetachedWeaponAndPlungeDashAttackAfterimages() {
        // 1. Neutral 13-bone identity anchor coordinates (1:1 parity with viewer3d.js)
        EvaluatedFrame neutral =
                new EvaluatedFrame(
                        0.0, Map.of(), List.of(), List.of(), List.of(), CameraSample.ZERO, false, List.of());
        assertVec3(new Vec3f(0f, 1.10f, 0f), PixelVfxMath.resolveLocalAnchor(neutral, "body"), 1e-4f);
        assertVec3(new Vec3f(0f, 1.10f, 0f), PixelVfxMath.resolveLocalAnchor(neutral, "chest"), 1e-4f);
        assertVec3(new Vec3f(0f, 1.10f, 0f), PixelVfxMath.resolveLocalAnchor(neutral, "torso"), 1e-4f);
        assertVec3(new Vec3f(0f, 1.70f, 0f), PixelVfxMath.resolveLocalAnchor(neutral, "head"), 1e-4f);
        assertVec3(new Vec3f(-0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "hand"), 1e-4f);
        assertVec3(new Vec3f(-0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "right_hand"), 1e-4f);
        assertVec3(new Vec3f(-0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "rightForearm"), 1e-4f);
        assertVec3(new Vec3f(0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "left_hand"), 1e-4f);
        assertVec3(new Vec3f(0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "leftHand"), 1e-4f);
        assertVec3(new Vec3f(0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "leftForearm"), 1e-4f);
        assertVec3(new Vec3f(-0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "weapon"), 1e-4f);
        assertVec3(new Vec3f(0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "leftWeapon"), 1e-4f);
        assertVec3(new Vec3f(0.375f, 0.8125f, 0.08f), PixelVfxMath.resolveLocalAnchor(neutral, "left_weapon"), 1e-4f);
        assertVec3(new Vec3f(-0.125f, 0.0f, 0.0f), PixelVfxMath.resolveLocalAnchor(neutral, "right_foot"), 1e-4f);
        assertVec3(new Vec3f(-0.125f, 0.0f, 0.0f), PixelVfxMath.resolveLocalAnchor(neutral, "rightFoot"), 1e-4f);
        assertVec3(new Vec3f(-0.125f, 0.0f, 0.0f), PixelVfxMath.resolveLocalAnchor(neutral, "rightShin"), 1e-4f);
        assertVec3(new Vec3f(0.125f, 0.0f, 0.0f), PixelVfxMath.resolveLocalAnchor(neutral, "left_foot"), 1e-4f);
        assertVec3(new Vec3f(0.125f, 0.0f, 0.0f), PixelVfxMath.resolveLocalAnchor(neutral, "leftFoot"), 1e-4f);
        assertVec3(new Vec3f(0.125f, 0.0f, 0.0f), PixelVfxMath.resolveLocalAnchor(neutral, "leftShin"), 1e-4f);
        assertVec3(new Vec3f(-0.125f, 0.375f, 0.0f), PixelVfxMath.resolveLocalAnchor(neutral, "rightLeg"), 1e-4f);
        assertVec3(new Vec3f(0.125f, 0.375f, 0.0f), PixelVfxMath.resolveLocalAnchor(neutral, "leftLeg"), 1e-4f);
        assertVec3(new Vec3f(0f, 0.08f, 0f), PixelVfxMath.resolveLocalAnchor(neutral, "feet"), 1e-4f);
        assertVec3(new Vec3f(0f, 0.90f, 0f), PixelVfxMath.resolveLocalAnchor(neutral, "root"), 1e-4f);

        // 2. Root 180-deg X somersault rotates cleanly around ROOT_ROTATION_PIVOT_Y = 0.90
        EvaluatedFrame invertedRoot =
                new EvaluatedFrame(
                        5.0,
                        Map.of("root", new BonePose(Vec3f.ZERO, new Vec3f(180f, 0f, 0f))),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        // head (0, 1.70, 0) flipped around y=0.90 -> (0, 0.10, 0); right_foot (-0.125, 0, 0) -> (-0.125, 1.80, 0)
        assertVec3(new Vec3f(0f, 0.10f, 0f), PixelVfxMath.resolveLocalAnchor(invertedRoot, "head"), 1e-4f);
        assertVec3(new Vec3f(-0.125f, 1.80f, 0f), PixelVfxMath.resolveLocalAnchor(invertedRoot, "right_foot"), 1e-4f);

        // 3. Split-limb elbow & knee FK (matching viewer3d.js: shoulder Y=0.625, elbow Y=-0.25, wrist Y=-0.3125)
        EvaluatedFrame bentLimbs =
                new EvaluatedFrame(
                        5.0,
                        Map.of(
                                "rightForearm", new BonePose(Vec3f.ZERO, new Vec3f(-90f, 0f, 0f)),
                                "rightLeg", new BonePose(Vec3f.ZERO, new Vec3f(-90f, 0f, 0f)),
                                "rightShin", new BonePose(Vec3f.ZERO, new Vec3f(90f, 0f, 0f))),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        // Forearm bent -90 deg X at elbow (-0.375, 1.125, 0): wrist (0, -0.3125, 0.08) -> (0, 0.08, 0.3125)
        assertVec3(new Vec3f(-0.375f, 1.205f, 0.3125f), PixelVfxMath.resolveLocalAnchor(bentLimbs, "hand"), 1e-4f);
        // Thigh raised -90 deg forward + knee bent +90 deg back -> foot hangs straight below knee at (-0.125, 0.375, 0.375)
        assertVec3(new Vec3f(-0.125f, 0.375f, 0.375f), PixelVfxMath.resolveLocalAnchor(bentLimbs, "right_foot"), 1e-4f);

        // 4. Weapon space="root" follows effectiveRootPos ONLY (bypasses root.rot/root.scale & arm/body rotations)
        EvaluatedFrame detachedWeaponFrame =
                new EvaluatedFrame(
                        5.0,
                        Map.of(
                                "root",
                                new BonePose(
                                        new Vec3f(0.5f, 1.0f, -0.5f),
                                        new Vec3f(180f, 90f, 45f),
                                        new Vec3f(1.5f, 0.7f, 1.5f),
                                        MotionTimeline.SPACE_HAND),
                                "body", new BonePose(Vec3f.ZERO, new Vec3f(45f, 60f, 30f)),
                                "rightArm", new BonePose(Vec3f.ZERO, new Vec3f(-120f, 40f, 20f)),
                                "rightForearm", new BonePose(Vec3f.ZERO, new Vec3f(-85f, 0f, 0f)),
                                "weapon",
                                new BonePose(
                                        new Vec3f(1.2f, 1.4f, 2.5f),
                                        new Vec3f(0f, 90f, 0f),
                                        Vec3f.ONE,
                                        MotionTimeline.SPACE_ROOT)),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        assertVec3(
                new Vec3f(1.7f, 2.4f, 2.0f),
                PixelVfxMath.resolveLocalAnchor(detachedWeaponFrame, "weapon"),
                1e-4f);

        EvaluatedFrame smearedHandWeapon =
                new EvaluatedFrame(
                        5.0,
                        Map.of(
                                "weapon",
                                new BonePose(
                                        Vec3f.ZERO,
                                        Vec3f.ZERO,
                                        new Vec3f(1f, 1f, 2.0f),
                                        MotionTimeline.SPACE_HAND)),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        Vec3f smearedAnchor = PixelVfxMath.resolveLocalAnchor(smearedHandWeapon, "weapon");
        assertEquals(0.08f + 0.45f, smearedAnchor.z(), 1e-4f);

        // Detached weapon trail ribbon builds finite quads along root-space trajectory
        MotionTimeline orbitBladeClip =
                new MotionTimeline(
                        1,
                        "v2_orbit_blade",
                        "Orbit Blade",
                        "assassin",
                        60,
                        20,
                        "DAGGER",
                        List.of(0, 12),
                        Map.of(
                                "leftWeapon",
                                List.of(
                                        new BoneKeyframe(
                                                0,
                                                new Vec3f(-1.2f, 1.2f, 0.5f),
                                                new Vec3f(0f, 0f, 0f),
                                                Easing.LINEAR,
                                                new Vec3f(1f, 1f, 1.5f),
                                                MotionTimeline.SPACE_ROOT),
                                        new BoneKeyframe(
                                                12,
                                                new Vec3f(1.2f, 1.2f, 1.8f),
                                                new Vec3f(0f, 180f, 0f),
                                                Easing.LINEAR,
                                                new Vec3f(1f, 1f, 1.5f),
                                                MotionTimeline.SPACE_ROOT))),
                        List.of(
                                new TrailEvent(
                                        "lw_orb", 0, 16, 0.45f, "#A855F7", "#F3E8FF", 8, "leftWeapon", 120f, Float.NaN, 0f, "ribbon", 1.2f)),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        List<TrailQuad> orbitQuads = PixelVfxMath.buildTrailQuads(orbitBladeClip, 10.0, 0f, 64f, 0f, 0f, false);
        assertFalse(orbitQuads.isEmpty());

        // 5. Afterimages enabled for *_dash_attack & *_plunge + stabilizeAfterimagePose dampens root/forearm/shin
        MotionTimeline dashAttack =
                new MotionTimeline(
                        1,
                        "warrior_dash_attack",
                        "Dash Attack",
                        "warrior",
                        60,
                        24,
                        "GREATSWORD",
                        List.of(0, 12),
                        Map.of(
                                "root", List.of(new BoneKeyframe(0, new Vec3f(0f, 0.5f, 2f), new Vec3f(360f, 0f, 0f), Easing.LINEAR)),
                                "rightForearm", List.of(new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(-60f, 0f, 0f), Easing.LINEAR)),
                                "leftShin", List.of(new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(80f, 0f, 0f), Easing.LINEAR))),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        MotionTimeline plunge =
                new MotionTimeline(
                        1,
                        "assassin_plunge",
                        "Plunge",
                        "assassin",
                        60,
                        24,
                        "DAGGER",
                        List.of(0, 12),
                        Map.of(
                                "root", List.of(new BoneKeyframe(0, new Vec3f(0f, 2.5f, 0f), new Vec3f(180f, 0f, 0f), Easing.LINEAR)),
                                "leftForearm", List.of(new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(-40f, 0f, 0f), Easing.LINEAR)),
                                "rightShin", List.of(new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(60f, 0f, 0f), Easing.LINEAR))),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());
        assertTrue(PixelVfxMath.supportsAfterimage(dashAttack));
        assertTrue(PixelVfxMath.supportsAfterimage(plunge));

        List<AfterimageGhost> dashGhosts = PixelVfxMath.buildAfterimages(dashAttack, 12.0, 0f, false);
        assertEquals(3, dashGhosts.size());
        assertTrue(dashGhosts.get(0).offsetZ() < 0f);
        BonePose dashGhostRoot = dashGhosts.get(0).pose().bone("root");
        assertVec3(new Vec3f(0f, 0.5f * 0.55f, 2f * 0.55f), dashGhostRoot.pos(), 1e-4f);
        assertEquals(360f * 0.85f, dashGhostRoot.rot().x(), 1e-4f);
        assertEquals(-60f * 0.75f, dashGhosts.get(0).pose().bone("rightForearm").rot().x(), 1e-4f);
        assertEquals(80f * 0.75f, dashGhosts.get(0).pose().bone("leftShin").rot().x(), 1e-4f);

        List<AfterimageGhost> plungeGhosts = PixelVfxMath.buildAfterimages(plunge, 12.0, 0f, false);
        assertEquals(3, plungeGhosts.size());
        assertTrue(plungeGhosts.get(0).offsetY() > 0f, "Plunge ghosts trail upward along dive trajectory");
        assertTrue(plungeGhosts.get(2).offsetY() > plungeGhosts.get(0).offsetY());
        assertEquals(180f * 0.85f, plungeGhosts.get(0).pose().bone("root").rot().x(), 1e-4f);
        assertEquals(-40f * 0.75f, plungeGhosts.get(0).pose().bone("leftForearm").rot().x(), 1e-4f);
        assertEquals(60f * 0.75f, plungeGhosts.get(0).pose().bone("rightShin").rot().x(), 1e-4f);
    }

    @Test
    void handlesNanInfinityAndNullSafelyAcrossAllV2Apis() {
        BoneKeyframe nanKf =
                new BoneKeyframe(
                        Double.NaN,
                        new Vec3f(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY),
                        new Vec3f(Float.NaN, 0f, 0f),
                        null,
                        new Vec3f(Float.NaN, Float.POSITIVE_INFINITY, -5f),
                        null);
        assertEquals(0.0, nanKf.frame(), 1e-6);
        assertEquals(Vec3f.ZERO, nanKf.pos());
        assertEquals(Easing.LINEAR, nanKf.ease());
        assertEquals(MotionTimeline.SPACE_HAND, nanKf.space());
        assertTrue(nanKf.scale().x() >= 0.1f && nanKf.scale().x() <= 4.0f);

        CameraEvent nanCam =
                new CameraEvent(
                        null,
                        Double.NaN,
                        Double.POSITIVE_INFINITY,
                        null,
                        Float.NaN,
                        Float.POSITIVE_INFINITY,
                        Float.NEGATIVE_INFINITY,
                        Float.NaN,
                        null,
                        Float.NaN);
        assertEquals(0f, nanCam.rollDelta(), 1e-6f);
        assertEquals(0f, nanCam.shake(), 1e-6f);

        CameraSample nanSample =
                new CameraSample(null, Float.NaN, Float.POSITIVE_INFINITY, Float.NaN, Float.NEGATIVE_INFINITY, Float.NaN);
        assertEquals(CameraSample.ZERO, nanSample);

        assertEquals(RootTransform.IDENTITY, RigPoseMapper.toRootTransform(null, Float.NaN, Float.NaN, false));
        assertEquals(WeaponTransform.IDENTITY, RigPoseMapper.toWeaponTransform(null, Float.NaN, false));
        assertEquals(FirstPersonDelta.ZERO, RigPoseMapper.toFirstPersonDelta(null, Float.NaN, true, false));

        Vec3f nullAnchor = PixelVfxMath.resolveLocalAnchor(null, null);
        assertTrue(Float.isFinite(nullAnchor.x()) && Float.isFinite(nullAnchor.y()) && Float.isFinite(nullAnchor.z()));

        // Partial / malformed JSON scale defaults missing components to 1.0
        String partialScaleJson =
                """
                {
                  "schemaVersion": 1,
                  "id": "v2_nan_json",
                  "totalFrames": 10,
                  "bones": {
                    "weapon": [
                      { "frame": 0, "pos": [0, 0, 0], "rot": [0, 0, 0], "scale": [2.0], "space": "ROOT" }
                    ]
                  }
                }
                """;
        MotionTimeline parsed = MotionTimelineJson.parse(partialScaleJson);
        BoneKeyframe wf = parsed.bones().get("weapon").get(0);
        assertEquals(new Vec3f(2.0f, 1.0f, 1.0f), wf.scale());
        assertEquals(MotionTimeline.SPACE_ROOT, wf.space());
    }

    private static void assertVec3(Vec3f expected, Vec3f actual, float tol) {
        assertEquals(expected.x(), actual.x(), tol, "x");
        assertEquals(expected.y(), actual.y(), tol, "y");
        assertEquals(expected.z(), actual.z(), tol, "z");
    }
}
