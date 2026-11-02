package dev.fugu.contracts.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SettlementGuardTest {
    @Test
    void happyPathReserveCaptureDeliver() {
        SettlementGuard guard = new SettlementGuard();
        guard.reserved();
        assertFalse(guard.canDeliver());
        guard.captured();
        assertTrue(guard.canDeliver());
        guard.delivered();
        assertEquals(SettlementGuard.Stage.DELIVERED, guard.stage());
    }

    @Test
    void deliverBeforeCaptureIsRejected() {
        SettlementGuard guard = new SettlementGuard();
        guard.reserved();
        assertThrows(IllegalStateException.class, guard::delivered);
    }

    @Test
    void captureBeforeReserveIsRejected() {
        SettlementGuard guard = new SettlementGuard();
        assertThrows(IllegalStateException.class, guard::captured);
    }

    @Test
    void compensationBeforeCaptureIsAllowedAndStopsDelivery() {
        SettlementGuard guard = new SettlementGuard();
        guard.reserved();
        guard.compensated();
        assertEquals(SettlementGuard.Stage.COMPENSATED, guard.stage());
        assertFalse(guard.canDeliver());
        assertThrows(IllegalStateException.class, guard::delivered);
    }

    @Test
    void compensationAfterDeliveryIsRejected() {
        SettlementGuard guard = new SettlementGuard();
        guard.reserved();
        guard.captured();
        guard.delivered();
        assertThrows(IllegalStateException.class, guard::compensated);
    }
}
