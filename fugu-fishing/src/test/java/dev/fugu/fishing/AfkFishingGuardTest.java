package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class AfkFishingGuardTest {
    @Test
    void suspendsAfter15SameSpotCatchesAndResetsOnMovementOrRotation() {
        AfkFishingGuard guard = new AfkFishingGuard(15);
        UUID angler = UUID.fromString("10101010-1010-1010-1010-101010101010");

        for (int i = 1; i <= 15; i++) {
            AfkFishingGuard.Decision d = guard.recordCatch(angler, "world", 100, 64, 200, 10.0f, 5.0f);
            assertFalse(d.suspended(), "streak " + i + " must not suspend");
            assertEquals(i, d.streak());
        }
        assertFalse(guard.isSuspended(angler));

        // 16th catch -> suspended & justSuspended
        AfkFishingGuard.Decision d16 = guard.recordCatch(angler, "world", 100, 64, 200, 10.0f, 5.0f);
        assertTrue(d16.suspended());
        assertTrue(d16.justSuspended());
        assertEquals(16, d16.streak());
        assertTrue(guard.isSuspended(angler));

        // 17th catch -> still suspended, justSuspended == false
        AfkFishingGuard.Decision d17 = guard.recordCatch(angler, "world", 100, 64, 200, 10.0f, 5.0f);
        assertTrue(d17.suspended());
        assertFalse(d17.justSuspended());

        // Minor sub-bucket camera jitter (< 2 deg) stays in same bucket and remains suspended
        AfkFishingGuard.Decision d18 = guard.recordCatch(angler, "world", 100, 64, 200, 11.5f, 5.5f);
        assertTrue(d18.suspended());

        // Move 1 block -> checkMovement resets immediately to 0
        assertTrue(guard.checkMovement(angler, "world", 101, 64, 200, 10.0f, 5.0f));
        assertEquals(0, guard.streak(angler));
        assertFalse(guard.isSuspended(angler));

        // Build up again and test >= 5 deg rotation reset
        for (int i = 0; i < 16; i++) {
            guard.recordCatch(angler, "world", 101, 64, 200, 0.0f, 0.0f);
        }
        assertTrue(guard.isSuspended(angler));
        assertTrue(guard.checkMovement(angler, "world", 101, 64, 200, 6.0f, 0.0f));
        assertEquals(0, guard.streak(angler));
        assertFalse(guard.isSuspended(angler));

        // Moving directly via recordCatch on new world also resets cleanly
        for (int i = 0; i < 16; i++) {
            guard.recordCatch(angler, "world", 101, 64, 200, 6.0f, 0.0f);
        }
        assertTrue(guard.isSuspended(angler));
        AfkFishingGuard.Decision netherDecision =
                guard.recordCatch(angler, "world_nether", 101, 64, 200, 6.0f, 0.0f);
        assertFalse(netherDecision.suspended());
        assertTrue(netherDecision.resetByMovement());
        assertEquals(1, netherDecision.streak());
    }
}
