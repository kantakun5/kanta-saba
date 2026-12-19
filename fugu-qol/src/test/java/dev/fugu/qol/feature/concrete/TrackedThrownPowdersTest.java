package dev.fugu.qol.feature.concrete;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TrackedThrownPowdersTest {

    private static TrackedThrownPowders.Entry entry(UUID thrower, long gen, long tick) {
        return new TrackedThrownPowders.Entry(thrower, UUID.randomUUID(), gen, tick);
    }

    @Test
    void perPlayerCapIs32() {
        var tracker = new TrackedThrownPowders();
        UUID player = UUID.randomUUID();
        for (int i = 0; i < 32; i++) {
            assertEquals(
                    TrackedThrownPowders.RegisterResult.REGISTERED,
                    tracker.register(entry(player, i, 100)));
        }
        assertEquals(32, tracker.countFor(player));
        assertEquals(
                TrackedThrownPowders.RegisterResult.REJECTED_CAPACITY,
                tracker.register(entry(player, 99, 100)));
        // another player is unaffected
        assertEquals(
                TrackedThrownPowders.RegisterResult.REGISTERED,
                tracker.register(entry(UUID.randomUUID(), 1, 100)));
    }

    @Test
    void duplicateEntityRejected() {
        var tracker = new TrackedThrownPowders();
        var e = entry(UUID.randomUUID(), 1, 0);
        assertEquals(TrackedThrownPowders.RegisterResult.REGISTERED, tracker.register(e));
        assertEquals(TrackedThrownPowders.RegisterResult.REJECTED_DUPLICATE, tracker.register(e));
        assertEquals(1, tracker.size());
    }

    @Test
    void lifetimeBoundaryIs200Ticks() {
        var tracker = new TrackedThrownPowders();
        var e = entry(UUID.randomUUID(), 1, 1000);
        tracker.register(e);
        assertTrue(tracker.pruneExpired(1200).isEmpty(), "age exactly 200t is still alive");
        assertTrue(tracker.isTracked(e.itemEntityUuid()));
        var removed = tracker.pruneExpired(1201);
        assertEquals(1, removed.size());
        assertFalse(tracker.isTracked(e.itemEntityUuid()));
    }

    @Test
    void deathInvalidatesThrowerOnly() {
        var tracker = new TrackedThrownPowders();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        tracker.register(entry(a, 1, 0));
        tracker.register(entry(a, 2, 0));
        tracker.register(entry(b, 1, 0));
        assertEquals(2, tracker.invalidateThrower(a));
        assertEquals(0, tracker.countFor(a));
        assertEquals(1, tracker.countFor(b));
    }

    @Test
    void mergeInvalidationRules() {
        var tracker = new TrackedThrownPowders();
        UUID owner = UUID.randomUUID();
        var source = entry(owner, 7, 0);
        tracker.register(source);
        // untracked target -> source invalidated immediately
        assertTrue(tracker.invalidateOnMerge(source.itemEntityUuid(), UUID.randomUUID()));
        assertFalse(tracker.isTracked(source.itemEntityUuid()));

        var s2 = entry(owner, 8, 0);
        var t2 = new TrackedThrownPowders.Entry(owner, UUID.randomUUID(), 8, 0);
        tracker.register(s2);
        tracker.register(t2);
        // same owner + same generation target -> tracking kept
        assertFalse(tracker.invalidateOnMerge(s2.itemEntityUuid(), t2.itemEntityUuid()));
        assertTrue(tracker.isTracked(s2.itemEntityUuid()));

        var s3 = entry(owner, 9, 0);
        var otherOwner = new TrackedThrownPowders.Entry(UUID.randomUUID(), UUID.randomUUID(), 9, 0);
        tracker.register(s3);
        tracker.register(otherOwner);
        assertTrue(tracker.invalidateOnMerge(s3.itemEntityUuid(), otherOwner.itemEntityUuid()));
        assertFalse(tracker.isTracked(s3.itemEntityUuid()));
    }

    @Test
    void mergeInvalidationIsSymmetricOnTargetSide() {
        var tracker = new TrackedThrownPowders();
        UUID owner = UUID.randomUUID();
        // tracked TARGET + untracked source -> target (the tracked side) is invalidated
        var target = entry(owner, 11, 0);
        tracker.register(target);
        assertTrue(tracker.invalidateOnMerge(UUID.randomUUID(), target.itemEntityUuid()));
        assertFalse(tracker.isTracked(target.itemEntityUuid()));

        // tracked TARGET + source tracked by a different owner -> both sides invalidated
        var t2 = entry(owner, 12, 0);
        var other = new TrackedThrownPowders.Entry(UUID.randomUUID(), UUID.randomUUID(), 12, 0);
        tracker.register(t2);
        tracker.register(other);
        assertTrue(tracker.invalidateOnMerge(other.itemEntityUuid(), t2.itemEntityUuid()));
        assertFalse(tracker.isTracked(t2.itemEntityUuid()));
        assertFalse(tracker.isTracked(other.itemEntityUuid()));

        // tracked TARGET + different generation -> target invalidated
        var t3 = entry(owner, 13, 0);
        var s3 = entry(owner, 14, 0);
        tracker.register(t3);
        tracker.register(s3);
        assertTrue(tracker.invalidateOnMerge(s3.itemEntityUuid(), t3.itemEntityUuid()));
        assertFalse(tracker.isTracked(t3.itemEntityUuid()));
        assertFalse(tracker.isTracked(s3.itemEntityUuid()));
    }
}
