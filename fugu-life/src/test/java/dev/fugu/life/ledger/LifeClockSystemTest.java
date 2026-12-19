package dev.fugu.life.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * P1 fix: the production clock is live ({@code LifeClock.system()} returns
 * real time) while the fixed test clock keeps its exact old behaviour.
 */
class LifeClockSystemTest {

    @Test
    void systemClockReturnsRealTimeAndAdvances() {
        LifeClock clock = LifeClock.system();
        assertTrue(clock.isSystem());
        Instant before = Instant.now();
        Instant first = clock.now();
        Instant second = clock.now();
        Instant after = Instant.now();
        assertFalse(first.isBefore(before), "system now must not precede the call window");
        assertFalse(second.isAfter(after), "system now must not follow the call window");
        assertTrue(!second.isBefore(first), "system clock must be monotone across calls");
        assertThrows(IllegalStateException.class,
                () -> clock.set(Instant.parse("2026-12-13T10:00:00+09:00")));
    }

    @Test
    void fixedClockBehaviourIsUnchanged() {
        Instant t0 = Instant.parse("2026-12-13T10:00:00+09:00");
        LifeClock clock = new LifeClock(t0);
        assertFalse(clock.isSystem());
        assertEquals(t0, clock.now());
        assertEquals(t0, clock.now());
        Instant regressed = Instant.parse("2026-12-12T10:00:00+09:00");
        clock.set(regressed);
        assertEquals(regressed, clock.now());
        clock.set(t0);
        assertEquals(t0, clock.now());
        assertEquals("2026-12-13", LifeClock.dayKey(t0));
        // B-283 week key: Monday of the business week (Mon 02:00 JST rollover).
        assertEquals("2026-12-07", LifeClock.weekKey(t0));
        assertEquals("2026-12-07", LifeClock.weekKey(Instant.parse("2026-12-14T01:59:00+09:00")));
        assertEquals("2026-12-14", LifeClock.weekKey(Instant.parse("2026-12-14T02:00:00+09:00")));
        assertEquals("2026-12-14", LifeClock.weekKey(Instant.parse("2026-12-20T10:00:00+09:00")));
    }
}
