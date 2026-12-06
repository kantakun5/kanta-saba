package dev.fugu.companion.client.koma;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.koma.KomaPhysicsEngine.ClashEvent;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.FrameState;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.SoundCue;
import dev.fugu.companion.client.koma.KomaPhysicsEngine.TopPose;
import dev.fugu.companion.client.koma.KomaSnapshot.BattleView;
import dev.fugu.companion.client.koma.KomaSnapshot.ParticipantView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class KomaPhysicsEngineTest {

    private static BattleView twoContenderBattle(long seed, UUID a, UUID b) {
        return new BattleView(seed, "entry-1", 0, 1, 4200, 0, List.of(a, b), List.of(a, b));
    }

    private static List<ParticipantView> participants(UUID... ids) {
        List<ParticipantView> list = new ArrayList<>();
        for (int i = 0; i < ids.length; i++) {
            list.add(new ParticipantView(ids[i], "fugubot" + (i + 1), 1.0f, i == 0 ? "MVP" : "", i, true, "entry-1"));
        }
        return list;
    }

    @Test
    void deterministicSameSeedProducesIdenticalPoses() {
        UUID p1 = new UUID(1L, 1L);
        UUID p2 = new UUID(2L, 2L);
        UUID p3 = new UUID(3L, 3L);
        BattleView bv = new BattleView(777_888_999L, "entry-x", 0, 2, 4200, 0, List.of(p1, p2, p3), List.of(p2, p1, p3));
        List<ParticipantView> parts = participants(p1, p2, p3);

        KomaPhysicsEngine e1 = KomaPhysicsEngine.create(bv, parts);
        KomaPhysicsEngine e2 = KomaPhysicsEngine.create(bv, parts);

        for (float t = 0.0f; t <= 4.3f; t += 0.17f) {
            assertEquals(e1.sample(t, false), e2.sample(t, false));
            assertEquals(e1.sample(t, true), e2.sample(t, true));
        }
    }

    @Test
    void winnerInvariantAndLoserKnockoutAtEndOfBattle() {
        UUID loser1 = new UUID(10L, 1L);
        UUID loser2 = new UUID(10L, 2L);
        UUID champ = new UUID(10L, 3L);
        BattleView bv = new BattleView(12345L, "entry-grand", 0, 1, 4200, 0, List.of(loser1, loser2, champ), List.of(loser1, loser2, champ));
        KomaPhysicsEngine engine = KomaPhysicsEngine.create(bv, participants(loser1, loser2, champ));

        FrameState end = engine.sample(4.20f, false);
        assertEquals("VICTORY", end.subPhase());
        assertEquals(1.0f, end.progress(), 1e-4f);
        assertTrue(end.winnerBannerVisible());
        assertEquals(champ, end.winnerId());
        assertTrue(end.particles().stream().filter(p -> p.confetti()).count() >= 56);

        for (TopPose top : end.tops()) {
            if (top.playerId().equals(champ)) {
                assertTrue(top.winner());
                assertFalse(top.knockedOut());
                assertEquals(0.0f, top.x(), 0.02f);
                assertEquals(0.0f, top.y(), 0.02f);
            } else {
                assertFalse(top.winner());
                assertTrue(top.knockedOut());
                assertTrue(Math.hypot(top.x(), top.y()) > 1.45f);
            }
        }
    }

    @Test
    void midBattleSparksShockwavesAndDualActiveTops() {
        UUID loser = new UUID(20L, 1L);
        UUID winner = new UUID(20L, 2L);
        KomaPhysicsEngine engine = KomaPhysicsEngine.create(twoContenderBattle(42L, loser, winner), participants(loser, winner));
        assertTrue(engine.clashes().size() >= 3);

        // At u = 0.52 (right after the 0.50 clash), both tops are active with sparks & shockwave
        FrameState mid = engine.sample(4.2f * 0.52f, false);
        assertEquals("CLASH", mid.subPhase());
        assertTrue(mid.tops().stream().noneMatch(TopPose::knockedOut));
        assertFalse(mid.particles().isEmpty());
        assertFalse(mid.shockwaves().isEmpty());
        for (TopPose top : mid.tops()) {
            assertFalse(top.trail().isEmpty());
        }
    }

    @Test
    void reduceMotionZeroesShakeAcrossTimeline() {
        UUID p1 = new UUID(30L, 1L);
        UUID p2 = new UUID(30L, 2L);
        KomaPhysicsEngine engine = KomaPhysicsEngine.create(twoContenderBattle(99L, p1, p2), participants(p1, p2));
        for (ClashEvent c : engine.clashes()) {
            FrameState shaken = engine.sample(c.timeSec() + 0.02f, false);
            assertTrue(Math.abs(shaken.shakeX()) > 0f || Math.abs(shaken.shakeY()) > 0f);

            FrameState calm = engine.sample(c.timeSec() + 0.02f, true);
            assertEquals(0.0f, calm.shakeX());
            assertEquals(0.0f, calm.shakeY());
        }
    }

    @Test
    void soundCuesEmitWithoutDuplicatesAndPaletteHasEightDistinctColors() {
        UUID p1 = new UUID(40L, 1L);
        UUID p2 = new UUID(40L, 2L);
        UUID p3 = new UUID(40L, 3L);
        BattleView bv = new BattleView(555L, "e1", 0, 1, 4200, 0, List.of(p1, p2, p3), List.of(p1, p2, p3));
        KomaPhysicsEngine engine = KomaPhysicsEngine.create(bv, participants(p1, p2, p3));

        List<SoundCue> emitted = new ArrayList<>();
        float prev = -0.01f;
        for (int frame = 0; frame <= 260; frame++) {
            float cur = frame / 60.0f;
            emitted.addAll(engine.drainSoundCues(prev, cur));
            prev = cur;
        }
        assertEquals(2, emitted.stream().filter(c -> c == SoundCue.CLASH).count());
        assertEquals(2, emitted.stream().filter(c -> c == SoundCue.KNOCKOUT).count());
        assertEquals(1, emitted.stream().filter(c -> c == SoundCue.VICTORY).count());

        assertEquals(8, KomaPhysicsEngine.KOMA_TEAM_COLORS.length);
        Set<Integer> colors = new HashSet<>();
        for (int c : KomaPhysicsEngine.KOMA_TEAM_COLORS) {
            colors.add(c);
        }
        assertEquals(8, colors.size());
    }

    @Test
    void handlesSingleContenderAndEmptyEliminationOrderGracefully() {
        UUID solo = new UUID(50L, 1L);
        BattleView bv = new BattleView(11L, "solo", 0, 1, 2000, 0, List.of(solo), List.of());
        KomaPhysicsEngine engine = KomaPhysicsEngine.create(bv, participants(solo));
        FrameState end = engine.sample(2.0f, false);
        assertEquals(solo, end.winnerId());
        assertTrue(end.tops().get(0).winner());
    }

    @Test
    void activeTopsMaintainMinimumSeparationWithTwelvePointTrailsAndOuterConfetti() {
        UUID loser = new UUID(60L, 1L);
        UUID winner = new UUID(60L, 2L);
        KomaPhysicsEngine engine = KomaPhysicsEngine.create(
                twoContenderBattle(2026L, loser, winner), participants(loser, winner));

        for (int i = 0; i <= 60; i++) {
            float u = 0.70f * (i / 60.0f);
            FrameState fs = engine.sample(4.2f * u, false);
            assertEquals(2, fs.tops().size());
            TopPose a = fs.tops().get(0);
            TopPose b = fs.tops().get(1);
            assertFalse(a.knockedOut());
            assertFalse(b.knockedOut());
            double dist = Math.hypot(a.x() - b.x(), a.y() - b.y());
            assertTrue(dist >= 0.40f, "tops overlapped at u=" + u + ", dist=" + dist);
            if (i >= 5) {
                assertEquals(12, a.trail().size());
                assertEquals(12, b.trail().size());
            }
        }

        // Verify clash emits 36+ sparks and 2 concentric shockwaves
        ClashEvent firstClash = engine.clashes().get(0);
        FrameState clashFrame = engine.sample(firstClash.timeSec() + 0.05f, false);
        assertTrue(clashFrame.particles().stream().filter(p -> !p.confetti()).count() >= 36);
        assertTrue(clashFrame.shockwaves().size() >= 2);

        // Verify victory confetti (64+) frames the champion in outer ring r = 0.34..0.94
        FrameState victory = engine.sample(4.2f * 0.90f, false);
        long confettiCount = victory.particles().stream().filter(p -> p.confetti()).count();
        assertTrue(confettiCount >= 64);
        victory.particles().stream().filter(p -> p.confetti()).forEach(p -> {
            double r = Math.hypot(p.x(), p.y());
            assertTrue(r >= 0.33 && r <= 0.95, "confetti out of outer ring: r=" + r);
        });
    }
}
