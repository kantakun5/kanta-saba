package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TokenRateGateTest {
    @Test
    void limitsPerSubjectAndResets() {
        TokenRateGate gate = new TokenRateGate(2, 1_000L);
        assertTrue(gate.allow("a", 0L));
        assertTrue(gate.allow("a", 10L));
        assertFalse(gate.allow("a", 20L));
        assertTrue(gate.allow("b", 20L));
        assertTrue(gate.allow("a", 1_001L));
    }

    @Test
    void rejectsBlankKey() {
        TokenRateGate gate = new TokenRateGate(2, 1_000L);
        assertFalse(gate.allow("", 0L));
        assertFalse(gate.allow(null, 0L));
    }
}
