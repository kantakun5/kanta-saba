package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.HitFeedback;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.CombatStatsSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummySnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.PeerActorState;
import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.JobVisualProfile;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.FirstPersonJobPose;
import dev.fugu.companion.client.combat.motion.JobVisualProfile.OffhandSpringState;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.JobVisualRenderState;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.PeerCombatInfo;
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.PopupView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CombatB241PhaseB3dTest {
    @BeforeEach
    @AfterEach
    void cleanSingletons() {
        CombatMotionRuntime.get().reset();
        HitFeedbackRuntime.get().clear();
    }

    @Test
    void hitFeedbackFormatsColorsAndScalesCorrectly() {
        HitFeedbackRuntime rt = HitFeedbackRuntime.get();
        long t0 = 10_000L;

        int healFlags = CombatActorMotionCodec.packFlags(false, false, false, true, "priest", "holy");
        int critFlags = CombatActorMotionCodec.packFlags(true, false, false, false, "warrior", "fire");
        int backFlags = CombatActorMotionCodec.packFlags(false, true, false, false, "assassin", "shadow");
        int reactFlags = CombatActorMotionCodec.packFlags(false, false, true, false, "mage", "lightning");
        int normFlags = CombatActorMotionCodec.packFlags(false, false, false, false, "hunter", "wind");

        rt.onHitFeedback(new HitFeedback(42.0f, healFlags, 0f, 1f, 0f), t0);
        rt.onHitFeedback(new HitFeedback(42.5f, critFlags, 10f, 1f, 0f), t0);
        rt.onHitFeedback(new HitFeedback(88.0f, backFlags, 20f, 1f, 0f), t0);
        rt.onHitFeedback(new HitFeedback(64.0f, reactFlags, 30f, 1f, 0f), t0);
        rt.onHitFeedback(new HitFeedback(15.0f, normFlags, 40f, 1f, 0f), t0);

        assertEquals(5L, rt.receivedCount());
        assertEquals(5, rt.activePopupCount());

        List<PopupView> views = rt.snapshotPopups(t0);
        assertEquals(5, views.size());

        PopupView heal = views.get(0);
        assertEquals("+42", heal.text());
        assertEquals(HitFeedbackRuntime.COLOR_HEAL, heal.rgb());

        PopupView crit = views.get(1);
        assertEquals("\u260542.5", crit.text());
        assertEquals(HitFeedbackRuntime.COLOR_CRIT, crit.rgb());
        assertEquals(1.32f, crit.scale(), 1.0e-4f);

        PopupView back = views.get(2);
        assertEquals("88", back.text());
        assertEquals(HitFeedbackRuntime.COLOR_BACKSTAB, back.rgb());
        assertEquals(1.18f, back.scale(), 1.0e-4f);

        PopupView react = views.get(3);
        assertEquals("64", react.text());
        assertEquals(HitFeedbackRuntime.COLOR_REACTION, react.rgb());
        assertEquals(1.22f, react.scale(), 1.0e-4f);

        PopupView norm = views.get(4);
        assertEquals("15", norm.text());
        assertEquals(HitFeedbackRuntime.COLOR_NORMAL, norm.rgb());
        assertEquals(1.0f, norm.scale(), 1.0e-4f);
    }

    @Test
    void hitFeedbackStaggersOverlappingMultiHitsAndRespectsCapsAndTtl() {
        HitFeedbackRuntime rt = HitFeedbackRuntime.get();
        long t0 = 50_000L;
        int flurryFlags = CombatActorMotionCodec.packFlags(false, false, false, false, "assassin", "poison");

        for (int i = 0; i < 40; i++) {
            rt.onHitFeedback(new HitFeedback(20.0f + i, flurryFlags, 5.0f, 2.0f, 5.0f), t0 + i * 2L);
        }
        assertEquals(40L, rt.receivedCount());
        assertEquals(HitFeedbackRuntime.MAX_POPUPS, rt.activePopupCount());
        assertEquals(HitFeedbackRuntime.MAX_BURSTS, rt.activeBurstCount());

        List<PopupView> views = rt.snapshotPopups(t0 + 100L);
        Set<String> coords = new HashSet<>();
        for (PopupView v : views) {
            coords.add(String.format("%.3f,%.3f,%.3f", v.worldX(), v.worldY(), v.worldZ()));
            assertTrue(v.alpha() > 0.9f, "Popup should remain opaque before last 30% of TTL");
        }
        assertTrue(coords.size() >= 10, "Rapid multi-hits should stagger into distinct positions");

        // Check alpha fade in last 30% of TTL and expiry after POPUP_TTL_MS
        List<PopupView> fading = rt.snapshotPopups(t0 + 800L);
        assertFalse(fading.isEmpty());
        assertTrue(fading.get(0).alpha() < 0.35f);

        List<PopupView> expired = rt.snapshotPopups(t0 + 100L + HitFeedbackRuntime.POPUP_TTL_MS + 10L);
        assertTrue(expired.isEmpty());
        assertEquals(0, rt.activePopupCount());

        rt.recordRenderedPopups(6);
        assertEquals(6L, rt.renderedPopupCount());
        rt.clear();
        assertEquals(0L, rt.receivedCount());
        assertEquals(0L, rt.renderedPopupCount());
    }

    @Test
    void hitFeedbackCollectsBurstParticlesRespectingDensityAndTtl() {
        HitFeedbackRuntime rt = HitFeedbackRuntime.get();
        long t0 = 20_000L;
        int critFlags = CombatActorMotionCodec.packFlags(true, false, false, false, "mage", "fire");
        rt.onHitFeedback(new HitFeedback(95.0f, critFlags, 1.0f, 2.0f, 3.0f), t0);

        List<ParticleSprite> low = new ArrayList<>();
        rt.collectHitParticles(t0 + 50L, VfxDensity.LOW, false, low, 100);
        assertTrue(low.isEmpty(), "LOW density must suppress hit-feedback burst particles");

        List<ParticleSprite> clean = new ArrayList<>();
        rt.collectHitParticles(t0 + 50L, VfxDensity.CLEAN, false, clean, 100);
        List<ParticleSprite> full = new ArrayList<>();
        rt.collectHitParticles(t0 + 50L, VfxDensity.FULL, false, full, 100);
        assertFalse(clean.isEmpty());
        assertTrue(full.size() > clean.size(), "FULL density should emit more sparks/rays than CLEAN");

        List<ParticleSprite> expired = new ArrayList<>();
        rt.collectHitParticles(t0 + HitFeedbackRuntime.BURST_TTL_MS + 10L, VfxDensity.FULL, false, expired, 100);
        assertTrue(expired.isEmpty());
    }

    @Test
    void combatMotionRuntimeRoutesHitFeedbackPacket() {
        CombatMotionRuntime runtime = CombatMotionRuntime.get();
        UUID actorId = UUID.randomUUID();
        int flags = CombatActorMotionCodec.packFlags(true, false, false, false, "priest", "holy");
        ActorMotionPacket packet = ActorMotionPacket.hitFeedback(actorId, 150.0f, flags, 3.0f, 64.0f, -2.0f);

        runtime.handleActorPacket(null, "", packet);
        assertEquals(1L, runtime.receivedActorPacketCount());
        assertEquals(1L, runtime.hitFeedbackCount());
        assertEquals(1L, HitFeedbackRuntime.get().receivedCount());
        assertEquals(1, HitFeedbackRuntime.get().activePopupCount());

        runtime.clear();
        assertEquals(0L, runtime.hitFeedbackCount());
        assertEquals(0, HitFeedbackRuntime.get().activePopupCount());
    }

    @Test
    void peerSyncDrawTransitionAndOffhandSpringWorkAndResetCleanly() {
        CombatMotionRuntime runtime =
                new CombatMotionRuntime(
                        new ActorMotionManager(),
                        new CombatStudioEngine(),
                        () -> false,
                        () -> VfxDensity.FULL);
        UUID localId = UUID.randomUUID();
        UUID peerId = UUID.randomUUID();
        UUID unknownId = UUID.randomUUID();
        long t0 = 100_000L;

        // Initial LIFE snapshot establishes baseline without draw burst
        runtime.onStateSnapshot(
                localId,
                snapshot("warrior", "LIFE", List.of(new PeerActorState(peerId.toString(), "mage", "LIFE"))),
                t0);
        assertEquals(0L, runtime.drawTransitionCount());
        assertEquals(1L, runtime.peerSyncCount());
        assertFalse(runtime.resolvePeerCombatInfo(peerId, t0).combatMode());
        assertEquals(PeerCombatInfo.NONE, runtime.resolvePeerCombatInfo(unknownId, t0));

        // LIFE -> COMBAT triggers draw transition for both local and peer
        long t1 = t0 + 500L;
        runtime.onStateSnapshot(
                localId,
                snapshot("warrior", "COMBAT", List.of(new PeerActorState(peerId.toString(), "MAGE", "COMBAT"))),
                t1);
        assertEquals(2L, runtime.drawTransitionCount());
        PeerCombatInfo peerCombat = runtime.resolvePeerCombatInfo(peerId, t1);
        assertTrue(peerCombat.combatMode());
        assertEquals("mage", peerCombat.jobId());
        assertFalse(runtime.resolvePeerCombatInfo(localId, t1).combatMode(), "Local UUID must not be cached as peer");

        // Mid-draw blend (0.20s in -> strictly between 0 and 1, within burst window)
        float midBlend = runtime.drawBlend(peerId, t1 + 200L);
        assertTrue(midBlend > 0.1f && midBlend < 1.0f);
        float midElapsed = runtime.drawElapsedSec(peerId, t1 + 200L);
        assertTrue(midElapsed >= 0.19f && midElapsed <= JobVisualProfile.DRAW_BURST_SEC);

        // After transition completes (>= 0.45s), drawBlend settles to 1.0f
        assertEquals(1.0f, runtime.drawBlend(peerId, t1 + 600L), 1.0e-4f);
        assertEquals(-1.0f, runtime.drawElapsedSec(peerId, t1 + 600L), 1.0e-4f);

        // Peer cache expires after PEER_SYNC_TTL_MS
        assertEquals(
                PeerCombatInfo.NONE,
                runtime.resolvePeerCombatInfo(peerId, t1 + CombatMotionRuntime.PEER_SYNC_TTL_MS + 1L));

        // Offhand spring steps across frames and clamps / resets on reduceMotion
        long n0 = 1_000_000_000L;
        OffhandSpringState s0 = runtime.stepOffhandSpring(peerId, 0f, 64f, 0f, 0f, n0, false);
        assertTrue(s0.initialized());
        OffhandSpringState s1 = runtime.stepOffhandSpring(peerId, 0.4f, 64f, 0f, 20f, n0 + 20_000_000L, false);
        assertTrue(Math.abs(s1.lagX()) > 0.01f || Math.abs(s1.yawLagDeg()) > 1.0f);
        OffhandSpringState sReduced = runtime.stepOffhandSpring(peerId, 1.0f, 64f, 0f, 40f, n0 + 40_000_000L, true);
        assertEquals(0.0f, sReduced.lagX(), 1.0e-5f);
        assertEquals(0.0f, sReduced.yawLagDeg(), 1.0e-5f);

        // JobVisualRenderState preserves 4-arg and 8-arg constructors
        JobVisualRenderState compat = new JobVisualRenderState("mage", true, true, true);
        assertEquals(0f, compat.offLagX());
        JobVisualRenderState fullState =
                new JobVisualRenderState("mage", true, true, true, s1.lagX(), s1.lagY(), s1.lagZ(), s1.yawLagDeg());
        assertEquals(s1.lagX(), fullState.offLagX());

        runtime.recordSignatureQuads(12);
        runtime.recordTelegraphQuads(8);
        runtime.recordAmbientParticles(5);
        runtime.recordFirstPersonOffhandPeek();
        assertEquals(12L, runtime.signatureQuadsSubmitted());
        assertEquals(8L, runtime.telegraphQuadsSubmitted());
        assertEquals(5L, runtime.ambientParticlesSubmitted());
        assertEquals(1L, runtime.firstPersonOffhandPeekCount());

        runtime.clear();
        assertEquals(0L, runtime.peerSyncCount());
        assertEquals(0L, runtime.drawTransitionCount());
        assertEquals(0L, runtime.signatureQuadsSubmitted());
        assertEquals(0L, runtime.telegraphQuadsSubmitted());
        assertEquals(0L, runtime.ambientParticlesSubmitted());
        assertEquals(0L, runtime.firstPersonOffhandPeekCount());
    }

    @Test
    void firstPersonGuardrailsProtectCrosshairMapRealOffhandAndUsingItem() {
        FirstPersonJobPose magePose = JobVisualProfile.firstPersonPose("mage", 1.0f, false);
        FirstPersonJobPose warriorPose = JobVisualProfile.firstPersonPose("warrior", 1.0f, false);

        assertTrue(
                CombatMotionRuntime.shouldRenderFirstPersonOffhandPeek(
                        true, true, true, false, false, magePose.offPeekScale()));
        assertFalse(
                CombatMotionRuntime.shouldRenderFirstPersonOffhandPeek(
                        false, true, true, false, false, magePose.offPeekScale()),
                "Must not peek outside combat mode");
        assertFalse(
                CombatMotionRuntime.shouldRenderFirstPersonOffhandPeek(
                        true, false, true, false, false, magePose.offPeekScale()),
                "Must respect showVirtualOffhand setting");
        assertFalse(
                CombatMotionRuntime.shouldRenderFirstPersonOffhandPeek(
                        true, true, false, false, false, magePose.offPeekScale()),
                "Must never hide or replace real off-hand item");
        assertFalse(
                CombatMotionRuntime.shouldRenderFirstPersonOffhandPeek(
                        true, true, true, true, false, magePose.offPeekScale()),
                "Must suppress when holding a map");
        assertFalse(
                CombatMotionRuntime.shouldRenderFirstPersonOffhandPeek(
                        true, true, true, false, true, magePose.offPeekScale()),
                "Must suppress while using an item");
        assertFalse(
                CombatMotionRuntime.shouldRenderFirstPersonOffhandPeek(
                        true, true, true, false, false, warriorPose.offPeekScale()),
                "Warrior buckler has 0 peek scale in 1st-person");

        assertNotEquals(0.0f, magePose.mainTx());
        assertEquals(55.0f, CombatMotionRuntime.clampFirstPersonSwingAngle(120.0f), 1.0e-4f);
        assertEquals(-55.0f, CombatMotionRuntime.clampFirstPersonSwingAngle(-120.0f), 1.0e-4f);
        assertEquals(0.0f, CombatMotionRuntime.clampFirstPersonSwingAngle(Float.NaN), 1.0e-4f);
    }

    private static CombatStateSnapshot snapshot(
            String job, String mode, List<PeerActorState> peers) {
        return new CombatStateSnapshot(
                1,
                job,
                job,
                "",
                mode,
                0,
                100,
                0,
                0L,
                0L,
                0,
                0,
                0L,
                0L,
                0L,
                List.of(),
                0,
                0,
                CombatStatsSnapshot.EMPTY,
                DummySnapshot.EMPTY,
                "",
                TargetSnapshot.EMPTY,
                peers);
    }
}
