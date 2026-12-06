package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** B-133: crazy packs never spawn in the raid world or during an active co-op hunt. */
final class CrazyPackExclusionTest {
    @Test
    void raidWorldIsAlwaysExcluded() {
        assertTrue(CrazyPackSpawner.isExcludedLocation("fugu_raid", false, false));
        assertTrue(CrazyPackSpawner.isExcludedLocation("FUGU_RAID", false, false));
        assertTrue(CrazyPackSpawner.isExcludedLocation("  fugu_Raid ", false, false));
        assertFalse(
                CrazyPackSpawner.isExcludedLocation("fugu_raid_backup", false, false),
                "only the exact raid world is excluded");
    }

    @Test
    void huntArenaAndParticipantsAreExcluded() {
        assertTrue(CrazyPackSpawner.isExcludedLocation("world", true, false));
        assertTrue(CrazyPackSpawner.isExcludedLocation("world", false, true));
        assertTrue(CrazyPackSpawner.isExcludedLocation("world_nether", true, true));
    }

    @Test
    void ordinaryWorldsStayEligible() {
        assertFalse(CrazyPackSpawner.isExcludedLocation("world", false, false));
        assertFalse(CrazyPackSpawner.isExcludedLocation("world_nether", false, false));
        assertFalse(CrazyPackSpawner.isExcludedLocation(null, false, false));
        assertFalse(CrazyPackSpawner.isExcludedLocation("", false, false));
    }
}
