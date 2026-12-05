package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

final class RaidProtectionTest {
    @Test
    void nonAdminsCannotPassSeedToRaidTest() {
        assertTrue(RaidCommand.hasTestSeedPermission(false, false));
        assertFalse(RaidCommand.hasTestSeedPermission(true, false));
        assertTrue(RaidCommand.hasTestSeedPermission(true, true));

        assertTrue(RaidCommand.canUseTestSubcommand(new String[] {"test"}, false));
        assertFalse(RaidCommand.canUseTestSubcommand(new String[] {"test", "12345"}, false));
        assertTrue(RaidCommand.canUseTestSubcommand(new String[] {"test", "12345"}, true));
    }

    @Test
    void tabCompleteFiltersRebuildToAdminsAndOps() {
        assertEquals(List.of("test", "leave", "status", "map"), RaidCommand.tabOptions(false));
        assertEquals(
                List.of("test", "leave", "status", "map", "rebuild"),
                RaidCommand.tabOptions(true));
    }

    @Test
    void cancelsNonAdminEditsIgnitesAndAllExplosionsInsideRaidWorldOnly() {
        assertTrue(RaidProtectionListener.shouldCancelPlayerEdit("fugu_raid", "fugu_raid", false, false));
        assertFalse(RaidProtectionListener.shouldCancelPlayerEdit("fugu_raid", "fugu_raid", true, false));
        assertFalse(RaidProtectionListener.shouldCancelPlayerEdit("fugu_raid", "fugu_raid", false, true));
        assertFalse(RaidProtectionListener.shouldCancelPlayerEdit("world", "fugu_raid", false, false));

        assertTrue(RaidProtectionListener.shouldCancelIgnite("fugu_raid", "fugu_raid", false, false));
        assertFalse(RaidProtectionListener.shouldCancelIgnite("fugu_raid", "fugu_raid", true, false));
        assertFalse(RaidProtectionListener.shouldCancelIgnite("fugu_raid", "fugu_raid", false, true));
        assertFalse(RaidProtectionListener.shouldCancelIgnite("world", "fugu_raid", false, false));

        assertTrue(RaidProtectionListener.shouldCancelExplosion("fugu_raid", "fugu_raid"));
        assertFalse(RaidProtectionListener.shouldCancelExplosion("world", "fugu_raid"));
        assertFalse(RaidProtectionListener.shouldCancelExplosion(null, "fugu_raid"));
    }
}
