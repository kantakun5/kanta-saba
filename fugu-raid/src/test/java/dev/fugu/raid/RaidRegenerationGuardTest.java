package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** B-133 C-3: only an empty raid world may be regenerated. */
final class RaidRegenerationGuardTest {
    @Test
    void emptyRaidAllowsRegeneration() {
        assertTrue(RaidRegenerationGuard.canRegenerate(0));
    }

    @Test
    void anyPlayerBlocksRegeneration() {
        assertFalse(RaidRegenerationGuard.canRegenerate(1));
        assertFalse(RaidRegenerationGuard.canRegenerate(2));
        assertFalse(RaidRegenerationGuard.canRegenerate(12));
    }

    @Test
    void unknownCountIsTreatedAsOccupied() {
        assertFalse(RaidRegenerationGuard.canRegenerate(-1));
        assertFalse(RaidRegenerationGuard.canRegenerate(Integer.MIN_VALUE));
    }
}
