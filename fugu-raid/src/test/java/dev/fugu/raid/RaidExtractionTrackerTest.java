package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * P4 extraction channel contract (patrol P1-04): monotonic {@code nanoTime()} 5-second success,
 * radius 3.0m and {@code |dy| <= 2.5} boundaries, floor mismatch rejection, point switching and
 * immediate cancellation for move/teleport/damage/death/quit/run-end.
 */
final class RaidExtractionTrackerTest {
    private static final UUID PLAYER =
            UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final UUID OTHER =
            UUID.fromString("00000000-0000-0000-0000-0000000000bb");
    private static final long T0 = 1_000_000_000L;
    private static final long SECOND = 1_000_000_000L;

    private static final RaidExtractPoint PRIMARY =
            new RaidExtractPoint("primary", 2, 100, 64, 200, new RaidCell(2, 1, 1));
    private static final RaidExtractPoint SECONDARY =
            new RaidExtractPoint("secondary", 0, 300, 64, 200, new RaidCell(0, 1, 1));

    private static RaidExtractionTracker tracker() {
        return new RaidExtractionTracker(5, 3.0);
    }

    private static RaidExtractionTracker.Update update(
            RaidExtractionTracker tracker,
            long nowNanos,
            double x,
            double y,
            double z,
            List<RaidExtractPoint> points) {
        return tracker.update(PLAYER, 2, x, y, z, nowNanos, points);
    }

    @Test
    void fiveSecondsAreRequiredRegardlessOfTickCount() {
        RaidExtractionTracker tracker = tracker();
        RaidExtractionTracker.Update start =
                update(tracker, T0, 100.5, 65.0, 200.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, start.status());
        assertEquals(0, start.elapsedSeconds());
        assertEquals(5, start.remainingSeconds());
        assertEquals(5 * SECOND, start.remainingNanos());

        for (int decisecond = 1; decisecond <= 49; decisecond++) {
            RaidExtractionTracker.Update tick =
                    update(tracker, T0 + decisecond * 100_000_000L, 100.5, 65.0, 200.5, List.of(PRIMARY));
            assertEquals(
                    RaidExtractionTracker.Status.IN_PROGRESS,
                    tick.status(),
                    "tick " + decisecond + " must not complete early");
        }

        RaidExtractionTracker.Update justBefore =
                update(tracker, T0 + 4_999_999_999L, 100.5, 65.0, 200.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, justBefore.status());
        assertEquals(1, justBefore.remainingSeconds(), "any positive remainder rounds up to 1");
        assertEquals(1L, justBefore.remainingNanos());

        RaidExtractionTracker.Update done =
                update(tracker, T0 + 5 * SECOND, 100.5, 65.0, 200.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.COMPLETED, done.status());
        assertEquals(5, done.elapsedSeconds());
        assertEquals(0, done.remainingSeconds());
        assertFalse(tracker.isInProgress(PLAYER));
    }

    @Test
    void radiusBoundaryIsInclusiveAtExactlyThreeMetres() {
        RaidExtractionTracker tracker = tracker();
        RaidExtractionTracker.Update inside =
                update(tracker, T0, 103.5, 65.0, 200.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, inside.status());

        RaidExtractionTracker.Update outside =
                update(tracker, T0 + 1, 103.5001, 65.0, 200.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.INTERRUPTED, outside.status());
        assertFalse(tracker.isInProgress(PLAYER));

        RaidExtractionTracker.Update edgeZ =
                update(tracker, T0 + 2, 100.5, 65.0, 203.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, edgeZ.status());
    }

    @Test
    void verticalDeltaBoundaryIsInclusiveAtExactlyTwoPointFive() {
        RaidExtractionTracker tracker = tracker();
        RaidExtractionTracker.Update inside =
                update(tracker, T0, 100.5, 67.5, 200.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, inside.status());

        RaidExtractionTracker.Update outside =
                update(tracker, T0 + 1, 100.5, 67.5001, 200.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.INTERRUPTED, outside.status());

        RaidExtractionTracker.Update below =
                update(tracker, T0 + 2, 100.5, 62.5, 200.5, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, below.status());
    }

    @Test
    void floorMismatchIsRejected() {
        RaidExtractionTracker tracker = tracker();
        RaidExtractionTracker.Update wrongFloor =
                tracker.update(PLAYER, 1, 100.5, 65.0, 200.5, T0, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.IDLE, wrongFloor.status());
        assertNull(wrongFloor.point());
        assertFalse(tracker.isInProgress(PLAYER));

        tracker.update(PLAYER, 2, 100.5, 65.0, 200.5, T0 + 1, List.of(PRIMARY));
        RaidExtractionTracker.Update leftFloor =
                tracker.update(PLAYER, 1, 100.5, 65.0, 200.5, T0 + 2, List.of(PRIMARY));
        assertEquals(RaidExtractionTracker.Status.INTERRUPTED, leftFloor.status());
        assertEquals(PRIMARY, leftFloor.point());
        assertFalse(tracker.isInProgress(PLAYER));
    }

    @Test
    void switchingExtractionPointsRestartsTheChannel() {
        RaidExtractionTracker tracker = tracker();
        List<RaidExtractPoint> points = List.of(PRIMARY, SECONDARY);
        update(tracker, T0, 100.5, 65.0, 200.5, points);
        RaidExtractionTracker.Update nearPrimary =
                update(tracker, T0 + 4 * SECOND, 100.5, 65.0, 200.5, points);
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, nearPrimary.status());

