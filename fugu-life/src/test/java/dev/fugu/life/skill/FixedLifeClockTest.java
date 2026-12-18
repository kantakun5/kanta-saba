package dev.fugu.life.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FixedLifeClockTest {

    @Test
    void effectiveNowNeverMovesBackwardsPastPersistedMaximum() {
        FixedLifeClock clock = new FixedLifeClock(1_000L, 5_000L, false);
        assertEquals(5_000L, clock.effectiveNowMs());
        assertEquals(5_000L, clock.effectiveNowMs(2_000L));
        assertEquals(9_000L, clock.effectiveNowMs(9_000L));
        clock.setNowMs(9_000L);
        assertEquals(9_000L, clock.effectiveNowMs());
    }

    @Test
    void fixtureCanBeDrivenThroughRegressionStates() {
        FixedLifeClock clock = new FixedLifeClock(100L);
        assertEquals(100L, clock.nowMs());
        clock.setRegressionBlocked(true);
        assertTrue(clock.isRegressionBlocked());
        clock.setRegressionBlocked(false);
        clock.advanceTo(200L);
        assertEquals(200L, clock.nowMs());
        assertThrows(IllegalArgumentException.class, () -> clock.setNowMs(-1L));
    }
}
