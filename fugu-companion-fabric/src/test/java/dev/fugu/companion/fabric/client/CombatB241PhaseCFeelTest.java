package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.HitFeedback;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.CameraImpactPulse;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.HitFlashView;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.ReticleMarkerView;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CombatB241PhaseCFeelTest {
    @BeforeEach
    @AfterEach
    void resetRuntimes() {
        CombatMotionRuntime.get().reset();
        HitFeedbackRuntime.get().clear();
    }

    @Test
    void peerHitsDoNotTriggerLocalReticleOrCameraImpact() {
        HitFeedbackRuntime rt = HitFeedbackRuntime.get();
        UUID localId = UUID.randomUUID();
        UUID peerId = UUID.randomUUID();
        long t0 = 10_000L;
        int critFlags = CombatActorMotionCodec.packFlags(true, false, false, false, "warrior", "fire");

        rt.onHitFeedback(peerId, localId, new HitFeedback(120.0f, critFlags, 4f, 2f, 6f), t0);
        assertNull(rt.snapshotReticleMarker(t0 + 10L), "Peer hit must not update local reticle marker");
        assertEquals(
                CameraImpactPulse.ZERO,
                rt.sampleCameraImpact(t0 + 15L, false, VfxDensity.FULL),
                "Peer hit must not trigger local camera kick/FOV pulse");

        rt.onHitFeedback(localId, localId, new HitFeedback(120.0f, critFlags, 4f, 2f, 6f), t0 + 20L);
        ReticleMarkerView marker = rt.snapshotReticleMarker(t0 + 30L);
        assertNotNull(marker);
        assertTrue(marker.crit());
        assertEquals(HitFeedbackRuntime.COLOR_CRIT, marker.rgb());
        assertTrue(marker.scale() > 1.0f);
        assertTrue(marker.alpha() > 0.9f);

        // Expires strictly at >= RETICLE_MARKER_TTL_MS (150ms)
        assertNull(rt.snapshotReticleMarker(t0 + 20L + HitFeedbackRuntime.RETICLE_MARKER_TTL_MS));
    }

    @Test
    void cameraImpactOrdersCritAboveBackstabReactionAboveNormalAndSuppressesHealOrLowOrReduceMotion() {
        HitFeedbackRuntime rt = HitFeedbackRuntime.get();
        UUID localId = UUID.randomUUID();
        long t0 = 20_000L;

        int normFlags = CombatActorMotionCodec.packFlags(false, false, false, false, "warrior", "none");
        int backFlags = CombatActorMotionCodec.packFlags(false, true, false, false, "assassin", "shadow");
        int reactFlags = CombatActorMotionCodec.packFlags(false, false, true, false, "mage", "lightning");
        int critFlags = CombatActorMotionCodec.packFlags(true, false, false, false, "warrior", "fire");
        int healFlags = CombatActorMotionCodec.packFlags(true, false, false, true, "priest", "holy");

        // Sample each tier at 20% punch-in peak
        rt.onHitFeedback(localId, localId, new HitFeedback(20f, normFlags, 0f, 1f, 0f), t0);
        CameraImpactPulse normPeak = rt.sampleCameraImpact(t0 + 22L, false, VfxDensity.FULL);
        assertEquals(-0.06f, normPeak.cameraKickMeters(), 1.0e-4f);
        assertEquals(-1.4f, normPeak.fovDeltaDeg(), 1.0e-4f);
        assertEquals(CameraImpactPulse.ZERO, rt.sampleCameraImpact(t0 + 22L, true, VfxDensity.FULL));
        assertEquals(CameraImpactPulse.ZERO, rt.sampleCameraImpact(t0 + 22L, false, VfxDensity.LOW));

        rt.clear();
        rt.onHitFeedback(localId, localId, new HitFeedback(45f, backFlags, 0f, 1f, 0f), t0);
        CameraImpactPulse backPeak = rt.sampleCameraImpact(t0 + 25L, false, VfxDensity.CLEAN);
        assertEquals(-0.10f, backPeak.cameraKickMeters(), 1.0e-4f);
        assertEquals(-2.2f, backPeak.fovDeltaDeg(), 1.0e-4f);

        rt.clear();
        rt.onHitFeedback(localId, localId, new HitFeedback(50f, reactFlags, 0f, 1f, 0f), t0);
        CameraImpactPulse reactPeak = rt.sampleCameraImpact(t0 + 25L, false, VfxDensity.FULL);
        assertEquals(-0.10f, reactPeak.cameraKickMeters(), 1.0e-4f);
        assertEquals(-2.2f, reactPeak.fovDeltaDeg(), 1.0e-4f);

        rt.clear();
        rt.onHitFeedback(localId, localId, new HitFeedback(95f, critFlags, 0f, 1f, 0f), t0);
        CameraImpactPulse critPeak = rt.sampleCameraImpact(t0 + 29L, false, VfxDensity.FULL);
        assertEquals(-0.14f, critPeak.cameraKickMeters(), 1.0e-4f);
        assertEquals(-3.2f, critPeak.fovDeltaDeg(), 1.0e-4f);

        assertTrue(Math.abs(critPeak.cameraKickMeters()) > Math.abs(backPeak.cameraKickMeters()));
        assertTrue(Math.abs(backPeak.cameraKickMeters()) > Math.abs(normPeak.cameraKickMeters()));
        assertTrue(Math.abs(critPeak.fovDeltaDeg()) > Math.abs(reactPeak.fovDeltaDeg()));
        assertTrue(Math.abs(reactPeak.fovDeltaDeg()) > Math.abs(normPeak.fovDeltaDeg()));

        // Overlapping weaker normal hit shortly after crit must keep stronger remaining crit pulse
        rt.onHitFeedback(localId, localId, new HitFeedback(15f, normFlags, 0f, 1f, 0f), t0 + 35L);
        CameraImpactPulse afterOverlap = rt.sampleCameraImpact(t0 + 36L, false, VfxDensity.FULL);
        assertTrue(Math.abs(afterOverlap.fovDeltaDeg()) > 2.5f);

        // Heal must update reticle marker (COLOR_HEAL) but trigger ZERO camera kick
        rt.clear();
        rt.onHitFeedback(localId, localId, new HitFeedback(60f, healFlags, 0f, 1f, 0f), t0);
        ReticleMarkerView healMarker = rt.snapshotReticleMarker(t0 + 10L);
        assertNotNull(healMarker);
        assertTrue(healMarker.heal());
        assertEquals(HitFeedbackRuntime.COLOR_HEAL, healMarker.rgb());
        assertEquals(CameraImpactPulse.ZERO, rt.sampleCameraImpact(t0 + 20L, false, VfxDensity.FULL));
    }

    @Test
    void hitFlashesAndPeerVfxDimmingRespectTtlDensityAndAlphaScale() {
        assertEquals(0.45f, CombatWorldVfxRenderer.PEER_VFX_ALPHA_SCALE, 1.0e-6f);
        int dimmed = CombatWorldVfxRenderer.scaleAlpha(0xFF112233, CombatWorldVfxRenderer.PEER_VFX_ALPHA_SCALE);
        assertEquals(Math.round(255 * 0.45f), (dimmed >>> 24) & 0xFF);
        assertEquals(0x112233, dimmed & 0x00FFFFFF);
        assertEquals(0x00112233, CombatWorldVfxRenderer.scaleAlpha(0xFF112233, -1.0f));

        HitFeedbackRuntime rt = HitFeedbackRuntime.get();
        UUID localId = UUID.randomUUID();
        UUID peerId = UUID.randomUUID();
        long t0 = 30_000L;
        int critFlags = CombatActorMotionCodec.packFlags(true, false, false, false, "hunter", "wind");

        rt.onHitFeedback(localId, localId, new HitFeedback(80f, critFlags, 1f, 2f, 3f), t0);
        rt.onHitFeedback(peerId, localId, new HitFeedback(80f, critFlags, 5f, 2f, 3f), t0);

        assertTrue(rt.snapshotHitFlashes(t0 + 20L, VfxDensity.LOW, false).isEmpty());
        List<HitFlashView> flashes = rt.snapshotHitFlashes(t0 + 30L, VfxDensity.FULL, false);
        assertEquals(2, flashes.size());
        assertFalse(flashes.get(0).peer());
        assertTrue(flashes.get(1).peer());
        assertTrue(flashes.get(0).slashLen() > 0f);
        assertTrue(flashes.get(0).ringRadius() > 0f);

        assertTrue(
                rt.snapshotHitFlashes(t0 + HitFeedbackRuntime.HIT_FLASH_TTL_MS, VfxDensity.FULL, false)
                        .isEmpty(),
                "Hit flashes must expire at >= HIT_FLASH_TTL_MS");

        List<ParticleSprite> dimmedParticles = new ArrayList<>();
        rt.collectHitParticles(t0 + 20L, VfxDensity.FULL, false, true, dimmedParticles, 200);
        List<ParticleSprite> undimmedParticles = new ArrayList<>();
        rt.collectHitParticles(t0 + 20L, VfxDensity.FULL, false, false, undimmedParticles, 200);
        assertEquals(undimmedParticles.size(), dimmedParticles.size());
        assertFalse(dimmedParticles.isEmpty());
        // Peer particles sit in the second half; check last particle alpha is ~45% when dimmed
        int peerAlphaDimmed = (dimmedParticles.get(dimmedParticles.size() - 1).argb() >>> 24) & 0xFF;
        int peerAlphaFull = (undimmedParticles.get(undimmedParticles.size() - 1).argb() >>> 24) & 0xFF;
        assertTrue(peerAlphaDimmed < peerAlphaFull);
        assertEquals(Math.round(peerAlphaFull * 0.45f), peerAlphaDimmed, 2);

        rt.clear();
        assertTrue(rt.snapshotHitFlashes(t0 + 10L, VfxDensity.FULL, false).isEmpty());
    }

    @Test
    void combatMotionRuntimeIdleCacheCrossFadesOnPlayAndTracksRemainingMotion() {
        AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        CombatMotionRuntime runtime = new CombatMotionRuntime(actors, studio, () -> false);
        UUID localId = UUID.randomUUID();

        EvaluatedFrame idle = JobVisualProfile.evaluateCombatIdleStance("warrior", 0.5f, 0.0f, false, false);
        assertNotNull(idle);
        runtime.recordIdleFrame(localId, idle);

        runtime.handleActorPacket(
                null,
                "",
                localId,
                ActorMotionPacket.play(localId, "warrior_basic_1", 1.0f, 3));
        assertTrue(runtime.estimateRemainingMotionMs(localId) > 0L);
        assertFalse(runtime.isHitstopActive(localId));

        CombatMotionRuntime.ActorRenderPose pose = runtime.sampleForActor(localId, localId, 0f);
        assertNotNull(pose);
        assertNotNull(pose.clip());
        // At frame 0, blend-in from cached idle frame preserves non-zero idle rightArm pose
        assertNotEquals(0.0f, pose.frame().bone("rightArm").rot().x(), 1.0e-4f);

        runtime.clear();
        assertEquals(0L, runtime.estimateRemainingMotionMs(localId));
    }
}
