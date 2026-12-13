package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.OffhandKind;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ImpactFlash;
import dev.fugu.companion.client.combat.motion.RigPoseMapper.WeaponTransform;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.JobVisualRenderState;
import dev.fugu.companion.fabric.client.CombatRigV2Math.PartTransform;
import dev.fugu.companion.fabric.client.CombatRigV2Math.TorsoFkResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

final class JobVisualIdentityFabricTest {
    @Test
    void shouldHideOtherHudRespectsVfxDensity() {
        CutinEvent cutin =
                new CutinEvent("ult", 0, 20, "百獣の斉射", "ULTIMATE", 0.14f, "#FFB830", 1.0f, "LOCKED");
        assertTrue(CombatStudioOverlay.shouldHideOtherHud(false, cutin));
        assertTrue(CombatStudioOverlay.shouldHideOtherHud(false, cutin, VfxDensity.FULL));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(false, cutin, VfxDensity.CLEAN));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(false, cutin, VfxDensity.LOW));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(true, cutin, VfxDensity.FULL));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(false, null, VfxDensity.FULL));
    }

    @Test
    void actorRenderPoseAndLocalImpactFlashRespectIdleFlagAndDensity() {
        EvaluatedFrame emptyFrame =
                new EvaluatedFrame(
                        0.0, Map.of(), List.of(), List.of(), List.of(), CameraSample.ZERO, false, List.of(), false);
        ActorRenderPose fiveArg = new ActorRenderPose(emptyFrame, 1.0f, false, 0.0f, 15.0f);
        assertFalse(fiveArg.idleStance());
        assertEquals("", fiveArg.jobId());

        ActorRenderPose sevenArg =
                new ActorRenderPose(emptyFrame, 1.0f, false, 0.0f, 15.0f, true, "mage");
        assertTrue(sevenArg.idleStance());
        assertEquals("mage", sevenArg.jobId());

        AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        AtomicReference<VfxDensity> density = new AtomicReference<>(VfxDensity.FULL);
        CombatMotionRuntime runtime =
                new CombatMotionRuntime(actors, studio, () -> false, density::get);
        UUID localId = UUID.randomUUID();
        MotionTimeline heavyClip =
                new MotionTimeline(
                        1,
                        "warrior_heavy_density_test",
                        "Heavy",
                        "warrior",
                        60,
                        30,
                        "IRON_AXE",
                        List.of(0, 10, 20),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(
                                new HitboxEvent(
                                        "finisher_slam",
                                        10.0,
                                        18.0,
                                        "sphere",
                                        new Vec3f(0f, 1.0f, 2.0f),
                                        new Vec3f(2.4f, 2.4f, 2.4f),
                                        4)),
                        List.of(),
                        List.of(),
                        List.of());
        actors.play(localId, heavyClip, 1.0f, 0);
        clockNanos.addAndGet(Math.round((11.0 / 60.0) * 1_000_000_000.0));

        ImpactFlash fullFlash = runtime.localImpactFlash(localId);
        assertNotNull(fullFlash);
        assertTrue(fullFlash.alpha() > 0.0f);

        density.set(VfxDensity.CLEAN);
        assertEquals(0.0f, runtime.localImpactFlash(localId).alpha(), 1.0e-6f);

        density.set(VfxDensity.LOW);
        assertEquals(0.0f, runtime.localImpactFlash(localId).alpha(), 1.0e-6f);

        CombatMotionRuntime.setPreviewJobOverride("ASSASSIN_FLURRY");
        assertEquals("assassin", CombatMotionRuntime.previewJobOverride());
        CombatMotionRuntime.clearPreviewJobOverride();
        assertEquals("", CombatMotionRuntime.previewJobOverride());
    }

    @Test
    void jobOffhandItemsMapsAllSixJobsAndMirrorsTwinBlades() {
        assertEquals("SHIELD", JobOffhandItems.resolveVanillaItemKey(JobVisualProfile.offhandKind("warrior"), "NETHERITE_AXE"));
        assertEquals("NETHERITE_SWORD", JobOffhandItems.resolveVanillaItemKey(JobVisualProfile.offhandKind("assassin"), "NETHERITE_SWORD"));
        assertEquals("DIAMOND_SWORD", JobOffhandItems.resolveVanillaItemKey(JobVisualProfile.offhandKind("assassin"), "DIAMOND_SWORD"));
        assertEquals("IRON_SWORD", JobOffhandItems.resolveVanillaItemKey(JobVisualProfile.offhandKind("assassin"), "BOW"));
        assertEquals("SPECTRAL_ARROW", JobOffhandItems.resolveVanillaItemKey(JobVisualProfile.offhandKind("hunter"), "CROSSBOW"));
        assertEquals("ENCHANTED_BOOK", JobOffhandItems.resolveVanillaItemKey(JobVisualProfile.offhandKind("mage"), "BLAZE_ROD"));
        assertEquals("TOTEM_OF_UNDYING", JobOffhandItems.resolveVanillaItemKey(JobVisualProfile.offhandKind("priest"), "MACE"));
        assertEquals("SOUL_LANTERN", JobOffhandItems.resolveVanillaItemKey(JobVisualProfile.offhandKind("necromancer"), "NETHERITE_HOE"));
        assertEquals("", JobOffhandItems.resolveVanillaItemKey(OffhandKind.NONE, "IRON_SWORD"));
    }

    @Test
    void computeTorsoFkRespectsLegBlendWeightAndAdditiveHeadLook() {
        EvaluatedFrame stance =
                JobVisualProfile.evaluateCombatIdleStance("assassin", 0.5f, 0.0f, false, true);
        assertNotNull(stance);

        PartTransform vanillaBody = new PartTransform(0f, 0f, 0f, 0f, 0f, 0f);
        PartTransform vanillaHead = new PartTransform(0f, 0f, 0f, -0.35f, 0.50f, 0f);
        PartTransform vanillaRightArm = new PartTransform(-5f, 2f, 0f, 0.25f, 0f, 0f);
        PartTransform vanillaLeftArm = new PartTransform(5f, 2f, 0f, -0.25f, 0f, 0f);
        PartTransform vanillaRightLeg = new PartTransform(-1.9f, 12f, 0f, 0.65f, 0f, 0f);
        PartTransform vanillaLeftLeg = new PartTransform(1.9f, 12f, 0f, -0.60f, 0f, 0f);
        Vector3f initBody = new Vector3f(0f, 0f, 0f);
        Vector3f initHead = new Vector3f(0f, 0f, 0f);
        Vector3f initRightArm = new Vector3f(-5f, 2f, 0f);
        Vector3f initLeftArm = new Vector3f(5f, 2f, 0f);
        Vector3f initRightLeg = new Vector3f(-1.9f, 12f, 0f);
        Vector3f initLeftLeg = new Vector3f(1.9f, 12f, 0f);

        // When walking (legBlendWeight == 0), legs stay 100% vanilla while upper body & head look work.
        TorsoFkResult walkingFk =
                CombatRigV2Math.computeTorsoFk(
                        stance,
                        1.0f,
                        false,
                        vanillaBody,
                        vanillaHead,
                        vanillaRightArm,
                        vanillaLeftArm,
                        vanillaRightLeg,
                        vanillaLeftLeg,
                        initBody,
                        initHead,
                        initRightArm,
                        initLeftArm,
                        initRightLeg,
                        initLeftLeg,
                        0.0f,
                        true);
        assertEquals(vanillaRightLeg.xRot(), walkingFk.rightLeg().xRot(), 1.0e-5f);
        assertEquals(vanillaLeftLeg.xRot(), walkingFk.leftLeg().xRot(), 1.0e-5f);
        assertTrue(Math.abs(walkingFk.body().yRot()) > 0.1f, "upper body torso stance remains active");
        assertTrue(walkingFk.head().yRot() > 0.15f, "additive head preserves vanilla yaw look direction");
        assertTrue(walkingFk.head().xRot() < -0.10f, "additive head preserves vanilla pitch look direction");

        // When standing (legBlendWeight == 1), stance leg angles take effect.
        TorsoFkResult standingFk =
                CombatRigV2Math.computeTorsoFk(
                        stance,
                        1.0f,
                        false,
                        vanillaBody,
                        vanillaHead,
                        vanillaRightArm,
                        vanillaLeftArm,
                        vanillaRightLeg,
                        vanillaLeftLeg,
                        initBody,
                        initHead,
                        initRightArm,
                        initLeftArm,
                        initRightLeg,
                        initLeftLeg,
                        1.0f,
                        true);
        assertTrue(
                Math.abs(standingFk.rightLeg().xRot() - vanillaRightLeg.xRot()) > 0.5f,
                "standing legBlendWeight=1 applies job stance leg pose");

        ActorRenderPose eightArg =
                new ActorRenderPose(stance, 1.0f, false, 0.0f, 0.0f, true, "assassin", 0.25f);
        assertEquals(0.25f, eightArg.legBlendWeight(), 1.0e-6f);

        PartTransform zeroHead = new PartTransform(0f, 0f, 0f, 0f, 0f, 0f);
        for (String job : JobVisualProfile.CANONICAL_JOBS) {
            EvaluatedFrame standStance =
                    JobVisualProfile.evaluateCombatIdleStance(job, 0.5f, 0.0f, false, true);
            TorsoFkResult standFk =
                    CombatRigV2Math.computeTorsoFk(
                            standStance,
                            1.0f,
                            false,
                            vanillaBody,
                            zeroHead,
                            vanillaRightArm,
                            vanillaLeftArm,
                            vanillaRightLeg,
                            vanillaLeftLeg,
                            initBody,
                            initHead,
                            initRightArm,
                            initLeftArm,
                            initRightLeg,
                            initLeftLeg,
                            1.0f,
                            true);
            assertTrue(Math.abs(standFk.head().xRot()) < 0.10f, job + " standing head xRot");
            assertTrue(Math.abs(standFk.head().yRot()) < 0.10f, job + " standing head yRot");
            assertTrue(Math.abs(standFk.head().zRot()) < 0.10f, job + " standing head zRot");

            EvaluatedFrame walkStance =
                    JobVisualProfile.evaluateCombatIdleStance(job, 0.5f, 0.6f, false, true);
            TorsoFkResult walkFk =
                    CombatRigV2Math.computeTorsoFk(
                            walkStance,
                            1.0f,
                            false,
                            vanillaBody,
                            zeroHead,
                            vanillaRightArm,
                            vanillaLeftArm,
                            vanillaRightLeg,
                            vanillaLeftLeg,
                            initBody,
                            initHead,
                            initRightArm,
                            initLeftArm,
                            initRightLeg,
                            initLeftLeg,
                            0.0f,
                            true);
            assertTrue(Math.abs(walkFk.head().xRot()) < 0.10f, job + " walking head xRot");
            assertTrue(Math.abs(walkFk.head().yRot()) < 0.10f, job + " walking head yRot");
            assertTrue(Math.abs(walkFk.head().zRot()) < 0.10f, job + " walking head zRot");
        }

        EvaluatedFrame hunterStance =
                JobVisualProfile.evaluateCombatIdleStance("hunter", 0.5f, 0.0f, false, true);
        TorsoFkResult hunterYawFk =
                CombatRigV2Math.computeTorsoFk(
                        hunterStance,
                        1.0f,
                        false,
                        vanillaBody,
                        new PartTransform(0f, 0f, 0f, 0f, 0.30f, 0f),
                        vanillaRightArm,
                        vanillaLeftArm,
                        vanillaRightLeg,
                        vanillaLeftLeg,
                        initBody,
                        initHead,
                        initRightArm,
                        initLeftArm,
                        initRightLeg,
                        initLeftLeg,
                        1.0f,
                        true);
        assertTrue(hunterYawFk.head().yRot() > 0.25f, "hunter additive yaw look");
        assertTrue(Math.abs(hunterYawFk.head().zRot()) < 0.10f, "hunter additive yaw zRot");

        TorsoFkResult hunterSteepFk =
                CombatRigV2Math.computeTorsoFk(
                        hunterStance,
                        1.0f,
                        false,
                        vanillaBody,
                        new PartTransform(0f, 0f, 0f, 0.70f, 0.78f, 0f),
                        vanillaRightArm,
                        vanillaLeftArm,
                        vanillaRightLeg,
                        vanillaLeftLeg,
                        initBody,
                        initHead,
                        initRightArm,
                        initLeftArm,
                        initRightLeg,
                        initLeftLeg,
                        1.0f,
                        true);
        assertTrue(Math.abs(hunterSteepFk.head().zRot()) < 0.10f, "hunter steep look has no parasitic roll");
    }

    @Test
    void isCombatVisualActiveSuppressesMainHandPresenceWhenBusyWithoutActiveClip() {
        assertFalse(CombatMotionRuntime.isCombatVisualActive(false, false, false, false));
        assertTrue(CombatMotionRuntime.isCombatVisualActive(true, false, false, false));
        assertFalse(CombatMotionRuntime.isCombatVisualActive(true, false, true, false));
        assertFalse(CombatMotionRuntime.isCombatVisualActive(true, false, false, true));
        assertFalse(CombatMotionRuntime.isCombatVisualActive(true, false, true, true));
        assertTrue(CombatMotionRuntime.isCombatVisualActive(false, true, false, false));
        assertTrue(CombatMotionRuntime.isCombatVisualActive(true, true, true, true));
    }

    @Test
    void realOffhandItemsAreNeverDetachedEvenWithSpaceRootLeftWeapon() {
        EvaluatedFrame mageFrame =
                JobVisualProfile.evaluateCombatIdleStance("mage", 0.5f, 0.0f, false, true);
        assertNotNull(mageFrame);
        assertEquals(MotionTimeline.SPACE_ROOT, mageFrame.bone("leftWeapon").space());

        ActorRenderPose pose = new ActorRenderPose(mageFrame, 1.0f, false, 0.0f, 0.0f, true, "mage", 1.0f);
        JobVisualRenderState realShieldPresent = new JobVisualRenderState("mage", true, false, true);
        JobVisualRenderState virtualTomeActive = new JobVisualRenderState("mage", true, true, true);

        assertNull(CombatMotionRuntime.resolveWeaponTransform(pose, false, null, false));
        assertNull(CombatMotionRuntime.resolveWeaponTransform(pose, false, realShieldPresent, false));

        WeaponTransform floatingTome =
                CombatMotionRuntime.resolveWeaponTransform(pose, false, virtualTomeActive, false);
        assertNotNull(floatingTome);
        assertTrue(floatingTome.rootSpace());

        // Main hand transform still resolves when real offhand is worn.
        assertNotNull(CombatMotionRuntime.resolveWeaponTransform(pose, true, realShieldPresent, false));
    }

    @Test
    void passengerBusyArmPoseAndDramaticCameraGatesBehaveCorrectly() {
        AvatarRenderState standing = new AvatarRenderState();
        assertTrue(CombatMotionRuntime.isNormalStandingPose(standing));

        AvatarRenderState passenger = new AvatarRenderState();
        passenger.isPassenger = true;
        assertFalse(CombatMotionRuntime.isNormalStandingPose(passenger));

        for (HumanoidModel.ArmPose busy : List.of(
                HumanoidModel.ArmPose.BOW_AND_ARROW,
                HumanoidModel.ArmPose.CROSSBOW_HOLD,
                HumanoidModel.ArmPose.CROSSBOW_CHARGE,
                HumanoidModel.ArmPose.BLOCK,
                HumanoidModel.ArmPose.SPYGLASS,
                HumanoidModel.ArmPose.TOOT_HORN,
                HumanoidModel.ArmPose.BRUSH,
                HumanoidModel.ArmPose.THROW_TRIDENT)) {
            assertTrue(CombatMotionRuntime.isVanillaBusyArmPose(busy), busy::name);
        }
        assertFalse(CombatMotionRuntime.isVanillaBusyArmPose(HumanoidModel.ArmPose.EMPTY));
        assertFalse(CombatMotionRuntime.isVanillaBusyArmPose(HumanoidModel.ArmPose.ITEM));
        assertFalse(CombatMotionRuntime.isVanillaBusyArmPose(null));

        assertFalse(CombatMotionRuntime.shouldSuppressDramaticCamera(false, VfxDensity.FULL));
        assertTrue(CombatMotionRuntime.shouldSuppressDramaticCamera(true, VfxDensity.FULL));
        assertTrue(CombatMotionRuntime.shouldSuppressDramaticCamera(false, VfxDensity.CLEAN));
        assertTrue(CombatMotionRuntime.shouldSuppressDramaticCamera(false, VfxDensity.LOW));
        assertTrue(CombatMotionRuntime.shouldSuppressDramaticCamera(false, null));
    }

    @Test
    void warriorBucklerStaysActiveAcrossZeroStartAndEndRecoveryFrames() {
        MotionTimeline guardClip = new MotionTimeline(
                1,
                "warrior_guard",
                "Guard",
                "warrior",
                60,
                20,
                "NETHERITE_AXE",
                List.of(0, 10, 20),
                Map.of(
                        "leftWeapon",
                        List.of(
                                new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR),
                                new BoneKeyframe(10, new Vec3f(0.1f, 0.2f, 0.0f), new Vec3f(0f, -60f, 0f), Easing.EASE_OUT_QUAD),
                                new BoneKeyframe(20, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR))),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
        EvaluatedFrame f0 = MotionTimelineEvaluator.evaluate(guardClip, 0.0);
        EvaluatedFrame f20 = MotionTimelineEvaluator.evaluate(guardClip, 20.0);
        assertTrue(f0.clipHasLeftWeapon());
        assertTrue(f20.clipHasLeftWeapon());
        assertTrue(JobVisualProfile.shouldShowVirtualOffhand("warrior", f0.clipHasLeftWeapon(), false));
        assertTrue(JobVisualProfile.shouldShowVirtualOffhand("warrior", f20.clipHasLeftWeapon(), false));
    }
}
