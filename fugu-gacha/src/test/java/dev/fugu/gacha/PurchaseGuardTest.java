package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class PurchaseGuardTest {
    @Test
    void rejectsASecondPurchaseUntilTheFirstLeaves() {
        PurchaseGuard guard = new PurchaseGuard();
        UUID player = UUID.randomUUID();

        assertTrue(guard.enter(player));
        assertTrue(guard.active(player));
        assertFalse(guard.enter(player));

        guard.leave(player);
        assertFalse(guard.active(player));
        assertTrue(guard.enter(player));
        guard.leave(player);
    }

    @Test
    void nullPlayerIsNeverAccepted() {
        PurchaseGuard guard = new PurchaseGuard();
        assertFalse(guard.enter(null));
        guard.leave(null);
        assertFalse(guard.active(null));
    }
}
