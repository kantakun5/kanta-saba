package dev.fugu.life.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-245b Slice 3: LifeAnglerGuard mirrors the fugu-fishing AfkFishingGuard
 * rule (same spot + 5-degree buckets, suspends past streak 15, movement /
 * rotation resets).
 */
class LifeAnglerGuardTest {

    private static final UUID ANGLER = UUID.fromString("10101010-1010-1010-1010-101010101010");
    private static final UUID OTHER = UUID.fromString("20202020-2020-2020-2020-202020202020");

    @Test
    void defaultGuardSuspendsOnSixteenthSameSpotCatch() {
        LifeAnglerGuard guard = new LifeAnglerGuard();
        assertEquals(15, guard.streakLimit());
        assertEquals(LifeAnglerGuard.DEFAULT_STREAK_LIMIT, guard.streakLimit());
        for (int i = 1; i <= 15; i++) {
            LifeAnglerGuard.Decision d = guard.recordCatch(ANGLER, "world", 100, 64, 200, 10.0f, 5.0f);
            assertFalse(d.suspended(), "streak " + i + " must not suspend");
            assertEquals(i, d.streak());
        }
        assertFalse(guard.isSuspended(ANGLER));
        LifeAnglerGuard.Decision d16 = guard.recordCatch(ANGLER, "world", 100, 64, 200, 10.0f, 5.0f);
        assertTrue(d16.suspended(), "16th same-spot catch suspends");
        assertEquals(16, d16.streak());
        assertTrue(guard.isSuspended(ANGLER));
        assertEquals(16, guard.streak(ANGLER));

        // Sub-bucket camera jitter (< one 5-degree bucket) stays suspended.
        LifeAnglerGuard.Decision d17 = guard.recordCatch(ANGLER, "world", 100, 64, 200, 11.5f, 5.5f);
        assertTrue(d17.suspended());
        assertEquals(17, d17.streak());
    }

    @Test
    void customLimitSuspendsPastThatLimit() {
        LifeAnglerGuard guard = new LifeAnglerGuard(2);
        assertFalse(guard.recordCatch(ANGLER, "world", 1, 64, 1, 0.0f, 0.0f).suspended());
        assertFalse(guard.recordCatch(ANGLER, "world", 1, 64, 1, 0.0f, 0.0f).suspended());
        assertTrue(guard.recordCatch(ANGLER, "world", 1, 64, 1, 0.0f, 0.0f).suspended());
    }

    @Test
    void movementAndRotationResetTheStreakImmediately() {
        LifeAnglerGuard guard = new LifeAnglerGuard(15);
        for (int i = 0; i < 16; i++) {
            guard.recordCatch(ANGLER, "world", 100, 64, 200, 10.0f, 5.0f);
        }
        assertTrue(guard.isSuspended(ANGLER));

        // Same-spot movement check does not reset.
        assertFalse(guard.checkMovement(ANGLER, "world", 100, 64, 200, 10.0f, 5.0f));
        assertTrue(guard.isSuspended(ANGLER));

        // Moving one block resets to streak 0.
        assertTrue(guard.checkMovement(ANGLER, "world", 101, 64, 200, 10.0f, 5.0f));
        assertEquals(0, guard.streak(ANGLER));
        assertFalse(guard.isSuspended(ANGLER));

        // Rebuild, then a >=5-degree rotation (next yaw bucket) also resets.
        for (int i = 0; i < 16; i++) {
            guard.recordCatch(ANGLER, "world", 101, 64, 200, 0.0f, 0.0f);
        }
        assertTrue(guard.isSuspended(ANGLER));
        assertTrue(guard.checkMovement(ANGLER, "world", 101, 64, 200, 6.0f, 0.0f));
        assertEquals(0, guard.streak(ANGLER));
        assertFalse(guard.isSuspended(ANGLER));
    }

    @Test
    void newSpotOrWorldViaRecordCatchStartsAFreshStreak() {
        LifeAnglerGuard guard = new LifeAnglerGuard(15);
        for (int i = 0; i < 16; i++) {
            guard.recordCatch(ANGLER, "world", 100, 64, 200, 6.0f, 0.0f);
        }
        assertTrue(guard.isSuspended(ANGLER));
        LifeAnglerGuard.Decision moved = guard.recordCatch(ANGLER, "world", 101, 64, 200, 6.0f, 0.0f);
        assertFalse(moved.suspended());
        assertEquals(1, moved.streak());
        for (int i = 0; i < 15; i++) {
            guard.recordCatch(ANGLER, "world", 101, 64, 200, 6.0f, 0.0f);
        }
        assertTrue(guard.isSuspended(ANGLER));
        LifeAnglerGuard.Decision nether = guard.recordCatch(ANGLER, "world_nether", 101, 64, 200, 6.0f, 0.0f);
        assertFalse(nether.suspended());
        assertEquals(1, nether.streak());
    }

