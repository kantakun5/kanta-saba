package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** B-133 C-2: admin-only generation, leave/status usable inside the raid. */
final class RaidAccessTest {
    private static RaidAccess.Decision decide(
            RaidAccess.Subcommand subcommand, boolean admin, boolean inRaid) {
        return RaidAccess.decide(subcommand, true, admin, inRaid);
    }

    @Test
    void disabledWinsForEverySubcommand() {
        for (RaidAccess.Subcommand subcommand : RaidAccess.Subcommand.values()) {
            assertEquals(
                    RaidAccess.Decision.DISABLED,
                    RaidAccess.decide(subcommand, false, true, true),
                    subcommand.name());
        }
    }

    @Test
    void parseHandlesDefaultAndCase() {
        assertEquals(RaidAccess.Subcommand.TEST, RaidAccess.parse(null));
        assertEquals(RaidAccess.Subcommand.TEST, RaidAccess.parse(new String[0]));
        assertEquals(RaidAccess.Subcommand.TEST, RaidAccess.parse(new String[] {""}));
        assertEquals(RaidAccess.Subcommand.TEST, RaidAccess.parse(new String[] {"TEST"}));
        assertEquals(RaidAccess.Subcommand.REBUILD, RaidAccess.parse(new String[] {"Rebuild"}));
        assertEquals(RaidAccess.Subcommand.HELP, RaidAccess.parse(new String[] {"nope"}));
    }

    @Test
    void nonAdminCannotGenerateOrReadManagementInfo() {
        for (RaidAccess.Subcommand subcommand :
                new RaidAccess.Subcommand[] {
                    RaidAccess.Subcommand.TEST,
                    RaidAccess.Subcommand.MAP,
                    RaidAccess.Subcommand.REBUILD
                }) {
            assertEquals(RaidAccess.Decision.DENY, decide(subcommand, false, false));
            assertEquals(RaidAccess.Decision.DENY, decide(subcommand, false, true));
        }
        assertEquals(RaidAccess.Decision.DENY, decide(RaidAccess.Subcommand.STATUS, false, false));
    }

    @Test
    void adminCanGenerateAndInspect() {
        for (RaidAccess.Subcommand subcommand : RaidAccess.Subcommand.values()) {
            if (subcommand == RaidAccess.Subcommand.LEAVE) {
                continue;
            }
            assertEquals(RaidAccess.Decision.ALLOW, decide(subcommand, true, false), subcommand.name());
        }
    }

    @Test
    void playersInsideTheRaidCanLeaveAndSeeStatus() {
        assertEquals(RaidAccess.Decision.ALLOW, decide(RaidAccess.Subcommand.LEAVE, false, true));
        assertEquals(RaidAccess.Decision.ALLOW, decide(RaidAccess.Subcommand.STATUS, false, true));
        assertEquals(RaidAccess.Decision.DENY, decide(RaidAccess.Subcommand.LEAVE, false, false));
    }

    @Test
    void helpIsAlwaysAvailableWhenEnabled() {
        assertEquals(RaidAccess.Decision.ALLOW, decide(RaidAccess.Subcommand.HELP, false, false));
    }
}
