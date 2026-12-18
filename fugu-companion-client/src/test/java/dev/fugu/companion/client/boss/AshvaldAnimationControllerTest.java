package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class AshvaldAnimationControllerTest {

    private static BossRenderSnapshot snap(int motionId, float speed, double x, double z, int elapsedMs, int durationMs) {
        return new BossRenderSnapshot(
                true, UUID.randomUUID(), "ashvald", "アシュヴァルド", "",
                x, 64.0, z, 0.0f, speed, 10000.0, 10000.0, 1, motionId, elapsedMs, durationMs,
                x, 64.0, z, 0.0f, 0, 1, 0.0f, 0.0f);
    }

    @Test
    void mapsAllFifteenMotionsToStandardClipNames() {
        String[] expected = {
            "idle", "walk_drag", "delayed_cleave", "drag_lunge", "feint_counter", "ash_pillars",
            "phase2_ignite", "sky_meteor_slam", "molten_judgment", "defeat", "stagger_kneel",
            "ash_vertical_cleave", "stomp_thrust", "inferno_whirlwind", "cross_rend"
        };
        assertEquals(15, BossRenderSnapshot.MOTION_COUNT);
        assertEquals(11, BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE);
        assertEquals(12, BossRenderSnapshot.MOTION_STOMP_THRUST);
        assertEquals(13, BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND);
        assertEquals(14, BossRenderSnapshot.MOTION_CROSS_REND);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], AshvaldAnimationController.clipNameForMotion(i), "motion " + i);
        }
        assertEquals("idle", AshvaldAnimationController.clipNameForMotion(-1));
        assertEquals("idle", AshvaldAnimationController.clipNameForMotion(99));
        assertEquals(0.08f, AshvaldAnimationController.ENTER_WALK_SPEED, 1e-9f);
        assertEquals(0.03f, AshvaldAnimationController.EXIT_WALK_SPEED, 1e-9f);
        assertEquals(180L, AshvaldAnimationController.MIN_LOCOMOTION_HOLD_MS);
        assertEquals(3.6f, AshvaldAnimationController.WALK_STRIDE_METERS, 1e-9f);
        assertEquals(
                AshvaldAnimationController.WALK_STRIDE_METERS,
                AshvaldAnimationController.STRIDE_LENGTH_METERS,
                1e-9f);
    }

    @Test
    void newFourMotionsAreAttacksForCrossfadePurposes() {
        // V3.41: 11..14 join the original 2..8 attack range (fast attack-enter
        // crossfade + attack-to-idle recovery); 0/1/9/10/unknown stay non-attacks.
        for (int motion = 2; motion <= 8; motion++) {
            assertTrue(AshvaldAnimationController.isAttackMotion(motion), "motion " + motion);
        }
        for (int motion : new int[] {11, 12, 13, 14}) {
            assertTrue(AshvaldAnimationController.isAttackMotion(motion), "motion " + motion);
            assertEquals(
                    0.28f,
                    AshvaldAnimationController.transitionDurationSec(0, motion),
                    1e-9f,
                    "attack-enter crossfade for motion " + motion);
            assertEquals(
                    0.34f,
                    AshvaldAnimationController.transitionDurationSec(motion, 0),
                    1e-9f,
                    "attack-to-idle recovery for motion " + motion);
            // Stagger entry still wins over the attack-enter crossfade.
            assertEquals(
                    0.14f,
                    AshvaldAnimationController.transitionDurationSec(motion, 10),
                    1e-9f,
                    "stagger precedence from motion " + motion);
        }
        for (int motion : new int[] {-1, 0, 1, 9, 10, 15, 99}) {
            assertFalse(AshvaldAnimationController.isAttackMotion(motion), "motion " + motion);
        }
        // Stateful playback resolves the new clip names end to end.
        AshvaldAnimationController c = new AshvaldAnimationController();
        c.setMotion(BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE, 0.0f, 1_000L);
        assertEquals("ash_vertical_cleave", c.currentClip());
        c.setMotion(BossRenderSnapshot.MOTION_STOMP_THRUST, 0.0f, 1_100L);
        assertEquals("stomp_thrust", c.currentClip());
        assertEquals("ash_vertical_cleave", c.previousClip());
        c.setMotion(BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND, 0.0f, 1_200L);
        assertEquals("inferno_whirlwind", c.currentClip());
        c.setMotion(BossRenderSnapshot.MOTION_CROSS_REND, 0.0f, 1_300L);
        assertEquals("cross_rend", c.currentClip());
        assertEquals("inferno_whirlwind", c.previousClip());
    }

    @Test
    void locomotionHysteresisWithMinimumHoldPreventsFlapping() {
        AshvaldAnimationController c = new AshvaldAnimationController();
        // Below enter threshold: stays idle.
        c.update(0.05f, 0.0, BossRenderSnapshot.MOTION_IDLE, 0.0f, 1_000L);
        assertFalse(c.isWalking());
        assertEquals(BossRenderSnapshot.MOTION_IDLE, c.currentMotionId());

        // Above enter threshold: walks immediately (no prior hold armed).
        c.update(0.10f, 0.0, BossRenderSnapshot.MOTION_IDLE, 0.0f, 1_100L);
        assertTrue(c.isWalking());
        assertEquals(BossRenderSnapshot.MOTION_WALK_DRAG, c.currentMotionId());
        assertEquals("walk_drag", c.currentClip());

        // Between thresholds while walking: hysteresis keeps walking.
        c.update(0.05f, 0.0, BossRenderSnapshot.MOTION_WALK_DRAG, 0.0f, 1_150L);
        assertTrue(c.isWalking());

        // Below exit threshold but inside the 180ms minimum hold: still walking.
        c.update(0.02f, 0.0, BossRenderSnapshot.MOTION_WALK_DRAG, 0.0f, 1_200L);
        assertTrue(c.isWalking());

        // Hold expired: exits to idle.
        c.update(0.02f, 0.0, BossRenderSnapshot.MOTION_WALK_DRAG, 0.0f, 1_290L);
        assertFalse(c.isWalking());
        assertEquals(BossRenderSnapshot.MOTION_IDLE, c.currentMotionId());

        // Re-entry inside the new hold window is deferred...
        c.update(0.10f, 0.0, BossRenderSnapshot.MOTION_IDLE, 0.0f, 1_300L);
        assertFalse(c.isWalking());
        // ...and lands once the hold elapses.
        c.update(0.10f, 0.0, BossRenderSnapshot.MOTION_IDLE, 0.0f, 1_480L);
        assertTrue(c.isWalking());
    }

    @Test
    void walkPhaseAdvancesByTravelledDistanceAndFreezesOnStop() {
        AshvaldAnimationController c = new AshvaldAnimationController();
        c.update(1.0f, 0.0, BossRenderSnapshot.MOTION_IDLE, 0.0f, 1_000L);
        assertTrue(c.isWalking());

        double halfStride = AshvaldAnimationController.WALK_STRIDE_METERS * 0.5;
        double fullStride = AshvaldAnimationController.WALK_STRIDE_METERS;

        c.update(1.0f, halfStride, BossRenderSnapshot.MOTION_WALK_DRAG, 0.0f, 1_100L);
        assertEquals(0.5f, c.walkPhase(), 1e-6f);
        assertEquals(0.5f, c.currentNormalizedTime(), 1e-6f);

        c.update(1.0f, halfStride, BossRenderSnapshot.MOTION_WALK_DRAG, 0.0f, 1_200L);
        assertEquals(0.0f, c.walkPhase(), 1e-6f);

        c.update(1.0f, fullStride, BossRenderSnapshot.MOTION_WALK_DRAG, 0.0f, 1_300L);
        assertEquals(0.0f, c.walkPhase(), 1e-6f);

        // Stopping: a large deltaDist must not advance the stride phase (no ice slide).
        c.update(0.0f, 10.0, BossRenderSnapshot.MOTION_WALK_DRAG, 0.0f, 1_500L);
        assertFalse(c.isWalking());
        assertEquals(0.0f, c.walkPhase(), 1e-6f);
        c.tick(0.20f);
        assertEquals(0.0f, c.walkPhase(), 1e-6f);
    }

    @Test
    void snapshotUpdateDerivesStrideFromPositionDeltas() {
        AshvaldAnimationController c = new AshvaldAnimationController();
        c.update(snap(BossRenderSnapshot.MOTION_IDLE, 2.0f, 0.0, 0.0, 0, 1000), 1_000L);
        assertTrue(c.isWalking());
        c.update(snap(BossRenderSnapshot.MOTION_WALK_DRAG, 2.0f,
                AshvaldAnimationController.WALK_STRIDE_METERS * 0.5, 0.0, 0, 1000), 1_100L);
        assertEquals("walk_drag", c.currentClip());
        assertEquals(0.5f, c.walkPhase(), 1e-6f);
    }

    @Test
    void crossfadeDurationsAndBlendBookkeeping() {
        assertEquals(0.28f, AshvaldAnimationController.transitionDurationSec(0, 2), 1e-9f);
        assertEquals(0.28f, AshvaldAnimationController.transitionDurationSec(1, 8), 1e-9f);
        assertEquals(0.34f, AshvaldAnimationController.transitionDurationSec(2, 0), 1e-9f);
        assertEquals(0.14f, AshvaldAnimationController.transitionDurationSec(8, 10), 1e-9f);
        assertEquals(0.28f, AshvaldAnimationController.transitionDurationSec(0, 1), 1e-9f);
        assertEquals(0.28f, AshvaldAnimationController.transitionDurationSec(1, 0), 1e-9f);
        assertEquals(0.28f, AshvaldAnimationController.transitionDurationSec(2, 1), 1e-9f);
        // Ignite recovery uses the long 0.36s crossfade (not the generic
        // attack-to-idle 0.34s / locomotion 0.28s), while attack-enter and
        // stagger precedence around ignite stay untouched.
        assertEquals(0.36f, AshvaldAnimationController.TRANSITION_IGNITE_TO_LOCO_SEC, 1e-9f);
        assertEquals(0.36f,
                AshvaldAnimationController.transitionDurationSec(
                        BossRenderSnapshot.MOTION_PHASE2_IGNITE, BossRenderSnapshot.MOTION_IDLE),
                1e-9f);
        assertEquals(0.36f,
                AshvaldAnimationController.transitionDurationSec(
                        BossRenderSnapshot.MOTION_PHASE2_IGNITE, BossRenderSnapshot.MOTION_WALK_DRAG),
                1e-9f);
        assertEquals(0.28f,
                AshvaldAnimationController.transitionDurationSec(
                        BossRenderSnapshot.MOTION_PHASE2_IGNITE, BossRenderSnapshot.MOTION_DELAYED_CLEAVE),
                1e-9f);
        assertEquals(0.14f,
                AshvaldAnimationController.transitionDurationSec(
                        BossRenderSnapshot.MOTION_PHASE2_IGNITE, BossRenderSnapshot.MOTION_STAGGER_KNEEL),
                1e-9f);

        AshvaldAnimationController c = new AshvaldAnimationController();
        c.setMotion(BossRenderSnapshot.MOTION_IDLE, 0.0f, 1_000L);
        c.setMotion(BossRenderSnapshot.MOTION_DELAYED_CLEAVE, 0.20f, 1_000L);
        assertEquals("idle", c.previousClip());
        assertEquals("delayed_cleave", c.currentClip());
        assertEquals(0.0f, c.blendAlpha(), 1e-6f);
        assertEquals(0.28f, c.blendDurationSec(), 1e-6f);
        assertEquals(0.20f, c.currentNormalizedTime(), 1e-6f);

        c.tick(0.14f);
        assertEquals(0.5f, c.blendAlpha(), 1e-6f);
        c.tick(0.14f);
        assertEquals(1.0f, c.blendAlpha(), 1e-6f);

        c.setMotion(BossRenderSnapshot.MOTION_STAGGER_KNEEL, 0.0f, 2_000L);
        assertEquals("stagger_kneel", c.currentClip());
        assertEquals(0.14f, c.blendDurationSec(), 1e-6f);
        assertEquals("delayed_cleave", c.previousClip());
    }

    @Test
    void igniteToIdleCrossfadeUsesLongRecoveryBlend() {
        AshvaldAnimationController c = new AshvaldAnimationController();
        c.setMotion(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 1.0f, 1_000L);
        assertEquals("phase2_ignite", c.currentClip());
        c.setMotion(BossRenderSnapshot.MOTION_IDLE, 0.0f, 1_100L);
        assertEquals("idle", c.currentClip());
        assertEquals("phase2_ignite", c.previousClip());
        assertEquals(0.36f, c.blendDurationSec(), 1e-6f);
        assertEquals(0.0f, c.blendAlpha(), 1e-6f);
        c.tick(0.18f);
        assertEquals(0.5f, c.blendAlpha(), 1e-6f);

        // Ignite -> walk-drag takes the same long recovery crossfade.
        c.setMotion(BossRenderSnapshot.MOTION_PHASE2_IGNITE, 1.0f, 2_000L);
        c.setMotion(BossRenderSnapshot.MOTION_WALK_DRAG, 0.0f, 2_100L);
        assertEquals("walk_drag", c.currentClip());
        assertEquals(0.36f, c.blendDurationSec(), 1e-6f);
    }

    @Test
    void warpIsMonotonicHeavyWindupExplosiveSwingHitstopAndLiveTail() {
        int[] attacks = {2, 3, 4, 5, 6, 7, 8, 11, 12, 13, 14};
        for (int motion : attacks) {
            assertEquals(0.0f, AshvaldAnimationController.warpAttackProgress(motion, 0.0f), 1e-6f);
            assertEquals(1.0f, AshvaldAnimationController.warpAttackProgress(motion, 1.0f), 1e-6f);
            float prev = -1.0f;
            for (int i = 0; i <= 100; i++) {
                float w = AshvaldAnimationController.warpAttackProgress(motion, i / 100.0f);
                assertTrue(w >= prev - 1e-6f, "non-monotonic motion " + motion + " at " + i);
                assertTrue(w >= 0.0f && w <= 1.0f);
                prev = w;
            }
        }

        // Delayed cleave: windup compressed (heavy hold), swing steep, hitstop plateau, live tail.
        assertTrue(AshvaldAnimationController.warpAttackProgress(2, 0.22f) < 0.22f);
        float windupSlope = AshvaldAnimationController.warpAttackProgress(2, 0.22f) / 0.22f;
        float swingSlope =
                (AshvaldAnimationController.warpAttackProgress(2, 0.397f)
                                - AshvaldAnimationController.warpAttackProgress(2, 0.30f))
                        / 0.097f;
        assertTrue(swingSlope > windupSlope * 1.5f, "swing " + swingSlope + " vs windup " + windupSlope);
        float hitstopAdvance =
                AshvaldAnimationController.warpAttackProgress(2, 0.435f)
                        - AshvaldAnimationController.warpAttackProgress(2, 0.397f);
        assertTrue(hitstopAdvance >= 0.0f && hitstopAdvance < 0.03f, "hitstop advance " + hitstopAdvance);
        float tailAdvance =
                AshvaldAnimationController.warpAttackProgress(2, 1.0f)
                        - AshvaldAnimationController.warpAttackProgress(2, 0.90f);
        assertTrue(tailAdvance > 0.05f, "tail must keep moving, advance=" + tailAdvance);

        // V3.10 GLB sweeps (delayed_cleave 1..107f/3.567s, drag_lunge 1..56f/1.867s):
        // cleave Hit #1 raw 0.30..0.397 maps onto front-facing Sweep #1 GLB
        // 0.195..0.285 (0.30 -> 0.195, 0.397 -> 0.285) and Hit #2 raw
        // 0.50..0.586 onto front-facing Sweep #2 GLB 0.455..0.535 (0.50 ->
        // 0.455, 0.586 -> 0.535); the back-turned rechamber GLB 0.300..0.455
        // sits between the slash windows. Lunge terminus on drag_end 0.28,
        // blend traverses blend_end 0.38, and the 28t uppercut impact on GLB
        // peak 0.545 (window 0.44..0.60).
        assertEquals(0.195f, AshvaldAnimationController.warpAttackProgress(2, 0.30f), 1e-6f);
        assertEquals(0.285f, AshvaldAnimationController.warpAttackProgress(2, 0.397f), 1e-6f);
        assertEquals(0.455f, AshvaldAnimationController.warpAttackProgress(2, 0.50f), 1e-6f);
        assertEquals(0.535f, AshvaldAnimationController.warpAttackProgress(2, 0.586f), 1e-6f);
        assertEquals(0.28f, AshvaldAnimationController.warpAttackProgress(3, 0.346f), 1e-6f);
        assertEquals(0.38f, AshvaldAnimationController.warpAttackProgress(3, 0.39225f), 1e-5f);
        assertEquals(0.44f, AshvaldAnimationController.warpAttackProgress(3, 0.42f), 1e-6f);
        assertEquals(0.545f, AshvaldAnimationController.warpAttackProgress(3, 0.538f), 1e-6f);
        // V3.11 Bot-03 sync: the pinned capture window (raw ticks 20.1..21.5
        // of 58) must warp onto the MEASURED frontal crossing of Sweep #1
        // (GLB ~0.240, Head/Spine2/Hips east-angle ~0deg), not merely inside
        // the sweep: the pre-V3.11 window (20..22/58, warped up to GLB 0.269)
        // already showed Spine2 twisted ~+29..+57deg with the cape swung
        // camera-ward — the profile/back look of the V3.10 03 frame — and the
        // V3.9 warp landed it in the back-turned rechamber (GLB 0.300..0.455).
        float capMin = AshvaldAnimationController.CLEAVE_CAPTURE_RAW_MIN;
        float capMax = AshvaldAnimationController.CLEAVE_CAPTURE_RAW_MAX;
        assertEquals(20.1f / 58.0f, capMin, 1e-9f);
        assertEquals(21.5f / 58.0f, capMax, 1e-9f);
        for (float raw = capMin; raw <= capMax; raw += 0.001f) {
            float w = AshvaldAnimationController.warpAttackProgress(2, raw);
            assertTrue(w >= AshvaldAnimationController.CLEAVE_FRONTAL_GL_MIN_SWEEP1
                            && w <= AshvaldAnimationController.CLEAVE_FRONTAL_GL_MAX_SWEEP1,
                    "bot 03 capture raw " + raw + " must warp onto the frontal band [0.238, 0.261], got " + w);
            assertTrue(w > 0.195f && w < 0.285f && w < 0.300f,
                    "bot 03 capture raw " + raw + " must stay inside Sweep #1 before the rechamber, got " + w);
        }
        float botWarpLow = AshvaldAnimationController.warpAttackProgress(2, capMin);
        float botWarpHigh = AshvaldAnimationController.warpAttackProgress(2, capMax);
        assertTrue(botWarpLow >= 0.238f && botWarpLow <= 0.245f,
                "bot 03 capture min must warp to ~GLB 0.239 (frontal crossing), got " + botWarpLow);
        assertTrue(botWarpHigh >= 0.255f && botWarpHigh <= 0.261f,
                "bot 03 capture max must warp to ~GLB 0.261 (frontal band end), got " + botWarpHigh);
        // Rechamber start (GLB 0.300 at raw 0.435) stays well past the capture ceiling:
        // ~0.064 raw (~3.7 ticks at 58t) of margin against sample/render jitter.
        assertEquals(0.300f, AshvaldAnimationController.warpAttackProgress(2, 0.435f), 1e-6f);
        assertTrue(0.435f - capMax >= 0.05f,
                "rechamber start raw 0.435 must keep >= 0.05 raw margin after capture max " + capMax);

        // Non-attacks are identity.
        for (int motion : new int[] {0, 1, 9, 10}) {
            assertEquals(0.37f, AshvaldAnimationController.warpAttackProgress(motion, 0.37f), 1e-6f);
        }
        // Molten judgment windup also lags raw progress.
        assertTrue(AshvaldAnimationController.warpAttackProgress(8, 0.13f) < 0.13f);
        assertEquals(0.0f, AshvaldAnimationController.warpAttackProgress(2, Float.NaN), 1e-6f);
    }

    @Test
    void warpNewFourMotionsChargeBlastHitstopAndLiveTail() {
        // V3.41 ash_vertical_cleave (56t, impact 21t): charge lags (0.30 -> 0.12),
        // explosive swing-down raw 0.30..0.375 (warped 0.12..0.32), hitstop
        // plateau raw 0.375..0.44 advancing < 0.03, live tail after raw 0.84.
        assertEquals(0.12f, AshvaldAnimationController.warpAttackProgress(11, 0.30f), 1e-6f);
        assertEquals(0.32f, AshvaldAnimationController.warpAttackProgress(11, 21.0f / 56.0f), 1e-4f);
        assertTrue(AshvaldAnimationController.warpAttackProgress(11, 0.30f) < 0.30f);
        float vSwingSlope =
                (AshvaldAnimationController.warpAttackProgress(11, 21.0f / 56.0f)
                                - AshvaldAnimationController.warpAttackProgress(11, 0.30f))
                        / (21.0f / 56.0f - 0.30f);
        float vWindupSlope = AshvaldAnimationController.warpAttackProgress(11, 0.30f) / 0.30f;
        assertTrue(vSwingSlope > vWindupSlope * 1.5f, "vertical swing " + vSwingSlope + " vs windup " + vWindupSlope);
        float vHitstop =
                AshvaldAnimationController.warpAttackProgress(11, 0.44f)
                        - AshvaldAnimationController.warpAttackProgress(11, 21.0f / 56.0f);
        assertTrue(vHitstop >= 0.0f && vHitstop < 0.03f, "vertical hitstop advance " + vHitstop);
        assertTrue(AshvaldAnimationController.warpAttackProgress(11, 1.0f)
                - AshvaldAnimationController.warpAttackProgress(11, 0.84f) > 0.05f);

        // V3.41 stomp_thrust (60t, stomp 16t, thrust 34t): lift lags (0.20 -> 0.07),
        // rapid stomp raw 0.20..0.267 (warped 0.07..0.24), pull back to 0.40, then
        // explosive thrust raw 0.46..0.567 (warped 0.40..0.62) + hitstop to 0.62.
        assertEquals(0.07f, AshvaldAnimationController.warpAttackProgress(12, 0.20f), 1e-6f);
        assertEquals(0.24f, AshvaldAnimationController.warpAttackProgress(12, 16.0f / 60.0f), 1e-4f);
        assertEquals(0.40f, AshvaldAnimationController.warpAttackProgress(12, 0.46f), 1e-6f);
        assertEquals(0.62f, AshvaldAnimationController.warpAttackProgress(12, 34.0f / 60.0f), 1e-4f);
        float stompSlope =
                (AshvaldAnimationController.warpAttackProgress(12, 16.0f / 60.0f)
                                - AshvaldAnimationController.warpAttackProgress(12, 0.20f))
                        / (16.0f / 60.0f - 0.20f);
        assertTrue(stompSlope > 1.5f, "stomp blast slope " + stompSlope);
        float thrustSlope =
                (AshvaldAnimationController.warpAttackProgress(12, 34.0f / 60.0f)
                                - AshvaldAnimationController.warpAttackProgress(12, 0.46f))
                        / (34.0f / 60.0f - 0.46f);
        assertTrue(thrustSlope > 1.5f, "thrust blast slope " + thrustSlope);
        float sHitstop =
                AshvaldAnimationController.warpAttackProgress(12, 0.62f)
                        - AshvaldAnimationController.warpAttackProgress(12, 34.0f / 60.0f);
        assertTrue(sHitstop >= 0.0f && sHitstop < 0.03f, "thrust hitstop advance " + sHitstop);
        assertTrue(AshvaldAnimationController.warpAttackProgress(12, 1.0f)
                - AshvaldAnimationController.warpAttackProgress(12, 0.82f) > 0.05f);

        // V3.41 inferno_whirlwind (74t, spins 22t/40t): draw lags (0.22 -> 0.08),
        // explosive spin 1 raw 0.22..0.297 (warped 0.08..0.30), re-coil, explosive
        // spin 2 raw 0.40..0.541 (warped 0.38..0.62), hitstop to 0.59, live tail.
        assertEquals(0.08f, AshvaldAnimationController.warpAttackProgress(13, 0.22f), 1e-6f);
        assertEquals(0.30f, AshvaldAnimationController.warpAttackProgress(13, 22.0f / 74.0f), 1e-4f);
        assertEquals(0.38f, AshvaldAnimationController.warpAttackProgress(13, 0.40f), 1e-6f);
        assertEquals(0.62f, AshvaldAnimationController.warpAttackProgress(13, 40.0f / 74.0f), 1e-4f);
        float spin1Slope =
                (AshvaldAnimationController.warpAttackProgress(13, 22.0f / 74.0f)
                                - AshvaldAnimationController.warpAttackProgress(13, 0.22f))
                        / (22.0f / 74.0f - 0.22f);
        assertTrue(spin1Slope > 1.5f, "spin 1 slope " + spin1Slope);
        float spin2Slope =
                (AshvaldAnimationController.warpAttackProgress(13, 40.0f / 74.0f)
                                - AshvaldAnimationController.warpAttackProgress(13, 0.40f))
                        / (40.0f / 74.0f - 0.40f);
        assertTrue(spin2Slope > 1.5f, "spin 2 slope " + spin2Slope);
        float wHitstop =
                AshvaldAnimationController.warpAttackProgress(13, 0.59f)
                        - AshvaldAnimationController.warpAttackProgress(13, 40.0f / 74.0f);
        assertTrue(wHitstop >= 0.0f && wHitstop < 0.03f, "spin 2 hitstop advance " + wHitstop);
        assertTrue(AshvaldAnimationController.warpAttackProgress(13, 1.0f)
                - AshvaldAnimationController.warpAttackProgress(13, 0.78f) > 0.05f);

        // V3.41 cross_rend (78t, fans 20t/30t, blast 52t): fan 1 raw 0.20..0.256
        // (warped 0.09..0.22), fan 2 raw 0.33..0.385 (warped 0.28..0.40), slow
        // explosion charge to warped 0.56 at raw 0.60, blast sweep raw
        // 0.60..0.667 (warped 0.56..0.74), hitstop plateau to raw 0.72.
        assertEquals(0.09f, AshvaldAnimationController.warpAttackProgress(14, 0.20f), 1e-6f);
        assertEquals(0.22f, AshvaldAnimationController.warpAttackProgress(14, 20.0f / 78.0f), 1e-4f);
        assertEquals(0.40f, AshvaldAnimationController.warpAttackProgress(14, 30.0f / 78.0f), 1e-4f);
        assertEquals(0.56f, AshvaldAnimationController.warpAttackProgress(14, 0.60f), 1e-6f);
        assertEquals(0.74f, AshvaldAnimationController.warpAttackProgress(14, 52.0f / 78.0f), 1e-4f);
        float fan1Slope =
                (AshvaldAnimationController.warpAttackProgress(14, 20.0f / 78.0f)
                                - AshvaldAnimationController.warpAttackProgress(14, 0.20f))
                        / (20.0f / 78.0f - 0.20f);
        assertTrue(fan1Slope > 1.5f, "fan 1 slope " + fan1Slope);
        float blastSlope =
                (AshvaldAnimationController.warpAttackProgress(14, 52.0f / 78.0f)
                                - AshvaldAnimationController.warpAttackProgress(14, 0.60f))
                        / (52.0f / 78.0f - 0.60f);
        assertTrue(blastSlope > 1.5f, "blast slope " + blastSlope);
        float cHitstop =
                AshvaldAnimationController.warpAttackProgress(14, 0.72f)
                        - AshvaldAnimationController.warpAttackProgress(14, 52.0f / 78.0f);
        assertTrue(cHitstop >= 0.0f && cHitstop < 0.03f, "blast hitstop advance " + cHitstop);
        assertTrue(AshvaldAnimationController.warpAttackProgress(14, 1.0f)
                - AshvaldAnimationController.warpAttackProgress(14, 0.88f) > 0.05f);
    }

    @Test
    void cleaveFrontalCaptureBandsPinMeasuredGlbFrontCrossings() {
        // V3.11 regression (Bot 03 cape-to-camera frame): the frontal bands
        // come from direct GLB trajectory measurement of delayed_cleave
        // (Head/Spine2/Hips z-axis east-angle): Sweep #1 crosses boss-front
        // at GLB ~0.240 (Head -6deg / Spine2 +1deg / Hips 0deg; tip sweeping
        // down across the front), Sweep #2 at GLB ~0.505 (Head +8deg /
        // Spine2 -2deg at 0.50). The old Bot window tail (raw 22/58, warped
        // GLB ~0.268, Spine2 ~+40deg) must NOT pass as frontal.
        assertTrue(AshvaldAnimationController.isCleaveFrontalCapture(2, 20.1f / 58.0f));
        assertTrue(AshvaldAnimationController.isCleaveFrontalCapture(2, 0.355f));
        assertTrue(AshvaldAnimationController.isCleaveFrontalCapture(2, 21.5f / 58.0f));
        assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(2, 22.0f / 58.0f),
                "old Bot-03 window tail (warped ~0.268, cape swung camera-ward) must be rejected");
        assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(2, 0.30f),
                "Sweep #1 start (warped 0.195, body wound ~-40deg) must be rejected");
        assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(2, 0.45f),
                "back-turned rechamber (warped ~0.336) must be rejected");
        assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(2, 0.397f),
                "Sweep #1 end (warped 0.285, body twisted past frontal) must be rejected");
        // Sweep #2 frontal crossing (Bot fallback window): warped GLB ~0.506..0.515.
        assertTrue(AshvaldAnimationController.isCleaveFrontalCapture(2, 31.6f / 58.0f));
        assertTrue(AshvaldAnimationController.isCleaveFrontalCapture(2, 0.555f));
        assertTrue(AshvaldAnimationController.isCleaveFrontalCapture(2, 32.4f / 58.0f));
        assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(2, 0.52f),
                "Sweep #2 entry (warped ~0.482, still turned ~+60deg) must be rejected");
        assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(2, 0.586f),
                "Sweep #2 end (warped 0.535) must be rejected");
        // Frontal bands stay strictly inside their sweeps and clear of the rechamber.
        assertTrue(AshvaldAnimationController.CLEAVE_FRONTAL_GL_MIN_SWEEP1 > 0.195f);
        assertTrue(AshvaldAnimationController.CLEAVE_FRONTAL_GL_MAX_SWEEP1 < 0.285f);
        assertTrue(AshvaldAnimationController.CLEAVE_FRONTAL_GL_MAX_SWEEP1 < 0.300f);
        assertTrue(AshvaldAnimationController.CLEAVE_FRONTAL_GL_MIN_SWEEP2 > 0.455f);
        assertTrue(AshvaldAnimationController.CLEAVE_FRONTAL_GL_MAX_SWEEP2 < 0.535f);
        assertTrue(AshvaldAnimationController.CLEAVE_FRONTAL_GL_MIN_SWEEP2 > 0.455f);
        // Non-cleave motions never report a cleave frontal frame.
        for (int motion : new int[] {0, 1, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14}) {
            assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(motion, 0.355f), "motion " + motion);
            assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(motion, 0.555f), "motion " + motion);
        }
        assertFalse(AshvaldAnimationController.isCleaveFrontalCapture(2, Float.NaN));
    }

    @Test
    void slashDragAndImpactWindowsMatchServerTickAlignment() {
        assertTrue(AshvaldAnimationController.isSlashWindow(2, 0.35f));
        assertFalse(AshvaldAnimationController.isSlashWindow(2, 0.45f));
        assertTrue(AshvaldAnimationController.isSlashWindow(2, 0.55f));
        assertTrue(AshvaldAnimationController.isImpactMoment(2, 0.41f));
        assertFalse(AshvaldAnimationController.isImpactMoment(2, 0.35f));

        assertTrue(AshvaldAnimationController.isWeaponDragging(1, 0.0f));
        // V3.8 lunge drag: GLB tip trails at ground level from raw 0.0 (warp:
        // raw 0.346 -> GLB drag_end 0.28), so dragging spans raw 0.0..0.35.
        assertTrue(AshvaldAnimationController.isWeaponDragging(3, 0.0f));
        assertTrue(AshvaldAnimationController.isWeaponDragging(3, 0.30f));
        assertFalse(AshvaldAnimationController.isWeaponDragging(3, 0.36f));
        assertFalse(AshvaldAnimationController.isWeaponDragging(3, 0.50f));
        assertTrue(AshvaldAnimationController.isSlashWindow(3, 0.50f));
        assertTrue(AshvaldAnimationController.isImpactMoment(3, 0.56f));

        assertTrue(AshvaldAnimationController.isSlashWindow(4, 0.35f));
        assertTrue(AshvaldAnimationController.isImpactMoment(4, 0.43f));
        assertTrue(AshvaldAnimationController.isImpactMoment(5, 0.22f));
        assertTrue(AshvaldAnimationController.isImpactMoment(7, 0.38f));
        assertTrue(AshvaldAnimationController.isSlashWindow(8, 0.20f));
        assertTrue(AshvaldAnimationController.isImpactMoment(8, 0.24f));
        assertTrue(AshvaldAnimationController.isImpactMoment(8, 0.62f));
        assertTrue(AshvaldAnimationController.isImpactMoment(6, 1.0f));
        assertFalse(AshvaldAnimationController.isImpactMoment(6, 0.99f));
        assertFalse(AshvaldAnimationController.isSlashWindow(0, 0.5f));
        assertFalse(AshvaldAnimationController.isSlashWindow(9, 0.5f));

        // V3.41 vertical cleave (56t): slash raw 0.30..21/56, impact 21/56..0.44.
        assertTrue(AshvaldAnimationController.isSlashWindow(11, 0.34f));
        assertFalse(AshvaldAnimationController.isSlashWindow(11, 0.29f));
        assertFalse(AshvaldAnimationController.isSlashWindow(11, 0.50f));
        assertTrue(AshvaldAnimationController.isImpactMoment(11, 21.0f / 56.0f));
        assertTrue(AshvaldAnimationController.isImpactMoment(11, 0.42f));
        assertFalse(AshvaldAnimationController.isImpactMoment(11, 0.37f));
        assertFalse(AshvaldAnimationController.isImpactMoment(11, 0.45f));

        // V3.41 stomp thrust (60t): the stomp is a foot impact (16/60..0.31), not a
        // blade slash; the blade thrust slashes raw 0.46..34/60, impacts to 0.62.
        assertFalse(AshvaldAnimationController.isSlashWindow(12, 0.24f));
        assertTrue(AshvaldAnimationController.isSlashWindow(12, 0.50f));
        assertFalse(AshvaldAnimationController.isSlashWindow(12, 0.40f));
        assertTrue(AshvaldAnimationController.isImpactMoment(12, 16.0f / 60.0f));
        assertTrue(AshvaldAnimationController.isImpactMoment(12, 0.29f));
        assertFalse(AshvaldAnimationController.isImpactMoment(12, 34.0f / 60.0f - 0.01f));
        assertTrue(AshvaldAnimationController.isImpactMoment(12, 34.0f / 60.0f));
        assertTrue(AshvaldAnimationController.isImpactMoment(12, 0.60f));

        // V3.41 inferno whirlwind (74t): spins slash raw 0.22..22/74 and
        // 0.40..40/74 (re-coil fold between them is not a slash), impacts to
        // 0.34 / 0.59.
        assertTrue(AshvaldAnimationController.isSlashWindow(13, 0.27f));
        assertFalse(AshvaldAnimationController.isSlashWindow(13, 0.36f));
        assertTrue(AshvaldAnimationController.isSlashWindow(13, 0.47f));
        assertTrue(AshvaldAnimationController.isImpactMoment(13, 22.0f / 74.0f));
        assertTrue(AshvaldAnimationController.isImpactMoment(13, 40.0f / 74.0f));
        assertFalse(AshvaldAnimationController.isImpactMoment(13, 0.37f));
        assertFalse(AshvaldAnimationController.isImpactMoment(13, 0.60f));

        // V3.41 cross rend (78t): fans slash raw 0.20..20/78 and 0.30..30/78,
        // explosion charge (0.44..0.60) is not a slash, blast sweep slashes
        // raw 0.60..52/78; impacts at every server tick.
        assertTrue(AshvaldAnimationController.isSlashWindow(14, 0.23f));
        assertTrue(AshvaldAnimationController.isSlashWindow(14, 0.36f));
        assertFalse(AshvaldAnimationController.isSlashWindow(14, 0.50f));
        assertTrue(AshvaldAnimationController.isSlashWindow(14, 0.63f));
        assertTrue(AshvaldAnimationController.isImpactMoment(14, 20.0f / 78.0f));
        assertTrue(AshvaldAnimationController.isImpactMoment(14, 30.0f / 78.0f));
        assertTrue(AshvaldAnimationController.isImpactMoment(14, 52.0f / 78.0f));
        assertFalse(AshvaldAnimationController.isImpactMoment(14, 0.50f));
        assertFalse(AshvaldAnimationController.isImpactMoment(14, 0.73f));
    }

    @Test
    void emissiveAndIgnitionWaveCurvesBehave() {
        assertEquals(1.0f, AshvaldAnimationController.emissiveBoost(2, 0.35f, false), 1e-6f);
        assertTrue(
                AshvaldAnimationController.emissiveBoost(2, 0.10f, true)
                        > AshvaldAnimationController.emissiveBoost(2, 0.10f, false));
        assertTrue(
                AshvaldAnimationController.emissiveBoost(6, 0.80f, false)
                        > AshvaldAnimationController.emissiveBoost(6, 0.0f, false));
        float boost = AshvaldAnimationController.emissiveBoost(8, 0.50f, true);
        assertTrue(boost >= 0.0f && boost <= 1.0f);

        assertEquals(0.0f, AshvaldAnimationController.ignitionWaveProgress(6, 0.0f, true), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.ignitionWaveProgress(6, 1.0f, true), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.ignitionWaveProgress(6, 1.0f, false), 1e-6f);
        assertEquals(0.0f, AshvaldAnimationController.ignitionWaveProgress(2, 1.0f, false), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.ignitionWaveProgress(2, 1.0f, true), 1e-6f);
        assertTrue(AshvaldAnimationController.ignitionWaveProgress(8, 0.75f, true) > 0.0f);
        assertEquals(0.0f, AshvaldAnimationController.ignitionWaveProgress(0, 1.0f, true), 1e-6f);

        // V3.41: slash/impact frames burn at full emissive for the new moves, and
        // their ignition waves start at the first blade impact (cross rend: the
        // 52t blast) and run only in phase 2.
        assertEquals(1.0f, AshvaldAnimationController.emissiveBoost(11, 0.34f, false), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.emissiveBoost(12, 0.29f, false), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.emissiveBoost(13, 0.47f, true), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.emissiveBoost(14, 0.63f, true), 1e-6f);
        assertTrue(AshvaldAnimationController.emissiveBoost(14, 0.52f, true)
                > AshvaldAnimationController.emissiveBoost(14, 0.45f, true));
        assertTrue(AshvaldAnimationController.emissiveBoost(11, 0.10f, true)
                > AshvaldAnimationController.emissiveBoost(11, 0.10f, false));
        assertEquals(0.0f, AshvaldAnimationController.ignitionWaveProgress(11, 21.0f / 56.0f, true), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.ignitionWaveProgress(11, 1.0f, true), 1e-6f);
        assertEquals(0.0f, AshvaldAnimationController.ignitionWaveProgress(12, 34.0f / 60.0f, true), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.ignitionWaveProgress(12, 1.0f, true), 1e-6f);
        assertEquals(0.0f, AshvaldAnimationController.ignitionWaveProgress(12, 1.0f, false), 1e-6f);
        assertTrue(AshvaldAnimationController.ignitionWaveProgress(13, 0.50f, true) > 0.0f);
        assertEquals(0.0f, AshvaldAnimationController.ignitionWaveProgress(14, 52.0f / 78.0f, true), 1e-6f);
        assertEquals(1.0f, AshvaldAnimationController.ignitionWaveProgress(14, 1.0f, true), 1e-6f);
        assertEquals(0.0f, AshvaldAnimationController.ignitionWaveProgress(14, 1.0f, false), 1e-6f);
    }

    @Test
    void headLookTracksTargetClampedAndZeroesWhenDown() {
        // Boss yaw 0 faces +Z (south). Target straight ahead -> 0.
        assertEquals(0.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 0, 0, 0, 10, 0), 1e-4f);
        // Target 90deg to the side clamps to +/-45.
        assertEquals(-45.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 0, 0, 10, 0, 0), 1e-4f);
        assertEquals(45.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 0, 0, -10, 0, 0), 1e-4f);
        // Diagonal target at -45deg exactly.
        assertEquals(-45.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 0, 0, 10, 10, 2), 1e-4f);
        // Boss yaw 90 faces -X (west): target west is straight ahead.
        assertEquals(0.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(90.0f, 0, 0, -10, 0, 0), 1e-4f);
        // Half-turn target still clamps to the 45 cap (magnitude).
        assertEquals(45.0f, Math.abs(AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 0, 0, 0, -10, 0)), 1e-4f);
        // Down / defeated / coincident / non-finite -> 0.
        assertEquals(0.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 0, 0, 10, 0, 9), 1e-6f);
        assertEquals(0.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 0, 0, 10, 0, 10), 1e-6f);
        assertEquals(0.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 5, 5, 5, 5, 0), 1e-6f);
        assertEquals(0.0f, AshvaldAnimationController.computeHeadLookAtYawDeg(0.0f, 0, 0, Double.NaN, 0, 0), 1e-6f);
    }
}
