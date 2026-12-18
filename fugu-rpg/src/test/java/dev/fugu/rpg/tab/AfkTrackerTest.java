package dev.fugu.rpg.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class AfkTrackerTest {
    private final AtomicLong clock = new AtomicLong(1_000L);

    @Test
    void unknownBeforeAnyoneIsTracked() {
        AfkTracker tracker = new AfkTracker(300, clock::get);
        assertEquals(AfkTracker.Status.UNKNOWN, tracker.status(UUID.randomUUID()));
    }

    @Test
    void joinIsActiveAndFiveMinutesMakesAfk() {
        AfkTracker tracker = new AfkTracker(300, clock::get);
        UUID id = UUID.randomUUID();
        tracker.onJoin(id);
        clock.set(1_000L + 299_000L);
        assertEquals(AfkTracker.Status.ACTIVE, tracker.status(id));
        clock.set(1_000L + 300_000L);
        assertEquals(AfkTracker.Status.AFK, tracker.status(id));
    }

    @Test
    void explicitActivityResetsTheTimer() {
        AfkTracker tracker = new AfkTracker(300, clock::get);
        UUID id = UUID.randomUUID();
        tracker.onJoin(id);
        clock.set(301_000L);
        assertEquals(AfkTracker.Status.AFK, tracker.status(id));
        tracker.markActivity(id);
        assertEquals(AfkTracker.Status.ACTIVE, tracker.status(id));
        clock.set(600_999L);
        assertEquals(AfkTracker.Status.ACTIVE, tracker.status(id));
        clock.set(601_000L);
        assertEquals(AfkTracker.Status.AFK, tracker.status(id));
    }

    @Test
    void logoutIsUnknownNotAfk() {
        AfkTracker tracker = new AfkTracker(300, clock::get);
        UUID id = UUID.randomUUID();
        tracker.onJoin(id);
        clock.set(10_000_000L);
        assertEquals(AfkTracker.Status.AFK, tracker.status(id));
        tracker.onQuit(id);
        assertEquals(AfkTracker.Status.UNKNOWN, tracker.status(id));
    }

    @Test
    void clockGoingBackwardsNeverInventsAfk() {
        AfkTracker tracker = new AfkTracker(300, clock::get);
        UUID id = UUID.randomUUID();
        clock.set(500_000L);
        tracker.onJoin(id);
        clock.set(400_000L);
        assertEquals(AfkTracker.Status.ACTIVE, tracker.status(id));
    }

    @Test
    void zeroSecondsDisablesOnlyTheAfkCheck() {
        AfkTracker tracker = new AfkTracker(0, clock::get);
        UUID id = UUID.randomUUID();
        assertEquals(AfkTracker.Status.UNKNOWN, tracker.status(id));
        tracker.onJoin(id);
        clock.set(999_999_999L);
        assertEquals(AfkTracker.Status.ACTIVE, tracker.status(id));
    }

    @Test
    void negativeSecondsFallsBackToFiveMinutes() {
        AfkTracker tracker = new AfkTracker(-1, clock::get);
        assertEquals(300_000L, tracker.afkMillis());
    }
}
