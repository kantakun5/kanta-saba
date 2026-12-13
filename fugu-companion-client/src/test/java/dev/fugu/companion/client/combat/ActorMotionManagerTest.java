package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.ActorMotionManager.ActorSample;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.BoneKeyframe;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Easing;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionPoseBlender;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.CameraSample;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import dev.fugu.companion.client.combat.motion.MotionTimelineLibrary;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

final class ActorMotionManagerTest {
    private static final long NANOS_PER_FRAME_60 = 1_000_000_000L / 60L;

    private static MotionTimeline testClip(
            String id,
            int totalFrames,
            List<HitboxEvent> hitboxes,
            List<CutinEvent> cutins) {
        return new MotionTimeline(
                1,
                id,
                "Test",
                "hunter",
                60,
                totalFrames,
                "DIAMOND_SWORD",
                List.of(0, totalFrames),
                Map.of(
                        "rightArm",
                        List.of(
                                new BoneKeyframe(0, Vec3f.ZERO, Vec3f.ZERO, Easing.LINEAR),
                                new BoneKeyframe(
                                        totalFrames,
                                        new Vec3f(0.1f, 0.2f, 0.3f),
                                        new Vec3f(-90f, 0f, 0f),
                                        Easing.LINEAR))),
                List.of(),
                List.of(),
                hitboxes,
                List.of(),
                cutins,
                List.of());
    }

    private static void advanceFrames(AtomicLong clock, double frames) {
        clock.addAndGet(Math.round(frames * (1_000_000_000.0 / 60.0)));
    }

    @Test
    void advancesAt60FpsRespectsSpeedAndBlendsOutLastFourFrames() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        ActorMotionManager manager = new ActorMotionManager(clock::get);
        UUID actor = UUID.randomUUID();
        MotionTimeline clip = testClip("blend_clip", 20, List.of(), List.of());

        manager.play(actor, clip, 1.0f, 0);
        ActorSample start = manager.sample(actor).orElseThrow();
        assertEquals(0.0, start.currentFrame(), 1e-4);
        assertEquals(1.0f, start.blendWeight(), 1e-5f);
        assertFalse(start.inHitstop());
        assertEquals(0.0f, start.hitstopJitterX(), 1e-6f);

        // Frame 16: start of 4-frame blend-out window -> still 1.0
        advanceFrames(clock, 16.0);
        ActorSample at16 = manager.sample(actor).orElseThrow();
        assertEquals(16.0, at16.currentFrame(), 0.05);
        assertEquals(1.0f, at16.blendWeight(), 0.02f);

        // Frame 18: midpoint of final 4 frames -> 0.5
        advanceFrames(clock, 2.0);
        ActorSample at18 = manager.sample(actor).orElseThrow();
        assertEquals(18.0, at18.currentFrame(), 0.05);
        assertEquals(0.5f, at18.blendWeight(), 0.02f);

        // Frame 19: smoothstep(0.25) = 0.15625
        advanceFrames(clock, 1.0);
        ActorSample at19 = manager.sample(actor).orElseThrow();
        assertEquals(19.0, at19.currentFrame(), 0.05);
        assertEquals(0.15625f, at19.blendWeight(), 0.02f);

