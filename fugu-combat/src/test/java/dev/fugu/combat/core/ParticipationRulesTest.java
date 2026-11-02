package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class ParticipationRulesTest {
    @Test
    void capsOverkill() {
        assertEquals(10.0, ParticipationRules.cappedDamage(10.0, 0.0, 50.0), 0.0001);
        assertEquals(12.0, ParticipationRules.cappedDamage(10.0, 2.0, 50.0), 0.0001);
        assertEquals(5.0, ParticipationRules.cappedDamage(10.0, 0.0, 5.0), 0.0001);
    }

    @Test
    void eligibilityUsesAtLeastOnePointOrPercent() {
        assertTrue(ParticipationRules.eligible(1.0, 50.0, 1.0));
        assertFalse(ParticipationRules.eligible(0.4, 50.0, 1.0));
        assertTrue(ParticipationRules.eligible(2.0, 100.0, 1.0));
        assertFalse(ParticipationRules.eligible(0.9, 100.0, 1.0));
        assertTrue(ParticipationRules.eligible(5.0, 100.0, 5.0));
        assertFalse(ParticipationRules.eligible(4.9, 100.0, 5.0));
    }
}
