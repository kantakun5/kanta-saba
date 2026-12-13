package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CombatInputBufferTest {
    @Test
    void keepsLatestActionWithin220msWindowAndExpiresAfter() {
        CombatInputBuffer buffer = new CombatInputBuffer();
        assertFalse(buffer.hasPending(1000L));

        buffer.buffer("SKILL:0", 1000L);
        buffer.buffer("DODGE", 1050L);
        assertTrue(buffer.hasPending(1270L));
        assertEquals("DODGE", buffer.peek(1270L).orElseThrow());

        // Exactly at 220ms boundary -> still valid, consumed once
        assertEquals("DODGE", buffer.consume(1270L).orElseThrow());
        assertTrue(buffer.consume(1270L).isEmpty());

        // Expired past 220ms
        buffer.buffer("SKILL:2", 2000L);
        assertTrue(buffer.peek(2221L).isEmpty());
        assertFalse(buffer.hasPending(2221L));
        assertTrue(buffer.consume(2221L).isEmpty());
    }

    @Test
    void supportsCustomRecoveryWindowAndMotionRecoveryThreshold() {
        CombatInputBuffer buffer = new CombatInputBuffer();
        buffer.buffer("SKILL:1", 1000L, 120L);
        assertTrue(buffer.hasPending(1120L));
        assertFalse(buffer.hasPending(1121L));
        assertTrue(buffer.consume(1121L).isEmpty());

        // Fallback to default 220ms window on 2-arg buffer
        buffer.buffer("BASIC", 2000L);
        assertTrue(buffer.hasPending(2220L));
        assertEquals("BASIC", buffer.consume(2220L).orElseThrow());

        assertFalse(CombatInputBuffer.shouldBufferForMotion(0L));
        assertFalse(CombatInputBuffer.shouldBufferForMotion(-10L));
        assertTrue(CombatInputBuffer.shouldBufferForMotion(1L));
        assertTrue(CombatInputBuffer.shouldBufferForMotion(CombatInputBuffer.DEFAULT_RECOVERY_WINDOW_MS));
        assertFalse(CombatInputBuffer.shouldBufferForMotion(CombatInputBuffer.DEFAULT_RECOVERY_WINDOW_MS + 1L));
    }
}