        // Player teleports from the primary to the secondary point with 4s already elapsed.
        RaidExtractionTracker.Update switched =
                tracker.update(PLAYER, 0, 300.5, 65.0, 200.5, T0 + 4 * SECOND, points);
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, switched.status());
        assertEquals(SECONDARY, switched.point());
        assertEquals(0, switched.elapsedSeconds(), "new point starts a fresh channel");
        assertEquals(5, switched.remainingSeconds());

        RaidExtractionTracker.Update stillRunning =
                tracker.update(PLAYER, 0, 300.5, 65.0, 200.5, T0 + 8 * SECOND + 999_999_999L, points);
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, stillRunning.status());

        RaidExtractionTracker.Update done =
                tracker.update(PLAYER, 0, 300.5, 65.0, 200.5, T0 + 9 * SECOND, points);
        assertEquals(RaidExtractionTracker.Status.COMPLETED, done.status());
        assertEquals(SECONDARY, done.point());
    }

    @Test
    void secondaryPointWorksOnItsOwnFloor() {
        RaidExtractionTracker tracker = tracker();
        RaidExtractionTracker.Update start =
                tracker.update(PLAYER, 0, 300.5, 65.0, 200.5, T0, List.of(SECONDARY));
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, start.status());
        assertEquals(SECONDARY, start.point());
        RaidExtractionTracker.Update done =
                tracker.update(PLAYER, 0, 300.5, 65.0, 200.5, T0 + 5 * SECOND, List.of(SECONDARY));
        assertEquals(RaidExtractionTracker.Status.COMPLETED, done.status());
    }

    @Test
    void resetCancelsMoveTeleportDamageDeathQuitAndRunEnd() {
        RaidExtractionTracker tracker = tracker();
        update(tracker, T0, 100.5, 65.0, 200.5, List.of(PRIMARY));
        assertTrue(tracker.isInProgress(PLAYER));

        // Every immediate cancellation path funnels into reset().
        assertTrue(tracker.reset(PLAYER));
        assertFalse(tracker.isInProgress(PLAYER));
        assertEquals(0, tracker.elapsedSeconds(PLAYER));
        assertFalse(tracker.reset(PLAYER), "a second cancel is a no-op");
        assertFalse(tracker.reset(null));
    }

    @Test
    void clearCancelsEveryChannel() {
        RaidExtractionTracker tracker = tracker();
        tracker.update(PLAYER, 2, 100.5, 65.0, 200.5, T0, List.of(PRIMARY));
        tracker.update(OTHER, 2, 100.5, 65.0, 200.5, T0, List.of(PRIMARY));
        assertTrue(tracker.isInProgress(PLAYER));
        assertTrue(tracker.isInProgress(OTHER));

        tracker.clear();

        assertFalse(tracker.isInProgress(PLAYER));
        assertFalse(tracker.isInProgress(OTHER));
    }

    @Test
    void elapsedSecondsIsMonotonicAndClampsAtTheRequiredSeconds() {
        RaidExtractionTracker tracker = tracker();
        update(tracker, T0, 100.5, 65.0, 200.5, List.of(PRIMARY));
        assertEquals(0, tracker.elapsedSeconds(PLAYER, T0));
        assertEquals(1, tracker.elapsedSeconds(PLAYER, T0 + SECOND));
        assertEquals(5, tracker.elapsedSeconds(PLAYER, T0 + 100 * SECOND));
        assertEquals(0, tracker.elapsedSeconds(PLAYER, T0 - SECOND), "clock cannot go backwards");
        assertEquals(0, tracker.elapsedSeconds(OTHER, T0 + SECOND));
    }

    @Test
    void isWithinZoneHonoursRadiusFloorAndVerticalDelta() {
        RaidExtractionTracker tracker = tracker();
        List<RaidExtractPoint> points = List.of(PRIMARY, SECONDARY);
        assertTrue(tracker.isWithinZone(2, 100.5, 65.0, 200.5, points));
        assertTrue(tracker.isWithinZone(-1, 100.5, 65.0, 200.5, points));
        assertFalse(tracker.isWithinZone(1, 100.5, 65.0, 200.5, points));
        assertFalse(tracker.isWithinZone(-1, 104.5, 65.0, 200.5, points));
        assertFalse(tracker.isWithinZone(-1, 100.5, 68.0, 200.5, points));
        assertTrue(tracker.isWithinZone(0, 300.5, 65.0, 200.5, points));
        assertFalse(tracker.isWithinZone(2, 100.5, 65.0, 200.5, List.of()));
        assertFalse(tracker.isWithinZone(2, 100.5, 65.0, 200.5, null));
    }

    @Test
    void emptyPointListNeverStartsAChannel() {
        RaidExtractionTracker tracker = tracker();
        RaidExtractionTracker.Update update =
                update(tracker, T0, 100.5, 65.0, 200.5, List.of());
        assertEquals(RaidExtractionTracker.Status.IDLE, update.status());
        assertFalse(tracker.isInProgress(PLAYER));
    }

    @Test
    void constructorRejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new RaidExtractionTracker(0, 3.0));
        assertThrows(IllegalArgumentException.class, () -> new RaidExtractionTracker(5, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new RaidExtractionTracker(5, -1.0));
        assertThrows(
                IllegalArgumentException.class, () -> new RaidExtractionTracker(5, Double.NaN));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RaidExtractionTracker(5, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> new RaidExtractionTracker(5, 3.0, -0.1));
    }

    @Test
    void updateRecordLegacyConstructorDerivesRemainingNanos() {
        RaidExtractionTracker.Update update =
                new RaidExtractionTracker.Update(
                        RaidExtractionTracker.Status.IN_PROGRESS, PRIMARY, 0, 5);
        assertEquals(5 * SECOND, update.remainingNanos());
    }
}
