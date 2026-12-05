package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** P4 strict allowlist command guard (patrol P1-06). */
final class RaidCommandGuardTest {
    private static final Set<String> DEFAULTS = RaidCommandGuard.DEFAULT_ALLOWED_ROOTS;

    @Test
    void defaultAllowlistMatchesTheDesign() {
        assertEquals(Set.of("raid", "msg", "tell", "w", "r", "reply", "list"), DEFAULTS);
    }

    @Test
    void normalizeRootStripsSlashesWhitespaceNamespaceAndCase() {
        assertEquals("raid", RaidCommandGuard.normalizeRoot("/raid"));
        assertEquals("raid", RaidCommandGuard.normalizeRoot("   /RAID   status "));
        assertEquals("raid", RaidCommandGuard.normalizeRoot("//raid"));
        assertEquals("bag", RaidCommandGuard.normalizeRoot("/fugubags:bag"));
        assertEquals("fugu", RaidCommandGuard.normalizeRoot("/fugu claim"));
        assertEquals("raid", RaidCommandGuard.normalizeRoot("/fuguraid:raid status"));
        assertEquals("auction", RaidCommandGuard.normalizeRoot("/fuguauction:auction sell 100"));
        assertEquals("", RaidCommandGuard.normalizeRoot("/"));
        assertEquals("", RaidCommandGuard.normalizeRoot("   "));
        assertEquals("", RaidCommandGuard.normalizeRoot(null));
    }

    @Test
    void namespaceStrippingOnlyTouchesTheRootToken() {
        assertEquals("foo:bar", RaidCommandGuard.firstArgument("/msg foo:bar"));
        assertEquals("foo:bar", RaidCommandGuard.firstArgument("/msg FOO:BAR"));
        assertEquals("sell", RaidCommandGuard.firstArgument("/fuguauction:auction SELL 100"));
        assertEquals("claim", RaidCommandGuard.firstArgument("/fugu claim"));
        assertEquals("", RaidCommandGuard.firstArgument("/raid"));
        assertEquals("", RaidCommandGuard.firstArgument(null));
        // A colon in the argument is never treated as a namespace.
        assertEquals("raid", RaidCommandGuard.normalizeRoot("/raid foo:bar"));
    }

    @Test
    void raidAndChatRootsAreAllowedInEverySafeSpelling() {
        for (String command :
                new String[] {
                    "/raid leave",
                    "/raid end",
                    "/raid status",
                    "/RAID MAP",
                    "/fuguraid:raid status",
                    "/msg bob hi",
                    "/tell bob hi",
                    "/w bob hi",
                    "/r hi",
                    "/reply hi",
                    "/list"
                }) {
            assertTrue(RaidCommandGuard.isAllowed(command), command);
            assertFalse(RaidCommandGuard.isBlockedCommand(command), command);
        }
    }

    @Test
    void everyBagAuctionAndExternalGuiAliasIsBlocked() {
        for (String command :
                new String[] {
                    "/bag",
                    "/fugubags:bag",
                    "/BACKPACK",
                    "/bp",
                    "/auction",
                    "/auction sell",
                    "/fuguauction:auction sell 100",
                    "/ah",
                    "/fugu claim",
                    "/fugu",
                    "/menu",
                    "/trade",
                    "/shop",
                    "/deathkeep",
                    "/ec",
                    "/enderchest",
                    "/home",
                    "/tpa",
                    "/spawn",
                    "/warp",
                    "/tp",
                    "/back"
                }) {
            assertTrue(RaidCommandGuard.isBlockedCommand(command), command);
            assertFalse(RaidCommandGuard.isAllowed(command), command);
        }
    }

    @Test
    void blockCommandsForOpTrueBlocksEvenOperators() {
        assertTrue(RaidCommandGuard.shouldBlock("/bag", true, true, true));
        assertTrue(RaidCommandGuard.shouldBlock("/auction sell", true, true, true));
        assertTrue(RaidCommandGuard.shouldBlock("/fugubags:bag", true, false, true));
        assertFalse(RaidCommandGuard.shouldBlock("/raid end", true, true, true));
        assertFalse(RaidCommandGuard.shouldBlock("/raid leave", true, false, true));
        assertFalse(RaidCommandGuard.shouldBlock("/msg bob hi", true, false, true));
    }

    @Test
    void blockCommandsForOpFalseLetsOperatorsThroughButNotPlayers() {
        assertFalse(RaidCommandGuard.shouldBlock("/bag", true, true, false));
        assertFalse(RaidCommandGuard.shouldBlock("/auction sell", true, true, false));
        assertTrue(RaidCommandGuard.shouldBlock("/bag", true, false, false));
        assertTrue(RaidCommandGuard.shouldBlock("/ah", true, false, false));
        assertFalse(RaidCommandGuard.shouldBlock("/raid end", true, false, false));
    }

    @Test
    void noGuardingOutsideAnActiveRun() {
        assertFalse(RaidCommandGuard.shouldBlock("/bag", false, false, true));
        assertFalse(RaidCommandGuard.shouldBlock("/auction sell", false, true, true));
        assertFalse(RaidCommandGuard.shouldBlock("/menu", false, false, false));
    }

    @Test
    void customAllowlistReplacesTheDefaults() {
        Set<String> onlyRaid = Set.of("RAID");
        assertTrue(RaidCommandGuard.isAllowed("/raid status", onlyRaid));
        assertFalse(RaidCommandGuard.isAllowed("/msg bob hi", onlyRaid));
        assertTrue(RaidCommandGuard.shouldBlock("/msg bob hi", true, true, true, onlyRaid));
        assertFalse(RaidCommandGuard.shouldBlock("/raid status", true, true, true, onlyRaid));
    }

    @Test
    void nullOrEmptyAllowlistsFailClosed() {
        assertFalse(RaidCommandGuard.isAllowed("/raid status", null));
        assertFalse(RaidCommandGuard.isAllowed("/raid status", Set.of()));
        assertTrue(RaidCommandGuard.shouldBlock("/raid status", true, false, true, null));
        assertTrue(RaidCommandGuard.shouldBlock("/raid status", true, false, false, Set.of()));
        assertFalse(RaidCommandGuard.isAllowed(null));
        assertFalse(RaidCommandGuard.isAllowed(""));
        assertFalse(RaidCommandGuard.isAllowed("/"));
    }
}