    @Test
    void pitchBucketChangeResetsTheStreakImmediately() {
        LifeAnglerGuard guard = new LifeAnglerGuard(2);
        // Pitch 0 and 2.0 share bucket 0: jitter inside the bucket keeps counting.
        assertFalse(guard.recordCatch(ANGLER, "world", 100, 64, 200, 0.0f, 0.0f).suspended());
        assertFalse(guard.recordCatch(ANGLER, "world", 100, 64, 200, 0.0f, 2.0f).suspended());
        assertTrue(guard.recordCatch(ANGLER, "world", 100, 64, 200, 0.0f, 0.0f).suspended());
        assertTrue(guard.isSuspended(ANGLER));

        // Pitch 6.0 is the next bucket: recordCatch starts a fresh streak of 1.
        LifeAnglerGuard.Decision moved = guard.recordCatch(
                ANGLER, "world", 100, 64, 200, 0.0f, 6.0f);
        assertFalse(moved.suspended());
        assertEquals(1, moved.streak());
        assertFalse(guard.isSuspended(ANGLER));

        // Rebuild to suspended at the new pitch, then checkMovement across
        // pitch buckets resets to 0 as well.
        guard.recordCatch(ANGLER, "world", 100, 64, 200, 0.0f, 6.0f);
        assertTrue(guard.recordCatch(ANGLER, "world", 100, 64, 200, 0.0f, 6.0f).suspended());
        assertFalse(guard.checkMovement(ANGLER, "world", 100, 64, 200, 0.0f, 7.0f),
                "pitch 7.0 stays in the pitch-6 bucket");
        assertTrue(guard.isSuspended(ANGLER));
        assertTrue(guard.checkMovement(ANGLER, "world", 100, 64, 200, 0.0f, 0.0f));
        assertEquals(0, guard.streak(ANGLER));
        assertFalse(guard.isSuspended(ANGLER));
    }

    @Test
    void yaw359AndZeroShareTheSameBucketViaFloorMod() {
        // 359 degrees rounds to bucket 72, which floorMod wraps to bucket 0.
        assertEquals(LifeAnglerGuard.toYawBucket(0.0f), LifeAnglerGuard.toYawBucket(359.0f));

        LifeAnglerGuard guard = new LifeAnglerGuard(2);
        assertFalse(guard.recordCatch(ANGLER, "world", 100, 64, 200, 359.0f, 0.0f).suspended());
        assertFalse(guard.checkMovement(ANGLER, "world", 100, 64, 200, 0.0f, 0.0f),
                "359 -> 0 degrees is not a rotation reset");
        assertFalse(guard.recordCatch(ANGLER, "world", 100, 64, 200, 0.0f, 0.0f).suspended());
        LifeAnglerGuard.Decision third = guard.recordCatch(
                ANGLER, "world", 100, 64, 200, 359.0f, 0.0f);
        assertTrue(third.suspended(), "359 and 0 degrees keep one streak");
        assertEquals(3, third.streak());
        assertTrue(guard.isSuspended(ANGLER));
        assertFalse(guard.checkMovement(ANGLER, "world", 100, 64, 200, 359.0f, 0.0f));
        assertTrue(guard.isSuspended(ANGLER));
    }

    @Test
    void clearAndUnknownPlayersBehaveLikeTheFishingGuard() {
        LifeAnglerGuard guard = new LifeAnglerGuard(1);
        assertEquals(0, guard.streak(ANGLER));
        assertFalse(guard.isSuspended(ANGLER));
        assertFalse(guard.checkMovement(ANGLER, "world", 0, 64, 0, 0.0f, 0.0f));
        guard.clear(ANGLER);

        guard.recordCatch(ANGLER, "world", 5, 64, 5, 0.0f, 0.0f);
        guard.recordCatch(ANGLER, "world", 5, 64, 5, 0.0f, 0.0f);
        guard.recordCatch(OTHER, "world", 5, 64, 5, 0.0f, 0.0f);
        assertTrue(guard.isSuspended(ANGLER));
        assertFalse(guard.isSuspended(OTHER));

        guard.clear(ANGLER);
        assertEquals(0, guard.streak(ANGLER));
        assertFalse(guard.isSuspended(ANGLER));
        assertEquals(1, guard.streak(OTHER), "clear only drops that player");

        guard.clearAll();
        assertEquals(0, guard.streak(OTHER));

        // Null tolerance mirrors AfkFishingGuard (recordCatch rejects null).
        assertThrows(NullPointerException.class,
                () -> guard.recordCatch(null, "world", 0, 64, 0, 0.0f, 0.0f));
        assertFalse(guard.checkMovement(null, "world", 0, 64, 0, 0.0f, 0.0f));
        assertFalse(guard.isSuspended(null));
        assertEquals(0, guard.streak(null));
        guard.clear(null);
    }
}
