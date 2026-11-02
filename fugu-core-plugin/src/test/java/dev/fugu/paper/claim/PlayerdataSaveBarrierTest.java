package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PlayerdataSaveBarrierTest {
    @Test
    void requiresTheMtimeToAdvance() {
        assertTrue(PlayerdataSaveBarrier.advanced(1000L, 1001L));
        assertTrue(PlayerdataSaveBarrier.advanced(-1L, 1000L));
        assertFalse(PlayerdataSaveBarrier.advanced(1000L, 1000L));
    }

    @Test
    void unreadableMtimeFailsClosed() {
        assertFalse(PlayerdataSaveBarrier.advanced(1000L, -1L));
        assertFalse(PlayerdataSaveBarrier.advanced(-1L, -1L));
    }
}
