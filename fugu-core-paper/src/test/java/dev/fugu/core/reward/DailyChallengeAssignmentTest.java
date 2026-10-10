package dev.fugu.core.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

final class DailyChallengeAssignmentTest {
    @Test
    void sharedIsAlwaysBreakBlocks() {
        assertEquals("break_blocks", DailyChallengeAssignment.shared().key());
        assertEquals(64, DailyChallengeAssignment.shared().targetN());
    }

    @Test
    void personalIsStableAndDistinctSlots() {
        String secret = "test-secret";
        String period = "2026-08-09";
        String player = "11111111-1111-1111-1111-111111111111";
        var a0 = DailyChallengeAssignment.personal(secret, period, player, 0);
        var a1 = DailyChallengeAssignment.personal(secret, period, player, 1);
        assertEquals(a0, DailyChallengeAssignment.personal(secret, period, player, 0));
        assertEquals(a1, DailyChallengeAssignment.personal(secret, period, player, 1));
        assertNotEquals(a0.key(), a1.key());
    }
}
