package dev.fugu.core.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class DailyChallengeAssignmentTest {
    @Test
    void personalPoolIncludesTraderObjectives() {
        Set<String> keys =
                DailyChallengeAssignment.PERSONAL_POOL.stream()
                        .map(DailyChallengeAssignment.ObjectiveDef::key)
                        .collect(Collectors.toSet());
        assertEquals(6, DailyChallengeAssignment.PERSONAL_POOL.size());
        assertTrue(keys.contains("deliver_items"));
        assertTrue(keys.contains("trader_buy"));
        assertTrue(keys.contains("trader_spend"));
    }

    @Test
    void personalAssignmentIsDeterministicAndDistinct() {
        String secret = "test-secret";
        String period = "2026-11-02";
        String player = "00000000-0000-0000-0000-0000000000c1";
        DailyChallengeAssignment.ObjectiveDef first =
                DailyChallengeAssignment.personal(secret, period, player, 0);
        DailyChallengeAssignment.ObjectiveDef again =
                DailyChallengeAssignment.personal(secret, period, player, 0);
        DailyChallengeAssignment.ObjectiveDef second =
                DailyChallengeAssignment.personal(secret, period, player, 1);
        assertEquals(first.key(), again.key());
        assertNotEquals(first.key(), second.key());
        assertTrue(
                DailyChallengeAssignment.PERSONAL_POOL.stream()
                        .anyMatch(def -> def.key().equals(first.key())));
    }
}
