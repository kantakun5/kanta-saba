package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class RepeatFilterTest {
    @Test
    void repeatsInsideTheWindowAreIgnoredAndTheWindowStaysOnTheAcceptedPlay() {
        RepeatFilter filter = new RepeatFilter();
        UUID player = UUID.randomUUID();
        assertTrue(filter.accept(player, 1_000L, 500L));
        assertFalse(filter.accept(player, 1_000L, 500L));
        assertFalse(filter.accept(player, 1_499L, 500L));
        assertFalse(filter.accept(player, 1_500L, 500L));
        assertTrue(filter.accept(player, 1_501L, 500L));
        assertFalse(filter.accept(player, 2_001L, 500L));
        assertTrue(filter.accept(player, 2_002L, 500L));
    }

    @Test
    void playersAreIndependent() {
        RepeatFilter filter = new RepeatFilter();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        assertTrue(filter.accept(first, 0L, 500L));
        assertTrue(filter.accept(second, 100L, 500L));
        assertFalse(filter.accept(first, 200L, 500L));
    }

    @Test
    void zeroWindowOnlyDropsTheSameMillisecond() {
        RepeatFilter filter = new RepeatFilter();
        UUID player = UUID.randomUUID();
        assertTrue(filter.accept(player, 10L, 0L));
        assertFalse(filter.accept(player, 10L, 0L));
        assertTrue(filter.accept(player, 11L, 0L));
    }

    @Test
    void clockJumpingBackwardsAllowsThePlay() {
        RepeatFilter filter = new RepeatFilter();
        UUID player = UUID.randomUUID();
        assertTrue(filter.accept(player, 5_000L, 500L));
        assertTrue(filter.accept(player, 1_000L, 500L));
    }

    @Test
    void forgetLetsTheSamePlayerPlayImmediately() {
        RepeatFilter filter = new RepeatFilter();
        UUID player = UUID.randomUUID();
        assertTrue(filter.accept(player, 0L, 500L));
        filter.forget(player);
        assertTrue(filter.accept(player, 1L, 500L));
        assertFalse(filter.accept(null, 0L, 500L));
    }
}
