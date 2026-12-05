package dev.fugu.companion.fabric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatMotionCodec.MotionCommand;
import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.ActorMotionManager.ActorSample;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CameraEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.fabric.client.CombatMotionRuntime;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.ActorRenderPose;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.WorldVfxSample;
import dev.fugu.companion.fabric.client.CombatStudioEngine;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CombatMotionRuntimeTest {
    @Test
    void studioOverridesLiveActorAndFallsBackWhenExited() {
        AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        CombatMotionRuntime runtime = new CombatMotionRuntime(actors, studio, () -> false);

        UUID localId = UUID.randomUUID();
        runtime.handleActorPacket(
                null,
                "",
                roundTrip(ActorMotionPacket.play(localId, "hunter_basic_3", 1.0f, 0)));
        assertEquals(1L, runtime.receivedActorPacketCount());
        assertEquals("hunter_basic_3", runtime.sampleWorldVfx(localId, localId).clip().id());

        studio.handleCommand(null, "", MotionCommand.studioOn(), CombatStudioEngine.NOOP_HOST);
        studio.handleCommand(
                null, "", MotionCommand.play("hunter_ult", 1.0f), CombatStudioEngine.NOOP_HOST);
        studio.handleCommand(null, "", MotionCommand.frame(14), CombatStudioEngine.NOOP_HOST);

        ActorRenderPose studioPose = runtime.sampleForActor(localId, localId, 45f);
        assertNotNull(studioPose);
        assertEquals(1.0f, studioPose.blendWeight(), 1.0e-5f);
        assertFalse(studioPose.inHitstop());
        assertEquals(45f, studioPose.bodyYawDeg(), 1.0e-5f);
        assertNotNull(runtime.localActiveCutin(localId));
        assertEquals("百獣の斉射", runtime.localActiveCutin(localId).title());
        assertEquals("hunter_ult", runtime.sampleWorldVfx(localId, localId).clip().id());

        studio.handleCommand(null, "", MotionCommand.studioOff(), CombatStudioEngine.NOOP_HOST);
        WorldVfxSample fallback = runtime.sampleWorldVfx(localId, localId);
        assertNotNull(fallback);
        assertEquals("hunter_basic_3", fallback.clip().id());
        assertNull(runtime.localActiveCutin(localId));
    }

    @Test
    void liveCombatTriggersCutinCameraAndFovAndRespectsReduceMotion() {
        AtomicLong clockNanos = new AtomicLong(5_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        AtomicBoolean reduceMotion = new AtomicBoolean(false);
        CombatMotionRuntime runtime =
                new CombatMotionRuntime(actors, studio, reduceMotion::get);

        UUID localId = UUID.randomUUID();
        runtime.handleActorPacket(
                null,
                "",
                roundTrip(ActorMotionPacket.play(localId, "hunter_ult", 1.0f, 0)));

        // Advance 12 frames at 60fps -> inside cut-in and camera zoom window
        clockNanos.addAndGet(200_000_000L);

        assertFalse(studio.isStudioMode());
        assertTrue(runtime.isLocalMotionCameraActive(localId));
        assertNotNull(runtime.localActiveCutin(localId));
        assertEquals("百獣の斉射", runtime.localActiveCutin(localId).title());
        CameraSample cam = runtime.sampleLocalCamera(localId);
        assertNotEquals(CameraSample.ZERO, cam);
        assertTrue(runtime.localFovDelta(localId) < 0f);

        reduceMotion.set(true);
        assertEquals(0f, runtime.localFovDelta(localId), 1.0e-6f);
    }

    @Test
    void remoteActorMotionIsIsolatedFromLocalCameraAndCutin() {
        AtomicLong clockNanos = new AtomicLong(10_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        CombatMotionRuntime runtime = new CombatMotionRuntime(actors, studio, () -> false);

        UUID localId = UUID.randomUUID();
        UUID remoteId = UUID.randomUUID();
        runtime.handleActorPacket(
                null,
                "",
                roundTrip(ActorMotionPacket.play(remoteId, "hunter_ult", 1.0f, 0)));

        clockNanos.addAndGet(200_000_000L);

        assertTrue(runtime.actors().sample(remoteId).isPresent());
        assertNotNull(runtime.sampleForActor(remoteId, localId));
        assertNotNull(runtime.sampleWorldVfx(remoteId, localId));
        assertNull(runtime.localActiveCutin(localId));
        assertFalse(runtime.isLocalMotionCameraActive(localId));
        assertEquals(CameraSample.ZERO, runtime.sampleLocalCamera(localId));
        assertEquals(0f, runtime.localFovDelta(localId), 1.0e-6f);
    }

    @Test
    void hitstopFreezesFrameAndResetClearsAllCountersAndActors() {
        AtomicLong clockNanos = new AtomicLong(20_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        CombatMotionRuntime runtime = new CombatMotionRuntime(actors, studio, () -> false);

        UUID actorId = UUID.randomUUID();
        runtime.handleActorPacket(
                null,
                "",
                roundTrip(ActorMotionPacket.play(actorId, "hunter_basic_3", 1.0f, 3)));
        assertEquals(1L, runtime.totalHitstopTriggers());

        // Advance 3 frames then trigger explicit hitstop
        clockNanos.addAndGet(50_000_000L);
        runtime.handleActorPacket(
                null, "", roundTrip(ActorMotionPacket.hitstop(actorId, 4)));
        assertEquals(2L, runtime.totalHitstopTriggers());

        WorldVfxSample beforeFreeze = runtime.sampleWorldVfx(actorId, actorId);
        assertNotNull(beforeFreeze);
        double frozenFrame = beforeFreeze.currentFrame();

        // Advance 2 frames (33ms < 4/60s = 66.7ms): pose must stay frozen with jitter
        clockNanos.addAndGet(33_000_000L);
        ActorRenderPose frozenPose = runtime.sampleForActor(actorId, actorId);
        assertNotNull(frozenPose);
        assertTrue(frozenPose.inHitstop());
        assertNotEquals(0f, frozenPose.hitstopJitterX());
        assertEquals(frozenFrame, runtime.sampleWorldVfx(actorId, actorId).currentFrame(), 1.0e-6);

        runtime.recordSkeletalApply(-1.25f);
        runtime.recordFirstPersonApply(18.5f);
        runtime.recordWorldVfxSubmit(24, 16);
        assertEquals(1L, runtime.totalSkeletalApplies());
        assertEquals(1L, runtime.totalFirstPersonApplies());
        assertEquals(24L, runtime.totalTrailQuadsSubmitted());
        assertEquals(16L, runtime.totalParticlesSubmitted());
        assertEquals(-1.25f, runtime.lastRightArmXRot(), 1.0e-5f);
        assertEquals(18.5f, runtime.lastFirstPersonWeaponRot(), 1.0e-5f);

        runtime.reset();
        assertEquals(0, runtime.actors().activeActorCount());
        assertEquals(0L, runtime.receivedActorPacketCount());
        assertEquals(0L, runtime.totalHitstopTriggers());
        assertEquals(0L, runtime.totalSkeletalApplies());
        assertEquals(0L, runtime.totalFirstPersonApplies());
        assertEquals(0L, runtime.totalTrailQuadsSubmitted());
        assertEquals(0L, runtime.totalParticlesSubmitted());
    }

    @Test
    void sampleLocalCameraScalesByBlendWeightDuringFinalBlendOut() {
        AtomicLong clockNanos = new AtomicLong(30_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        CombatMotionRuntime runtime = new CombatMotionRuntime(actors, studio, () -> false);

        MotionTimeline clip =
                new MotionTimeline(
                        1,
                        "cam_fade_test",
                        "CamFade",
                        "hunter",
                        60,
                        20,
                        "DIAMOND_SWORD",
                        List.of(0, 10),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(
                                new CameraEvent(
                                        "c1",
                                        0,
                                        20,
                                        new Vec3f(0.4f, -0.2f, 0.6f),
                                        12.0f,
                                        -8.0f,
                                        -10.0f,
                                        0.5f,
                                        Easing.LINEAR)),
                        List.of(),
                        List.of());
        UUID localId = UUID.randomUUID();
        actors.play(localId, clip, 1.0f, 0);

        // 18 frames at 60fps = 0.3s -> 2 frames before end (totalFrames=20, blend window=4 -> blendWeight=0.5)
        clockNanos.addAndGet(300_000_000L);
        ActorSample rawSample = actors.sample(localId).orElseThrow();
        assertEquals(0.5f, rawSample.blendWeight(), 1.0e-4f);
        CameraSample rawCam = rawSample.frame().camera();
        CameraSample blendedCam = runtime.sampleLocalCamera(localId);
        assertEquals(rawCam.offset().x() * 0.5f, blendedCam.offset().x(), 1.0e-5f);
        assertEquals(rawCam.offset().y() * 0.5f, blendedCam.offset().y(), 1.0e-5f);
        assertEquals(rawCam.offset().z() * 0.5f, blendedCam.offset().z(), 1.0e-5f);
        assertEquals(rawCam.yawDelta() * 0.5f, blendedCam.yawDelta(), 1.0e-5f);
        assertEquals(rawCam.pitchDelta() * 0.5f, blendedCam.pitchDelta(), 1.0e-5f);
        assertEquals(rawCam.fovDelta() * 0.5f, blendedCam.fovDelta(), 1.0e-5f);
        assertEquals(rawCam.shake() * 0.5f, blendedCam.shake(), 1.0e-5f);
        assertEquals(blendedCam.fovDelta(), runtime.localFovDelta(localId), 1.0e-5f);
    }

    @Test
    void shouldHideOtherHudReturnsTrueOnlyWhenCutinActiveAndNoScreenOpen() {
        CutinEvent cutin = new CutinEvent("ult", 0, 20, "百獣の斉射", "ULTIMATE", 0.14f, "#FFB830", 1.0f, "LOCKED");
        assertTrue(CombatStudioOverlay.shouldHideOtherHud(false, cutin));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(false, null));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(true, cutin));
        assertFalse(CombatStudioOverlay.shouldHideOtherHud(true, null));
    }

    private static ActorMotionPacket roundTrip(ActorMotionPacket packet) {
        return CombatActorMotionCodec.decode(CombatActorMotionCodec.encode(packet));
    }
}
