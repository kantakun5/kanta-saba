package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PullGateTest {
    @Test
    void singleFlightAndCooldown() {
        PullGate gate = new PullGate();
        assertEquals(PullGate.Decision.STARTED, gate.tryBegin(1_000L, 60_000L, 10_000L).decision());
        assertEquals(PullGate.Decision.BUSY, gate.tryBegin(2_000L, 60_000L, 10_000L).decision());
        gate.end();
        PullGate.Result cooldown = gate.tryBegin(30_000L, 60_000L, 10_000L);
        assertEquals(PullGate.Decision.COOLDOWN, cooldown.decision());
        assertEquals(31_000L, cooldown.retryAfterMs());
        assertEquals(
                PullGate.Decision.STARTED,
                gate.tryBegin(61_000L, 60_000L, 10_000L).decision());
    }

    @Test
    void startedAfterCooldown() {
        PullGate gate = new PullGate();
        assertEquals(PullGate.Decision.STARTED, gate.tryBegin(0L, 60_000L, 10_000L).decision());
        gate.end();
        assertEquals(PullGate.Decision.STARTED, gate.tryBegin(60_000L, 60_000L, 10_000L).decision());
    }
}
