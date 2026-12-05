package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class GachaPlayerGateTest {
    @Test
    void pullRerollAndFinalizeAreMutuallyExclusivePerPlayer() {
        GachaPlayerGate gate = new GachaPlayerGate();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();

        assertTrue(gate.tryBeginPull(p1));
        assertTrue(gate.isPulling(p1));
        assertFalse(gate.tryBeginPull(p1));
        assertFalse(gate.tryBeginReroll(p1));
        assertFalse(gate.tryBeginFinalize(p1));
        assertTrue(gate.tryBeginPull(p2));

        gate.endReroll(p1);
        assertTrue(gate.isPulling(p1));

        gate.endPull(p1);
        assertEquals(GachaPlayerGate.Phase.IDLE, gate.phase(p1));

        assertTrue(gate.tryBeginReroll(p1));
        assertTrue(gate.isRerolling(p1));
        assertFalse(gate.tryBeginFinalize(p1));
        assertFalse(gate.tryBeginPull(p1));

        gate.endReroll(p1);
        assertTrue(gate.tryBeginFinalize(p1));
        assertFalse(gate.tryBeginReroll(p1));

        gate.endFinalize(p1);
        gate.endPull(p2);
        assertFalse(gate.isBusy(p1));
        assertFalse(gate.isBusy(p2));
    }

    @Test
    void handlesNullAndClearSafely() {
        GachaPlayerGate gate = new GachaPlayerGate();
        assertFalse(gate.tryBeginPull(null));
        assertFalse(gate.tryBeginReroll(null));
        assertFalse(gate.tryBeginFinalize(null));
        assertEquals(GachaPlayerGate.Phase.IDLE, gate.phase(null));

        UUID p = UUID.randomUUID();
        assertTrue(gate.tryBeginReroll(p));
        gate.clear(p);
        assertFalse(gate.isBusy(p));
    }
}
