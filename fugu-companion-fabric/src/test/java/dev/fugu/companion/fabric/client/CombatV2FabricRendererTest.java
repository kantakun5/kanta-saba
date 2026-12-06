package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CameraEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.RigPoseMapper;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.RootTransform;
import dev.fugu.companion.fabric.client.CombatCameraV2Math.CutinCameraFrame;
import dev.fugu.companion.fabric.client.CombatCameraV2Math.LookAngles;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.CutinCameraSample;
import dev.fugu.companion.fabric.client.CombatRigV2Math.PartTransform;
import dev.fugu.companion.fabric.client.CombatRigV2Math.TorsoFkResult;
import dev.fugu.companion.fabric.client.SplitLimbGeometry.SplitCubePair;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.core.Direction;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class CombatV2FabricRendererTest {
    private static final EnumSet<Direction> ALL_FACES = EnumSet.allOf(Direction.class);

    @Test
    void splitQuadUvVHandles64x64Skin64x32ArmorAndNonFiniteGuards() {
        assertEquals(26.0f / 64.0f, SplitLimbGeometry.splitQuadUvV(20.0f / 64.0f, 32.0f / 64.0f, 0.5f), 1.0e-6f);
        assertEquals(26.0f / 32.0f, SplitLimbGeometry.splitQuadUvV(20.0f / 32.0f, 32.0f / 32.0f, 0.5f), 1.0e-6f);
        assertEquals(23.0f / 64.0f, SplitLimbGeometry.splitQuadUvV(20.0f / 64.0f, 32.0f / 64.0f, 0.25f), 1.0e-6f);
        assertEquals(0.25f, SplitLimbGeometry.splitQuadUvV(0.25f, 0.75f, -2.0f), 1.0e-6f);
        assertEquals(0.75f, SplitLimbGeometry.splitQuadUvV(0.25f, 0.75f, 5.0f), 1.0e-6f);
        assertTrue(Float.isFinite(SplitLimbGeometry.splitQuadUvV(Float.NaN, 0.5f, Float.POSITIVE_INFINITY)));
    }

    @Test
    void splitCubeVerticallySplitsClassicAndSlimArmsWithExactUvsAndJointCaps() {
        // Classic 4px rightArm: texOffs(40,16), box(-3,-2,-2, 4,12,4), 64x64
        ModelPart.Cube classicArm =
                new ModelPart.Cube(
                        40, 16, -3f, -2f, -2f, 4f, 12f, 4f, 0f, 0f, 0f, false, 64f, 64f, ALL_FACES);
        SplitCubePair classicSplit = SplitLimbGeometry.splitCubeVertically(classicArm);
        assertEquals(4.0f, classicSplit.jointPivotY(), 1.0e-5f);
        assertEquals(0.5f, classicSplit.ratio(), 1.0e-5f);
        assertEquals(6, classicSplit.upper().polygons.length);
        assertEquals(6, classicSplit.lower().polygons.length);
        assertFiniteCubeAndBounds(classicSplit.upper(), -3f, 1f, -2f, 4f, -2f, 2f);
        assertFiniteCubeAndBounds(classicSplit.lower(), -3f, 1f, 0f, 6f, -2f, 2f);
        assertSideFaceVRange(classicSplit.upper(), 20f / 64f, 26f / 64f);
        assertSideFaceVRange(classicSplit.lower(), 26f / 64f, 32f / 64f);
        assertHasCapNormal(classicSplit.upper(), -1.0f);
        assertHasCapNormal(classicSplit.upper(), +1.0f);
        assertHasCapNormal(classicSplit.lower(), -1.0f);
        assertHasCapNormal(classicSplit.lower(), +1.0f);

        // Slim 3px rightArm: texOffs(40,16), box(-2,-2,-2, 3,12,4), 64x64
        ModelPart.Cube slimArm =
                new ModelPart.Cube(
                        40, 16, -2f, -2f, -2f, 3f, 12f, 4f, 0f, 0f, 0f, false, 64f, 64f, ALL_FACES);
        SplitCubePair slimSplit = SplitLimbGeometry.splitCubeVertically(slimArm);
        assertEquals(4.0f, slimSplit.jointPivotY(), 1.0e-5f);
        assertFiniteCubeAndBounds(slimSplit.upper(), -2f, 1f, -2f, 4f, -2f, 2f);
        assertFiniteCubeAndBounds(slimSplit.lower(), -2f, 1f, 0f, 6f, -2f, 2f);
        assertSideFaceVRange(slimSplit.upper(), 20f / 64f, 26f / 64f);
        assertSideFaceVRange(slimSplit.lower(), 26f / 64f, 32f / 64f);
    }

    @Test
    void splitCubeVerticallySplitsInflatedSleeveAnd64x32ArmorLeggingsMirroredAndUnmirrored() {
        // Inflated PlayerModel rightSleeve (+0.25f deformation, 64x64)
        ModelPart.Cube sleeve =
                new ModelPart.Cube(
                        40, 32, -3f, -2f, -2f, 4f, 12f, 4f, 0.25f, 0.25f, 0.25f, false, 64f, 64f,
                        ALL_FACES);
        SplitCubePair sleeveSplit = SplitLimbGeometry.splitCubeVertically(sleeve);
        assertEquals(4.0f, sleeveSplit.jointPivotY(), 1.0e-5f);
        assertEquals(0.5f, sleeveSplit.ratio(), 1.0e-5f);
        assertFiniteCubeAndBounds(sleeveSplit.upper(), -3.25f, 1.25f, -2.25f, 4.0f, -2.25f, 2.25f);
        assertFiniteCubeAndBounds(sleeveSplit.lower(), -3.25f, 1.25f, 0.0f, 6.25f, -2.25f, 2.25f);
        assertSideFaceVRange(sleeveSplit.upper(), 36f / 64f, 42f / 64f);
        assertSideFaceVRange(sleeveSplit.lower(), 42f / 64f, 48f / 64f);

        // Inflated 64x32 armor rightLeg (+0.4f leggings deformation) and mirrored leftLeg
        ModelPart.Cube armorRightLeg =
                new ModelPart.Cube(
                        0, 16, -2f, 0f, -2f, 4f, 12f, 4f, 0.4f, 0.4f, 0.4f, false, 64f, 32f,
                        ALL_FACES);
        SplitCubePair rightLegSplit = SplitLimbGeometry.splitCubeVertically(armorRightLeg);
        assertEquals(6.0f, rightLegSplit.jointPivotY(), 1.0e-5f);
        assertEquals(0.5f, rightLegSplit.ratio(), 1.0e-5f);
        assertFiniteCubeAndBounds(rightLegSplit.upper(), -2.4f, 2.4f, -0.4f, 6.0f, -2.4f, 2.4f);
        assertFiniteCubeAndBounds(rightLegSplit.lower(), -2.4f, 2.4f, 0.0f, 6.4f, -2.4f, 2.4f);
        assertSideFaceVRange(rightLegSplit.upper(), 20f / 32f, 26f / 32f);
        assertSideFaceVRange(rightLegSplit.lower(), 26f / 32f, 32f / 32f);

        ModelPart.Cube armorLeftLegMirrored =
                new ModelPart.Cube(
                        0, 16, -2f, 0f, -2f, 4f, 12f, 4f, 0.9f, 0.9f, 0.9f, true, 64f, 32f,
                        ALL_FACES);
        SplitCubePair leftLegSplit = SplitLimbGeometry.splitCubeVertically(armorLeftLegMirrored);
        assertEquals(6.0f, leftLegSplit.jointPivotY(), 1.0e-5f);
        assertEquals(0.5f, leftLegSplit.ratio(), 1.0e-5f);
        assertFiniteCubeAndBounds(leftLegSplit.upper(), -2.9f, 2.9f, -0.9f, 6.0f, -2.9f, 2.9f);
        assertFiniteCubeAndBounds(leftLegSplit.lower(), -2.9f, 2.9f, 0.0f, 6.9f, -2.9f, 2.9f);
        assertSideFaceVRange(leftLegSplit.upper(), 20f / 32f, 26f / 32f);
        assertSideFaceVRange(leftLegSplit.lower(), 26f / 32f, 32f / 32f);
    }

    @Test
    void torsoFkPinsHipsCarriesHeadAndShouldersAndMirrorsLeftHanded() {
        Map<String, BonePose> bones = new LinkedHashMap<>();
        bones.put("body", new BonePose(Vec3f.ZERO, new Vec3f(45f, 0f, 0f)));
        bones.put("head", BonePose.ZERO);
        bones.put("rightArm", new BonePose(Vec3f.ZERO, new Vec3f(-30f, 20f, 10f)));
        bones.put("leftArm", BonePose.ZERO);
        bones.put("rightLeg", BonePose.ZERO);
        bones.put("leftLeg", BonePose.ZERO);
        EvaluatedFrame frame = frameWithBones(bones);

        PartTransform vBody = new PartTransform(0f, 0f, 0f, 0f, 0f, 0f);
        PartTransform vHead = new PartTransform(0f, 0f, 0f, 0f, 0f, 0f);
        PartTransform vRightArm = new PartTransform(-5f, 2f, 0f, 0f, 0f, 0f);
        PartTransform vLeftArm = new PartTransform(5f, 2f, 0f, 0f, 0f, 0f);
        PartTransform vRightLeg = new PartTransform(-1.9f, 12f, 0f, 0f, 0f, 0f);
        PartTransform vLeftLeg = new PartTransform(1.9f, 12f, 0f, 0f, 0f, 0f);

        TorsoFkResult fk =
                CombatRigV2Math.computeTorsoFk(
                        frame,
                        1.0f,
                        false,
                        vBody,
                        vHead,
                        vRightArm,
                        vLeftArm,
                        vRightLeg,
                        vLeftLeg,
                        new Vector3f(0f, 0f, 0f),
                        new Vector3f(0f, 0f, 0f),
                        new Vector3f(-5f, 2f, 0f),
                        new Vector3f(5f, 2f, 0f),
                        new Vector3f(-1.9f, 12f, 0f),
                        new Vector3f(1.9f, 12f, 0f));

        // Verify the hip point (body local (0, +12, 0)) remains pinned at world (0, 12, 0)!
        Quaternionf qBody = CombatRigV2Math.fromModelPartZyx(fk.body());
        Vector3f hipWorld =
                qBody.transform(new Vector3f(0f, 12f, 0f))
                        .add(fk.body().x(), fk.body().y(), fk.body().z());
        assertEquals(0.0f, hipWorld.x, 1.0e-3f);
        assertEquals(12.0f, hipWorld.y, 1.0e-3f);
        assertEquals(0.0f, hipWorld.z, 1.0e-3f);

        // Neck / head moves forward (-Z) and slightly down (+Y) matching body top exactly
        assertEquals(fk.body().x(), fk.head().x(), 1.0e-3f);
        assertEquals(fk.body().y(), fk.head().y(), 1.0e-3f);
        assertEquals(fk.body().z(), fk.head().z(), 1.0e-3f);
        assertTrue(fk.head().z() < -8.0f, "45 deg forward lean must push head toward -Z");

        // Mid-blend (w=0.5) also keeps hips pinned with zero chord-shortening gap
        TorsoFkResult halfBlend =
                CombatRigV2Math.computeTorsoFk(
                        frame,
                        0.5f,
                        false,
                        vBody,
                        vHead,
                        vRightArm,
                        vLeftArm,
                        vRightLeg,
                        vLeftLeg,
                        new Vector3f(0f, 0f, 0f),
                        new Vector3f(0f, 0f, 0f),
                        new Vector3f(-5f, 2f, 0f),
                        new Vector3f(5f, 2f, 0f),
                        new Vector3f(-1.9f, 12f, 0f),
                        new Vector3f(1.9f, 12f, 0f));
        Quaternionf qHalf = CombatRigV2Math.fromModelPartZyx(halfBlend.body());
        Vector3f hipHalf =
                qHalf.transform(new Vector3f(0f, 12f, 0f))
                        .add(halfBlend.body().x(), halfBlend.body().y(), halfBlend.body().z());
        assertEquals(12.0f, hipHalf.y, 1.0e-3f);
        assertEquals(0.0f, hipHalf.z, 1.0e-3f);

        // Torso left twist (+45 deg Studio Y) brings right shoulder forward (-Z) and left back (+Z)
        Map<String, BonePose> twistBones = new LinkedHashMap<>();
        twistBones.put("body", new BonePose(Vec3f.ZERO, new Vec3f(0f, 45f, 0f)));
        TorsoFkResult twistFk =
                CombatRigV2Math.computeTorsoFk(
                        frameWithBones(twistBones),
                        1.0f,
                        false,
                        vBody,
                        vHead,
                        vRightArm,
                        vLeftArm,
                        vRightLeg,
                        vLeftLeg,
                        new Vector3f(0f, 0f, 0f),
                        new Vector3f(0f, 0f, 0f),
                        new Vector3f(-5f, 2f, 0f),
                        new Vector3f(5f, 2f, 0f),
                        new Vector3f(-1.9f, 12f, 0f),
                        new Vector3f(1.9f, 12f, 0f));
        assertTrue(twistFk.rightArm().z() < -3.0f, "Left torso twist must push right shoulder forward (-Z)");
        assertTrue(twistFk.leftArm().z() > 3.0f, "Left torso twist must pull left shoulder back (+Z)");

        // Left-handed player mirrors rightArm bone onto leftArm
        TorsoFkResult leftHandedFk =
                CombatRigV2Math.computeTorsoFk(
                        frame,
                        1.0f,
                        true,
                        vBody,
                        vHead,
                        vRightArm,
                        vLeftArm,
                        vRightLeg,
                        vLeftLeg,
                        new Vector3f(0f, 0f, 0f),
                        new Vector3f(0f, 0f, 0f),
                        new Vector3f(-5f, 2f, 0f),
                        new Vector3f(5f, 2f, 0f),
                        new Vector3f(-1.9f, 12f, 0f),
                        new Vector3f(1.9f, 12f, 0f));
        assertEquals(fk.rightArm().xRot(), leftHandedFk.leftArm().xRot(), 1.0e-3f);
        assertEquals(-fk.rightArm().yRot(), leftHandedFk.leftArm().yRot(), 1.0e-3f);
        assertEquals(-fk.rightArm().zRot(), leftHandedFk.leftArm().zRot(), 1.0e-3f);
    }

    @Test
    void rootTransformSomersaultPivotsAroundCenterAndLeansForwardTowardMinusZ() {
        // +90 deg Studio rxDeg = forward front-flip around y = ROOT_ROTATION_PIVOT_Y (0.90)
        RootTransform flip = new RootTransform(0f, 0.5f, 0f, 90f, 0f, 0f, 1.0f, 1.0f, 1.0f);
        Matrix4f mat = CombatRigV2Math.applyRootTransformMatrix(new Matrix4f(), flip, 0f, 0f);

        // Pivot point (0, 0.90, 0) translates cleanly by +0.5Y and does not orbit
        Vector3f pivotOut = mat.transformPosition(new Vector3f(0f, RigPoseMapper.ROOT_ROTATION_PIVOT_Y, 0f));
        assertEquals(0.0f, pivotOut.x, 1.0e-4f);
        assertEquals(RigPoseMapper.ROOT_ROTATION_PIVOT_Y + 0.5f, pivotOut.y, 1.0e-4f);
        assertEquals(0.0f, pivotOut.z, 1.0e-4f);

        // Head at (0, 1.80, 0) rotates 90 deg FORWARD toward -Z in setupRotations space!
        Vector3f headOut = mat.transformPosition(new Vector3f(0f, 1.80f, 0f));
        assertEquals(0.0f, headOut.x, 1.0e-4f);
        assertEquals(RigPoseMapper.ROOT_ROTATION_PIVOT_Y + 0.5f, headOut.y, 1.0e-4f);
        assertEquals(-0.90f, headOut.z, 1.0e-4f);

        // Squash/stretch pivots symmetrically around y = 0.90
        RootTransform squash = new RootTransform(0f, 0f, 0f, 0f, 0f, 0f, 1.25f, 0.75f, 1.25f);
        Matrix4f squashMat = CombatRigV2Math.applyRootTransformMatrix(new Matrix4f(), squash, 0f, 0f);
        Vector3f scaledHead = squashMat.transformPosition(new Vector3f(0f, 1.80f, 0f));
        assertEquals(0.90f + 0.90f * 0.75f, scaledHead.y, 1.0e-4f);
    }

    @Test
    void dutchRollPreservesOrthonormalCameraBasisAndClampsExtremeAngles() {
        Quaternionf rot = new Quaternionf().rotationYXZ((float) Math.toRadians(135.0), (float) Math.toRadians(-15.0), 0f);
        Vector3f fwdBefore = new Vector3f(0f, 0f, -1f).rotate(rot);
        Vector3f upBefore = new Vector3f(0f, 1f, 0f).rotate(rot);

        Vector3f fwd = new Vector3f();
        Vector3f up = new Vector3f();
        Vector3f left = new Vector3f();
        CombatCameraV2Math.applyDutchRoll(rot, 25.0f, fwd, up, left);

        // Unit length & strict mutual orthogonality
        assertEquals(1.0f, fwd.length(), 1.0e-5f);
        assertEquals(1.0f, up.length(), 1.0e-5f);
        assertEquals(1.0f, left.length(), 1.0e-5f);
        assertEquals(0.0f, fwd.dot(up), 1.0e-5f);
        assertEquals(0.0f, fwd.dot(left), 1.0e-5f);
        assertEquals(0.0f, up.dot(left), 1.0e-5f);

        // Forward gaze direction is invariant under camera roll; up rotates by exact 25 deg
        assertEquals(fwdBefore.x, fwd.x, 1.0e-5f);
        assertEquals(fwdBefore.y, fwd.y, 1.0e-5f);
        assertEquals(fwdBefore.z, fwd.z, 1.0e-5f);
        assertEquals(Math.cos(Math.toRadians(25.0)), upBefore.dot(up), 1.0e-4f);

        // Clamping extreme / NaN roll values
        assertEquals(45.0f, CombatCameraV2Math.clampRollDegrees(120.0f), 1.0e-6f);
        assertEquals(-45.0f, CombatCameraV2Math.clampRollDegrees(-90.0f), 1.0e-6f);
        assertEquals(0.0f, CombatCameraV2Math.clampRollDegrees(Float.NaN), 1.0e-6f);
    }

    @Test
    void cutinCameraModesEnvelopeAndLookAnglesMatchSpec() {
        for (String mode :
                List.of(
                        "dramatic_front",
                        "low_hero",
                        "orbit_slash",
                        "overhead_drop",
                        "side_dash",
                        "hero_closeup")) {
            CutinCameraFrame cf = CombatCameraV2Math.resolveCutinMode(mode, 0.5);
            assertNotNull(cf, "Expected camera mode to resolve: " + mode);
            assertTrue(Double.isFinite(cf.right()) && Double.isFinite(cf.upFromEye()) && Double.isFinite(cf.forward()));
        }
        assertNull(CombatCameraV2Math.resolveCutinMode("", 0.5));
        assertNull(CombatCameraV2Math.resolveCutinMode("unknown_mode", 0.5));

        // Orbit slash & side dash sweep monotonically across progress
        CutinCameraFrame orbitStart = CombatCameraV2Math.resolveCutinMode("orbit_slash", 0.0);
        CutinCameraFrame orbitEnd = CombatCameraV2Math.resolveCutinMode("orbit_slash", 1.0);
        assertNotEquals(orbitStart.right(), orbitEnd.right(), 1.0e-3);
        CutinCameraFrame dashStart = CombatCameraV2Math.resolveCutinMode("side_dash", 0.0);
        CutinCameraFrame dashEnd = CombatCameraV2Math.resolveCutinMode("side_dash", 1.0);
        assertTrue(dashEnd.forward() > dashStart.forward());

        // Smooth envelope: 0 at ends, 1 in plateau, respects blendWeight
        assertEquals(0.0f, CombatCameraV2Math.cutinEnvelope(0.0, 1.0f), 1.0e-5f);
        assertEquals(1.0f, CombatCameraV2Math.cutinEnvelope(0.5, 1.0f), 1.0e-5f);
        assertEquals(0.5f, CombatCameraV2Math.cutinEnvelope(0.5, 0.5f), 1.0e-5f);
        assertEquals(0.0f, CombatCameraV2Math.cutinEnvelope(1.0, 1.0f), 1.0e-5f);

        // Look angles match Minecraft yaw/pitch convention
        LookAngles south = CombatCameraV2Math.computeLookYawPitch(0.0, 0.0, 1.0);
        assertEquals(0.0f, south.yawDeg(), 1.0e-4f);
        assertEquals(0.0f, south.pitchDeg(), 1.0e-4f);
        LookAngles west = CombatCameraV2Math.computeLookYawPitch(-1.0, 0.0, 0.0);
        assertEquals(90.0f, west.yawDeg(), 1.0e-4f);
        LookAngles up45 = CombatCameraV2Math.computeLookYawPitch(0.0, 1.0, 1.0);
        assertEquals(-45.0f, up45.pitchDeg(), 1.0e-4f);
        LookAngles down45 = CombatCameraV2Math.computeLookYawPitch(0.0, -1.0, 1.0);
        assertEquals(45.0f, down45.pitchDeg(), 1.0e-4f);
    }

    @Test
    void runtimePreservesRollDeltaOnBlendOutAndExposesCutinCameraSample() {
        AtomicLong clockNanos = new AtomicLong(100_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        CombatMotionRuntime runtime = new CombatMotionRuntime(actors, studio, () -> false);

        MotionTimeline clip =
                new MotionTimeline(
                        1,
                        "v2_cam_roll_test",
                        "V2CamRoll",
                        "warrior",
                        60,
                        20,
                        "DIAMOND_SWORD",
                        List.of(0, 10, 19),
                        Map.of(
                                "rightArm",
                                List.of(
                                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(-40f, 0f, 0f), Easing.LINEAR))),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(
                                new CameraEvent(
                                        "roll_cam",
                                        0,
                                        20,
                                        Vec3f.ZERO,
                                        0f,
                                        0f,
                                        0f,
                                        0f,
                                        Easing.LINEAR,
                                        16.0f)),
                        List.of(
                                new CutinEvent(
                                        "cutin_1",
                                        0,
                                        20,
                                        "TEST",
                                        "V2",
                                        0.14f,
                                        "#FFB830",
                                        1.0f,
                                        "dramatic_front")),
                        List.of());
        UUID localId = UUID.randomUUID();
        actors.play(localId, clip, 1.0f, 0);

        // 18 frames at 60fps -> blendWeight == 0.5
        clockNanos.addAndGet(300_000_000L);
        CameraSample blended = runtime.sampleLocalCamera(localId);
        assertTrue(blended.rollDelta() > 0.0f, "rollDelta must be preserved during blend-out");
        CutinCameraSample cutinSample = runtime.sampleLocalCutinState(localId);
        assertNotNull(cutinSample);
        assertEquals("dramatic_front", cutinSample.event().cameraMode());
        assertEquals(0.9f, cutinSample.progress(), 0.05f);
        assertEquals(0.5f, cutinSample.blendWeight(), 0.05f);
        assertFalse(CombatRigV2Math.isWeaponBoneActive(BonePose.ZERO));
        assertTrue(
                CombatRigV2Math.isWeaponBoneActive(
                        new BonePose(Vec3f.ZERO, Vec3f.ZERO, Vec3f.ONE, MotionTimeline.SPACE_ROOT)));
        assertEquals(1.25f, CombatRigV2Math.clampFirstPersonWeaponScale(2.5f), 1.0e-6f);
        assertEquals(0.85f, CombatRigV2Math.clampFirstPersonWeaponScale(0.3f), 1.0e-6f);
    }

    private static EvaluatedFrame frameWithBones(Map<String, BonePose> bones) {
        return new EvaluatedFrame(
                0.0, bones, List.of(), List.of(), List.of(), CameraSample.ZERO, false, List.of());
    }

    private static void assertFiniteCubeAndBounds(
            ModelPart.Cube cube,
            float expMinX,
            float expMaxX,
            float expMinY,
            float expMaxY,
            float expMinZ,
            float expMaxZ) {
        float minX = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY;
        float maxZ = Float.NEGATIVE_INFINITY;
        for (ModelPart.Polygon p : cube.polygons) {
            assertNotNull(p);
            assertEquals(4, p.vertices().length);
            for (ModelPart.Vertex v : p.vertices()) {
                assertTrue(Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z()));
                assertTrue(Float.isFinite(v.u()) && Float.isFinite(v.v()));
                minX = Math.min(minX, v.x());
                maxX = Math.max(maxX, v.x());
                minY = Math.min(minY, v.y());
                maxY = Math.max(maxY, v.y());
                minZ = Math.min(minZ, v.z());
                maxZ = Math.max(maxZ, v.z());
            }
        }
        assertEquals(expMinX, minX, 1.0e-4f);
        assertEquals(expMaxX, maxX, 1.0e-4f);
        assertEquals(expMinY, minY, 1.0e-4f);
        assertEquals(expMaxY, maxY, 1.0e-4f);
        assertEquals(expMinZ, minZ, 1.0e-4f);
        assertEquals(expMaxZ, maxZ, 1.0e-4f);
    }

    private static void assertSideFaceVRange(ModelPart.Cube cube, float expVMin, float expVMax) {
        int sideCount = 0;
        for (ModelPart.Polygon p : cube.polygons) {
            if (Math.abs(p.normal().y()) <= 0.5f) {
                sideCount++;
                float vMin = Float.POSITIVE_INFINITY;
                float vMax = Float.NEGATIVE_INFINITY;
                for (ModelPart.Vertex v : p.vertices()) {
                    vMin = Math.min(vMin, v.v());
                    vMax = Math.max(vMax, v.v());
                }
                assertEquals(expVMin, vMin, 1.0e-4f);
                assertEquals(expVMax, vMax, 1.0e-4f);
            }
        }
        assertEquals(4, sideCount, "Expected 4 side faces on split limb cube");
    }

    private static void assertHasCapNormal(ModelPart.Cube cube, float expectedNormalY) {
        boolean found = false;
        for (ModelPart.Polygon p : cube.polygons) {
            if (Math.abs(p.normal().y() - expectedNormalY) < 0.01f) {
                found = true;
                break;
            }
        }
        assertTrue(found, "Expected horizontal cap with normal.y == " + expectedNormalY);
    }
}
