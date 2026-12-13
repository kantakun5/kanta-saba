package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class BossRenderClientStateTest {

    private static BossRenderSnapshot snap(
            UUID id,
            double x,
            float yawDeg,
            double hp,
            float shake,
            int eventSeq) {
        return new BossRenderSnapshot(
                true,
                id,
                "ashvald",
                "灰燼の覇王・アシュヴァルド",
                "★★★★★ 絶望",
                x,
                64.0,
                0.0,
                yawDeg,
                3.0f,
                hp,
                10000.0,
                hp <= 5500.0 ? 2 : 1,
                BossRenderSnapshot.MOTION_DELAYED_CLEAVE,
                200,
                1800,
                x + 4.0,
                64.0,
                0.0,
                shake,
                hp <= 5500.0 ? BossRenderSnapshot.FLAG_MOLTEN_IGNITED : 0,
                eventSeq);
    }

    @Test
    void awakeningWaitsForServerIgnitionEvenWhenTheClipAdvancesLocally() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();
        for (int flags : new int[] {0, BossRenderSnapshot.FLAG_MOLTEN_IGNITED}) {
            var frame = new BossRenderSnapshot(true, id, "ashvald", "アシュヴァルド", "溶鉄覚醒",
                    0, 64, 0, 0, 0, 5100, 10000, 2, BossRenderSnapshot.MOTION_PHASE2_IGNITE,
                    flags == 0 ? 900 : 1000, 2600, 0, 64, 0, 0, flags, flags + 1);
            state.acceptSnapshot(frame, 1000 + flags * 200L);
            var sample = state.sample(1150 + flags * 200L).orElseThrow();
            assertEquals(2, sample.phase());
            assertEquals(flags != 0, sample.moltenIgnited());
        }
    }

    @Test
    void interpolatesPositionAndShortestAngleYawSmoothly() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();

        state.acceptSnapshot(snap(id, 0.0, 350.0f, 10000.0, 0.0f, 1), 1_000L);
        state.acceptSnapshot(snap(id, 10.0, 10.0f, 10000.0, 0.0f, 2), 1_100L);

        var mid = state.sample(1_150L).orElseThrow();
        assertEquals(5.0, mid.renderX(), 1e-3);
        // Shortest path from 350 deg -> 10 deg passes through 0 deg
        assertEquals(0.0f, mid.renderYawDeg(), 1e-2f);
        assertTrue(state.shouldSuppressWorldEntity(id));
        assertFalse(state.shouldSuppressWorldEntity(UUID.randomUUID()));
    }

    @Test
    void tracksSoulslikeTrailHpAndCumulativeRecentDamageWindow() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();

        state.acceptSnapshot(snap(id, 0.0, 0.0f, 10000.0, 0.0f, 1), 1_000L);
        state.acceptSnapshot(snap(id, 0.0, 0.0f, 9200.0, 0.0f, 2), 1_200L);
        state.acceptSnapshot(snap(id, 0.0, 0.0f, 8500.0, 0.0f, 3), 2_000L);

        // During hold window, trailHp stays elevated and recentDamage is 800 + 700 = 1500
        var duringHold = state.sample(2_200L).orElseThrow();
        assertEquals(1500.0, duringHold.recentDamage(), 1e-3);
        assertTrue(duringHold.trailHp() > duringHold.currentHp());

        // After hold expires, trailHp decays toward currentHp
        var decaying = state.sample(3_000L).orElseThrow();
        assertTrue(decaying.trailHp() < duringHold.trailHp());
        assertTrue(decaying.trailHp() >= 8500.0);

        // After 3.5s from last hit (2000 + 3600 = 5600), recentDamage resets to 0
        var expired = state.sample(5_600L).orElseThrow();
        assertEquals(0.0, expired.recentDamage(), 1e-6);
        assertEquals(8500.0, expired.trailHp(), 1e-3);
    }

    @Test
    void decaysCameraShakeWithDistanceAndReduceMotionAndClearsCleanly() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();

        state.acceptSnapshot(snap(id, 0.0, 0.0f, 10000.0, 1.0f, 10), 5_000L);

        float fullClose = state.currentCameraShake(5_000L, 4.0, false);
        float reducedClose = state.currentCameraShake(5_000L, 4.0, true);
        float far = state.currentCameraShake(5_000L, 28.0, false);
        float outOfRange = state.currentCameraShake(5_000L, 60.0, false);
        float decayed = state.currentCameraShake(5_800L, 4.0, false);

        assertEquals(1.0f, fullClose, 1e-4f);
        assertEquals(0.25f, reducedClose, 1e-4f);
        assertTrue(far > 0.0f && far < fullClose);
        assertEquals(0.0f, outOfRange, 1e-6f);
        assertEquals(0.0f, decayed, 1e-6f);

        state.clear();
        assertFalse(state.isActive());
        assertFalse(state.shouldSuppressWorldEntity(id));
        assertTrue(state.sample(5_000L).isEmpty());
        assertEquals(0.0f, state.currentCameraShake(5_000L, 4.0, false), 1e-6f);
    }
}
