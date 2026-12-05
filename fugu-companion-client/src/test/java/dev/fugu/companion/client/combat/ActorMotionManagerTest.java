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

        // Frame 19: 0.25
        advanceFrames(clock, 1.0);
        ActorSample at19 = manager.sample(actor).orElseThrow();
        assertEquals(19.0, at19.currentFrame(), 0.05);
        assertEquals(0.25f, at19.blendWeight(), 0.02f);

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

        manager.play(actor, clip, 1.0f, 2);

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

        // Advance 3 frames -> 2F finishes freeze, 1F advances to frame 11 (does not re-trigger)
        advanceFrames(clock, 3.0);
        ActorSample resumed = manager.sample(actor).orElseThrow();
        assertFalse(resumed.inHitstop());
        assertEquals(11.0, resumed.currentFrame(), 0.08);
        assertEquals(0.0f, resumed.hitstopJitterX(), 1e-6f);

        // Manual triggerHitstop freezes immediately
        manager.triggerHitstop(actor, 3);
        ActorSample manualFreeze0 = manager.sample(actor).orElseThrow();
        assertTrue(manualFreeze0.inHitstop());
        assertEquals(11.0, manualFreeze0.currentFrame(), 0.08);
        assertNotEquals(0.0f, manualFreeze0.hitstopJitterX());

        advanceFrames(clock, 2.0);
        ActorSample manualFreeze1 = manager.sample(actor).orElseThrow();
        assertTrue(manualFreeze1.inHitstop());
        assertEquals(11.0, manualFreeze1.currentFrame(), 0.08);

        advanceFrames(clock, 2.0);
        ActorSample manualResume = manager.sample(actor).orElseThrow();
        assertFalse(manualResume.inHitstop());
        assertEquals(12.0, manualResume.currentFrame(), 0.08);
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
    void bundledClipIdsContainsAllNinetySixIncludingHuntersSixteen() {
        assertEquals(96, MotionTimelineLibrary.BUNDLED_CLIP_IDS.size());
        assertEquals(MotionTimelineLibrary.BUNDLED_CLIP_IDS, MotionTimelineLibrary.BUNDLED_IDS);
        List<String> hunterSixteen =
                List.of(
                        "hunter_basic_1",
                        "hunter_basic_2",
                        "hunter_basic_3",
                        "hunter_heavy",
                        "hunter_heavy_combo",
                        "hunter_dodge",
                        "hunter_just_dodge",
                        "hunter_rapid",
                        "hunter_trap",
                        "hunter_mark",
                        "hunter_backstep",
                        "hunter_rain",
                        "hunter_net",
                        "hunter_blast",
                        "hunter_ult",
                        "hunter_ult_evolved");
        assertEquals(hunterSixteen, MotionTimelineLibrary.BUNDLED_CLIP_IDS.subList(0, 16));
        MotionTimelineLibrary lib = new MotionTimelineLibrary();
        for (String id : hunterSixteen) {
            assertTrue(lib.get(id).isPresent(), "Missing bundled hunter clip: " + id);
        }
    }
}
