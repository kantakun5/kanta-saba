package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CrazyPackTrackerTest {
    @Test
    void packIdPdcKeyUsesFuguNamespaceInAllConstructors() {
        CrazyPackTracker a = new CrazyPackTracker();
        CrazyPackTracker b = new CrazyPackTracker(null);
        assertEquals("fugu:crazy_pack_id", a.packIdKey().toString());
        assertEquals(a.packIdKey(), b.packIdKey());
    }

    @Test
    void triggersOnlyWhenLastMobInPackDiesAndAggregatesDamage() {
        CrazyPackTracker tracker = new CrazyPackTracker();
        UUID m1 = UUID.randomUUID();
        UUID m2 = UUID.randomUUID();
        UUID m3 = UUID.randomUUID();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        long t0 = 1_000_000L;

        tracker.registerPackIds("pack-1", List.of(m1, m2, m3), t0);
        assertEquals(3, tracker.remainingInPack("pack-1"));

        tracker.recordDamage(m1, p1, "Alice", 20.0, t0 + 100);
        tracker.recordDamage(m2, p2, "Bob", 50.0, t0 + 200);
        tracker.recordDamage(m3, p1, "Alice", 15.0, t0 + 300);

        assertNull(tracker.onMobDeath(m1, p1, "Alice", t0 + 400));
        assertNull(tracker.onMobDeath(m1, p1, "Alice", t0 + 450));
        assertNull(tracker.onMobDeath(m2, p2, "Bob", t0 + 500));

        CrazyPackTracker.PackClearResult cleared =
                tracker.onMobDeath(m3, p1, "Alice", t0 + 600);
        assertNotNull(cleared);
        assertEquals("pack-1", cleared.packId());
        assertEquals(2, cleared.contributors().size());
        assertEquals(p2, cleared.contributors().get(0).playerId());
        assertEquals(50.0, cleared.contributors().get(0).damage());
        assertEquals(p1, cleared.contributors().get(1).playerId());
        assertEquals(35.0, cleared.contributors().get(1).damage());
        assertEquals(0, tracker.activePackCount());
    }

    @Test
    void despawnedMobsDoNotLockPackForever() {
        CrazyPackTracker tracker = new CrazyPackTracker();
        UUID m1 = UUID.randomUUID();
        UUID m2 = UUID.randomUUID();
        UUID p1 = UUID.randomUUID();
        long t0 = 1_000_000L;

        tracker.registerPackIds("pack-despawn", List.of(m1, m2), t0);
        tracker.recordDamage(m1, p1, "Alice", 30.0, t0 + 10);
        assertNull(tracker.onMobDeath(m1, p1, "Alice", t0 + 20));

        // m2 despawns later -> pack still clears with Alice's earned contribution!
        CrazyPackTracker.PackClearResult cleared = tracker.onMobRemoved(m2, t0 + 30);
        assertNotNull(cleared);
        assertEquals("pack-despawn", cleared.packId());
        assertEquals(1, cleared.contributors().size());
        assertEquals(0, tracker.activePackCount());
    }

    @Test
    void untouchedDespawnDoesNotTriggerBattle() {
        CrazyPackTracker tracker = new CrazyPackTracker();
        UUID m1 = UUID.randomUUID();
        long t0 = 1_000_000L;

        tracker.registerPackIds("pack-untouched", List.of(m1), t0);
        assertNull(tracker.onMobRemoved(m1, t0 + 50));
        assertEquals(0, tracker.activePackCount());
    }

    @Test
    void entityTransformTransfersTrackingToNewUuid() {
        CrazyPackTracker tracker = new CrazyPackTracker();
        UUID oldZombie = UUID.randomUUID();
        UUID newDrowned = UUID.randomUUID();
        UUID p1 = UUID.randomUUID();
        long t0 = 1_000_000L;

        tracker.registerPackIds("pack-transform", List.of(oldZombie), t0);
        assertEquals("pack-transform", tracker.onMobTransformed(oldZombie, newDrowned, t0 + 10));

        assertNull(tracker.onMobDeath(oldZombie, p1, "Alice", t0 + 20));
        tracker.recordDamage(newDrowned, p1, "Alice", 20.0, t0 + 30);
        CrazyPackTracker.PackClearResult cleared =
                tracker.onMobDeath(newDrowned, p1, "Alice", t0 + 40);
        assertNotNull(cleared);
        assertEquals("pack-transform", cleared.packId());
    }

    @Test
    void fallbackKillerUsedWhenNoDamageRecorded() {
        CrazyPackTracker tracker = new CrazyPackTracker();
        UUID m1 = UUID.randomUUID();
        UUID killer = UUID.randomUUID();
        long t0 = 2_000_000L;

        tracker.registerPackIds("pack-one-hit", List.of(m1), t0);
        CrazyPackTracker.PackClearResult cleared =
                tracker.onMobDeath(m1, killer, "OnePunch", t0 + 50);
        assertNotNull(cleared);
        assertEquals(1, cleared.contributors().size());
        assertEquals(killer, cleared.contributors().get(0).playerId());
    }

    @Test
    void expiredPacksPurgedAfterFifteenMinutes() {
        CrazyPackTracker tracker = new CrazyPackTracker();
        UUID m1 = UUID.randomUUID();
        UUID p1 = UUID.randomUUID();
        long t0 = 1_000_000L;

        tracker.registerPackIds("pack-old", List.of(m1), t0);
        long afterTtl = t0 + CrazyPackTracker.PACK_TTL_MS + 1;
        assertNull(tracker.onMobDeath(m1, p1, "Alice", afterTtl));
        assertEquals(0, tracker.activePackCount());
    }

    @Test
    void activePacksSweepsExpiredAndReturnsImmutableAliveSnapshots() {
        CrazyPackTracker tracker = new CrazyPackTracker();
        UUID m1 = UUID.randomUUID();
        UUID m2 = UUID.randomUUID();
        UUID mOld = UUID.randomUUID();
        long t0 = 1_000_000L;

        tracker.registerPackIds("pack-old", List.of(mOld), t0);
        tracker.registerPackIds("pack-live", List.of(m1, m2), t0 + 5_000L);

        long checkAt = t0 + CrazyPackTracker.PACK_TTL_MS + 100L;
        List<CrazyPackTracker.ActivePackSnapshot> active = tracker.activePacks(checkAt);
        assertEquals(1, active.size());
        assertEquals("pack-live", active.get(0).packId());
        assertEquals(t0 + 5_000L, active.get(0).createdAtMs());
        assertEquals(t0 + 5_000L + CrazyPackTracker.PACK_TTL_MS, active.get(0).expiresAtMs());
        assertEquals(2, active.get(0).aliveMobIds().size());
    }
}