        // Frame 20+: clip finished -> empty
        advanceFrames(clock, 1.1);
        assertTrue(manager.sample(actor).isEmpty());
        assertEquals(0, manager.activeActorCount());
    }

    @Test
    void autoTriggersHitboxHitstopOnceAndSupportsManualTriggerHitstop() {
        AtomicLong clock = new AtomicLong(5_000_000L);
        ActorMotionManager manager = new ActorMotionManager(clock::get);
        UUID actor = UUID.randomUUID();
        MotionTimeline clip =
                testClip(
                        "hitstop_clip",
                        30,
                        List.of(
                                new HitboxEvent(
                                        "hb1", 10.0, 14.0, "box", Vec3f.ZERO, Vec3f.ONE, 4)),
                        List.of());

        manager.play(actor, clip, 1.0f, 4);

        // Advance to frame 10 -> crosses hitbox startFrame, triggers 4F hitstop
        advanceFrames(clock, 10.0);
        ActorSample onImpact = manager.sample(actor).orElseThrow();
        assertEquals(10.0, onImpact.currentFrame(), 0.05);
        assertTrue(onImpact.inHitstop());
        assertNotEquals(0.0f, onImpact.hitstopJitterX());

        // Advance 2 frames -> still frozen at frame 10
        advanceFrames(clock, 2.0);
        ActorSample frozen = manager.sample(actor).orElseThrow();
        assertEquals(10.0, frozen.currentFrame(), 0.05);
        assertTrue(frozen.inHitstop());

        // Advance 3 frames -> 2F finishes freeze, 1F advances with post-hitstop release-snap (> 11.0)
        advanceFrames(clock, 3.0);
        ActorSample resumed = manager.sample(actor).orElseThrow();
        assertFalse(resumed.inHitstop());
        assertTrue(resumed.currentFrame() > 11.10 && resumed.currentFrame() < 11.35, "release snap: " + resumed.currentFrame());
        assertEquals(0.0f, resumed.hitstopJitterX(), 1e-6f);
        double pausedFrame = resumed.currentFrame();

        // Manual triggerHitstop freezes immediately
        manager.triggerHitstop(actor, 3);
        ActorSample manualFreeze0 = manager.sample(actor).orElseThrow();
        assertTrue(manualFreeze0.inHitstop());
        assertEquals(pausedFrame, manualFreeze0.currentFrame(), 1e-5);
        assertNotEquals(0.0f, manualFreeze0.hitstopJitterX());

        advanceFrames(clock, 2.0);
        ActorSample manualFreeze1 = manager.sample(actor).orElseThrow();
        assertTrue(manualFreeze1.inHitstop());
        assertEquals(pausedFrame, manualFreeze1.currentFrame(), 1e-5);

        advanceFrames(clock, 2.0);
        ActorSample manualResume = manager.sample(actor).orElseThrow();
        assertFalse(manualResume.inHitstop());
        assertTrue(manualResume.currentFrame() > pausedFrame + 1.10 && manualResume.currentFrame() < pausedFrame + 1.35);
    }

    @Test
    void honorsNumericServerPacketHitstopFramesAndMultiHitScaling() {
        MotionTimeline singleHitClip =
                testClip(
                        "server_hitstop_clip",
                        40,
                        List.of(
                                new HitboxEvent(
                                        "hb1", 10.0, 14.0, "box", Vec3f.ZERO, Vec3f.ONE, 4)),
                        List.of());

        // Server sends 9F (e.g. plunge) -> freezes for 9F, NOT clip's 4F
        AtomicLong clock9 = new AtomicLong(2_000_000L);
        ActorMotionManager mgr9 = new ActorMotionManager(clock9::get);
        UUID a9 = UUID.randomUUID();
        mgr9.play(a9, singleHitClip, 1.0f, 9);
        advanceFrames(clock9, 10.0);
        assertTrue(mgr9.sample(a9).orElseThrow().inHitstop());
        advanceFrames(clock9, 6.0);
        ActorSample stillFrozenAt6 = mgr9.sample(a9).orElseThrow();
        assertTrue(stillFrozenAt6.inHitstop(), "packetHitstopFrames=9 must stay frozen after 6F");
        assertEquals(10.0, stillFrozenAt6.currentFrame(), 0.05);
        advanceFrames(clock9, 4.0);
        ActorSample resumedAfter9 = mgr9.sample(a9).orElseThrow();
        assertFalse(resumedAfter9.inHitstop(), "packetHitstopFrames=9 must unfreeze after 10F");
        assertTrue(resumedAfter9.currentFrame() > 11.10 && resumedAfter9.currentFrame() < 11.35);

        // Server sends 2F (e.g. light basic_1) -> freezes for 2F, NOT clip's 4F
        AtomicLong clock2 = new AtomicLong(3_000_000L);
        ActorMotionManager mgr2 = new ActorMotionManager(clock2::get);
        UUID a2 = UUID.randomUUID();
        mgr2.play(a2, singleHitClip, 1.0f, 2);
        advanceFrames(clock2, 10.0);
        assertTrue(mgr2.sample(a2).orElseThrow().inHitstop());
        advanceFrames(clock2, 1.0);
        assertTrue(mgr2.sample(a2).orElseThrow().inHitstop(), "packetHitstopFrames=2 still frozen at 1F");
        advanceFrames(clock2, 2.0);
        ActorSample resumedAfter2 = mgr2.sample(a2).orElseThrow();
        assertFalse(resumedAfter2.inHitstop(), "packetHitstopFrames=2 must unfreeze by 3F");
        assertTrue(resumedAfter2.currentFrame() > 11.10 && resumedAfter2.currentFrame() < 11.35);

        // Server sends 0F (air swing / miss) -> zero hitstop freeze
        AtomicLong clock0 = new AtomicLong(4_000_000L);
        ActorMotionManager mgr0 = new ActorMotionManager(clock0::get);
        UUID a0 = UUID.randomUUID();
        mgr0.play(a0, singleHitClip, 1.0f, 0);
        advanceFrames(clock0, 12.0);
        ActorSample noFreeze = mgr0.sample(a0).orElseThrow();
        assertFalse(noFreeze.inHitstop());
        assertEquals(12.0, noFreeze.currentFrame(), 0.08);

        // Multi-hit clip (hb1=3, hb2=9) with packetHitstopFrames=9 scales hb1 to 3F and hb2 to 9F
        MotionTimeline multiHitClip =
                testClip(
                        "multi_hit_clip",
                        50,
                        List.of(
                                new HitboxEvent("hb1", 5.0, 7.0, "box", Vec3f.ZERO, Vec3f.ONE, 3),
                                new HitboxEvent("hb2", 15.0, 18.0, "box", Vec3f.ZERO, Vec3f.ONE, 9)),
                        List.of());
        AtomicLong clockMulti = new AtomicLong(5_000_000L);
        ActorMotionManager mgrMulti = new ActorMotionManager(clockMulti::get);
        UUID aMulti = UUID.randomUUID();
        mgrMulti.play(aMulti, multiHitClip, 1.0f, 9);
        advanceFrames(clockMulti, 5.02);
        ActorSample hit1Freeze = mgrMulti.sample(aMulti).orElseThrow();
        assertTrue(hit1Freeze.inHitstop(), "First hitbox at 5F must trigger hitstop");
        assertEquals(5.0, hit1Freeze.currentFrame(), 0.05);
        advanceFrames(clockMulti, 2.0);
        assertTrue(mgrMulti.sample(aMulti).orElseThrow().inHitstop(), "First hitbox (3F) still frozen at 2F");
        advanceFrames(clockMulti, 2.0);
        ActorSample afterFirstHit = mgrMulti.sample(aMulti).orElseThrow();
        assertFalse(afterFirstHit.inHitstop(), "Lighter first hitbox (3/9 * 9 = 3F) must unfreeze by 4F");
        assertTrue(afterFirstHit.currentFrame() > 6.10 && afterFirstHit.currentFrame() < 6.35);
        // Advance to hb2 (frame 15) -> peak hitbox freezes for full 9F
        advanceFrames(clockMulti, 8.5);
        ActorSample hit2Freeze = mgrMulti.sample(aMulti).orElseThrow();
        assertTrue(hit2Freeze.inHitstop(), "Peak second hitbox at 15F must trigger hitstop");
        assertEquals(15.0, hit2Freeze.currentFrame(), 0.05);
        advanceFrames(clockMulti, 6.0);
        assertTrue(mgrMulti.sample(aMulti).orElseThrow().inHitstop(), "Peak second hitbox (9F) still frozen at 6F");
        advanceFrames(clockMulti, 4.0);
        ActorSample afterSecondHit = mgrMulti.sample(aMulti).orElseThrow();
        assertFalse(afterSecondHit.inHitstop(), "Peak second hitbox (9F) must unfreeze by 10F");
        assertTrue(afterSecondHit.currentFrame() > 16.10 && afterSecondHit.currentFrame() < 16.65, "got: " + afterSecondHit.currentFrame());
    }

    @Test
    void respectsCutinTimeScaleAndStopClearPruneAndEviction() {
        AtomicLong clock = new AtomicLong(10_000_000L);
        ActorMotionManager manager = new ActorMotionManager(clock::get);
        UUID cutinActor = UUID.randomUUID();
        MotionTimeline slowClip =
                testClip(
                        "cutin_clip",
                        30,
                        List.of(),
                        List.of(
                                new CutinEvent(
                                        "c1", 0.0, 10.0, "ULT", "SUB", 0.14f, "#FFB830", 0.5f, "")));

        manager.play(cutinActor, slowClip, 1.0f, 0);
        // 10 real frames at 0.5x timeScale -> ~5 frames
        advanceFrames(clock, 10.0);
        ActorSample slowed = manager.sample(cutinActor).orElseThrow();
        assertEquals(5.0, slowed.currentFrame(), 0.25);

        // Stop & clear
        manager.stop(cutinActor);
        assertTrue(manager.sample(cutinActor).isEmpty());

        // Eviction at MAX_CONCURRENT_ACTORS = 64
        MotionTimeline normalClip = testClip("normal", 60, List.of(), List.of());
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < ActorMotionManager.MAX_CONCURRENT_ACTORS + 1; i++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            clock.addAndGet(NANOS_PER_FRAME_60 / 10);
            manager.play(id, normalClip, 1.0f, 0);
        }
        assertEquals(ActorMotionManager.MAX_CONCURRENT_ACTORS, manager.activeActorCount());
        assertFalse(manager.activeActorIds().contains(ids.get(0)));
        assertTrue(manager.activeActorIds().contains(ids.get(ids.size() - 1)));

        // Prune expired after clip duration
        advanceFrames(clock, 120.0);
        manager.pruneExpired(clock.get());
        assertEquals(0, manager.activeActorCount());

        manager.play(ids.get(0), normalClip, 1.0f, 0);
        assertEquals(1, manager.activeActorCount());
        manager.clear();
        assertEquals(0, manager.activeActorCount());
    }

    @Test
    void bundledClipIdsContainsAll108IncludingHuntersEighteen() {
        assertEquals(108, MotionTimelineLibrary.BUNDLED_CLIP_IDS.size());
        assertEquals(MotionTimelineLibrary.BUNDLED_CLIP_IDS, MotionTimelineLibrary.BUNDLED_IDS);
        List<String> hunterEighteen =
                List.of(
                        "hunter_basic_1",
                        "hunter_basic_2",
                        "hunter_basic_3",
                        "hunter_heavy",
                        "hunter_heavy_combo",
                        "hunter_dodge",
                        "hunter_just_dodge",
                        "hunter_dash_attack",
                        "hunter_plunge",
                        "hunter_rapid",
                        "hunter_trap",
                        "hunter_mark",
                        "hunter_backstep",
                        "hunter_rain",
                        "hunter_net",
                        "hunter_blast",
                        "hunter_ult",
                        "hunter_ult_evolved");
        assertEquals(hunterEighteen, MotionTimelineLibrary.BUNDLED_CLIP_IDS.subList(0, 18));
        MotionTimelineLibrary lib = new MotionTimelineLibrary();
        for (String id : hunterEighteen) {
            assertTrue(lib.get(id).isPresent(), "Missing bundled hunter clip: " + id);
        }
    }

    @Test
    void crossFadesFromIdlePoseAndComboFollowUpWithStartFrameSkip() {
        AtomicLong clock = new AtomicLong(50_000_000L);
        ActorMotionManager manager = new ActorMotionManager(clock::get);
        UUID actor = UUID.randomUUID();

        MotionTimeline basic1 =
                new MotionTimeline(
                        1,
                        "warrior_basic_1",
                        "B1",
                        "warrior",
                        60,
                        24,
                        "DIAMOND_SWORD",
                        List.of(0, 24),
                        Map.of(
                                "rightArm",
                                List.of(
                                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(-80f, 0f, 0f), Easing.LINEAR),
                                        new BoneKeyframe(24, Vec3f.ZERO, new Vec3f(-80f, 0f, 0f), Easing.LINEAR))),
                        List.of(),
                        List.of(),
                        List.of(new HitboxEvent("hb", 8.0, 12.0, "box", Vec3f.ZERO, Vec3f.ONE, 2)),
                        List.of(),
                        List.of(),
                        List.of());
        MotionTimeline basic2 =
                new MotionTimeline(
                        1,
                        "warrior_basic_2",
                        "B2",
                        "warrior",
                        60,
                        24,
                        "DIAMOND_SWORD",
                        List.of(0, 24),
                        Map.of(
                                "rightArm",
                                List.of(
                                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(40f, 0f, 0f), Easing.LINEAR),
                                        new BoneKeyframe(24, Vec3f.ZERO, new Vec3f(40f, 0f, 0f), Easing.LINEAR))),
                        List.of(),
                        List.of(),
                        List.of(new HitboxEvent("hb", 6.0, 10.0, "box", Vec3f.ZERO, Vec3f.ONE, 2)),
                        List.of(),
                        List.of(),
                        List.of());
        MotionTimeline dodge =
                new MotionTimeline(
                        1,
                        "warrior_dodge",
                        "Dodge",
                        "warrior",
                        60,
                        18,
                        "DIAMOND_SWORD",
                        List.of(0, 18),
                        Map.of(
                                "rightArm",
                                List.of(
                                        new BoneKeyframe(0, Vec3f.ZERO, new Vec3f(10f, 0f, 0f), Easing.LINEAR),
                                        new BoneKeyframe(18, Vec3f.ZERO, new Vec3f(10f, 0f, 0f), Easing.LINEAR))),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of());

        // Idle-to-clip blend-in from explicit fromPose over DEFAULT_BLEND_IN_FRAMES (3.5)
        EvaluatedFrame idlePose =
                new EvaluatedFrame(
                        0.0,
                        Map.of("rightArm", new BonePose(Vec3f.ZERO, new Vec3f(20f, 0f, 0f))),
                        List.of(),
                        List.of(),
                        List.of(),
                        CameraSample.ZERO,
                        false,
                        List.of());
        manager.play(actor, basic1, 1.0f, 0, List.of(), idlePose, false);
        ActorSample startFromIdle = manager.sample(actor).orElseThrow();
        assertEquals(0.0, startFromIdle.currentFrame(), 1e-5);
        assertEquals(20.0f, startFromIdle.frame().bone("rightArm").rot().x(), 1e-3f);

        advanceFrames(clock, MotionPoseBlender.DEFAULT_BLEND_IN_FRAMES);
        ActorSample settledIdleBlend = manager.sample(actor).orElseThrow();
        assertEquals(-80.0f, settledIdleBlend.frame().bone("rightArm").rot().x(), 1e-2f);

        // Combo transition basic_1 -> basic_2 auto-captures previous pose & skips entry frames
        advanceFrames(clock, 4.0);
        manager.play(actor, basic2, 1.0f, 0);
        ActorSample comboEntry = manager.sample(actor).orElseThrow();
        assertEquals(MotionPoseBlender.comboEntryStartFrame(basic2), comboEntry.currentFrame(), 1e-4);
        assertTrue(comboEntry.currentFrame() > 2.0);
        assertEquals(-80.0f, comboEntry.frame().bone("rightArm").rot().x(), 1e-2f);

        advanceFrames(clock, MotionPoseBlender.COMBO_BLEND_IN_FRAMES * 0.5);
        ActorSample comboMid = manager.sample(actor).orElseThrow();
        float midRot = comboMid.frame().bone("rightArm").rot().x();
        assertTrue(midRot > -80.0f && midRot < 40.0f, "Expected mid cross-fade rot, got " + midRot);

        advanceFrames(clock, MotionPoseBlender.COMBO_BLEND_IN_FRAMES * 0.6);
        ActorSample comboSettled = manager.sample(actor).orElseThrow();
        assertEquals(40.0f, comboSettled.frame().bone("rightArm").rot().x(), 1e-2f);

        // Dodge transition is NOT a combo follow-up: starts at frame 0 while cross-fading from 40 deg
        manager.play(actor, dodge, 1.0f, 0);
        ActorSample dodgeEntry = manager.sample(actor).orElseThrow();
        assertEquals(0.0, dodgeEntry.currentFrame(), 1e-5);
        assertEquals(40.0f, dodgeEntry.frame().bone("rightArm").rot().x(), 1e-2f);
    }

    @Test
    void asymmetricHitstopDecaysJitterAndAppliesReleaseSnapAcceleration() {
        AtomicLong clock = new AtomicLong(70_000_000L);
        ActorMotionManager manager = new ActorMotionManager(clock::get);
        UUID actor = UUID.randomUUID();
        MotionTimeline clip =
                testClip(
                        "asymmetric_hs",
                        40,
                        List.of(new HitboxEvent("hb", 8.0, 11.0, "box", Vec3f.ZERO, Vec3f.ONE, 9)),
                        List.of());
        manager.play(actor, clip, 1.0f, 9);
        advanceFrames(clock, 8.0);

        double maxEarlyJitter = 0.0;
        for (int i = 0; i < 6; i++) {
            clock.addAndGet(NANOS_PER_FRAME_60 / 6);
            ActorSample s = manager.sample(actor).orElseThrow();
            assertTrue(s.inHitstop());
            assertNotEquals(0.0f, s.hitstopJitterX());
            maxEarlyJitter = Math.max(maxEarlyJitter, Math.abs(s.hitstopJitterX()));
        }
        // Jump near end of 9F hitstop (frame 8.5 of 9.0 hitstop) and sample jitter bound
        advanceFrames(clock, 7.5);
        double maxLateJitter = 0.0;
        for (int i = 0; i < 6; i++) {
            clock.addAndGet(NANOS_PER_FRAME_60 / 12);
            ActorSample s = manager.sample(actor).orElseThrow();
            assertTrue(s.inHitstop());
            assertNotEquals(0.0f, s.hitstopJitterX());
            maxLateJitter = Math.max(maxLateJitter, Math.abs(s.hitstopJitterX()));
        }
        assertTrue(
                maxLateJitter < maxEarlyJitter * 0.35,
                "Expected late hitstop jitter " + maxLateJitter + " << early " + maxEarlyJitter);

        // Unfreeze and advance 2 frames: release-snap accelerates (> 2.0 frames in 2.0 real frames)
        advanceFrames(clock, 2.5);
        ActorSample afterRelease = manager.sample(actor).orElseThrow();
        assertFalse(afterRelease.inHitstop());
        assertEquals(0.0f, afterRelease.hitstopJitterX(), 1e-6f);
        assertTrue(afterRelease.currentFrame() > 10.2, "Expected accelerated frame > 10.2, got " + afterRelease.currentFrame());
    }

    @Test
    void estimatesRemainingActiveMsUntilPostHitboxRecovery() {
        AtomicLong clock = new AtomicLong(90_000_000L);
        ActorMotionManager manager = new ActorMotionManager(clock::get);
        UUID actor = UUID.randomUUID();
        assertTrue(manager.estimateRemainingActiveMs(actor).isEmpty());

        MotionTimeline clip =
                testClip(
                        "recovery_check",
                        30,
                        List.of(new HitboxEvent("hb", 6.0, 12.0, "box", Vec3f.ZERO, Vec3f.ONE, 3)),
                        List.of());
        manager.play(actor, clip, 1.0f, 3);

        // At frame 0: 12 frames = 200ms until post-hitbox recovery
        assertEquals(200L, manager.estimateRemainingActiveMs(actor).orElseThrow());

        // At frame 6 (impact triggers 3F hitstop): 6 remaining clip frames + 3 hitstop frames = 150ms
        advanceFrames(clock, 6.0);
        long atImpactMs = manager.estimateRemainingActiveMs(actor).orElseThrow();
        assertTrue(atImpactMs >= 140L && atImpactMs <= 165L, "Expected ~150ms at impact, got " + atImpactMs);

        // Advance past hitbox endFrame (12): already in recovery -> 0ms
        advanceFrames(clock, 12.0);
        assertEquals(0L, manager.estimateRemainingActiveMs(actor).orElseThrow());

        // Clip without hitboxes returns 0ms immediately while playing
        MotionTimeline noHitbox = testClip("no_hb", 20, List.of(), List.of());
        manager.play(actor, noHitbox, 1.0f, 0);
        assertEquals(0L, manager.estimateRemainingActiveMs(actor).orElseThrow());
    }
}
