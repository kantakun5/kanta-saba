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
}
