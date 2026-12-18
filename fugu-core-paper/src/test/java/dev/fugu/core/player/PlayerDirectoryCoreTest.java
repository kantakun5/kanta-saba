package dev.fugu.core.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDirectoryEntry;
import dev.fugu.api.tab.TabDirectoryLookup;
import dev.fugu.api.tab.TabDirectoryResolution;
import dev.fugu.api.tab.TabDirectoryStatus;
import dev.fugu.core.FuguCore;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** B-134 Core V16 index: fresh DB, login/quit writers, exact-then-prefix search. */
class PlayerDirectoryCoreTest {
    private static final UUID ALICE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID BOBBY = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID NOBODY = UUID.fromString("44444444-4444-4444-8444-444444444444");

    private FuguCore core;
    private PlayerDirectoryCore directory;

    @BeforeEach
    void setUp() {
        core = FuguCore.openInMemory();
        directory = core.playerDirectory();
    }

    @AfterEach
    void tearDown() {
        if (core != null) {
            core.close();
        }
    }

    @Test
    void freshDatabaseAppliesV16WithAnEmptyDirectory() throws Exception {
        try (Statement st = core.engine().connection().createStatement();
                ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_history")) {
            assertTrue(rs.next());
            assertEquals(16, rs.getInt(1));
        }
        try (Statement st = core.engine().connection().createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT name FROM sqlite_master WHERE type='table' AND name='player_directory'")) {
            assertTrue(rs.next(), "player_directory table must exist");
        }
        try (Statement st = core.engine().connection().createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT name FROM sqlite_master WHERE type='index' "
                                        + "AND name='idx_player_directory_name'")) {
            assertTrue(rs.next(), "name index must exist");
        }
        assertEquals(0, directory.indexedCount(), "no backfill: a fresh index is empty");
        assertEquals(TabDirectoryStatus.NOT_FOUND, directory.lookup(ALICE).status());
    }

    @Test
    void loginInsertsAndQuitOnlyMovesLastSeen() {
        directory.recordSeen(ALICE, "Alice", 1_000L);
        TabDirectoryLookup first = directory.lookup(ALICE);
        assertEquals(TabDirectoryStatus.OK, first.status());
        TabDirectoryEntry entry = first.entry().orElseThrow();
        assertEquals("Alice", entry.currentName());
        assertEquals(1_000L, entry.firstSeenEpochMs());
        assertEquals(1_000L, entry.lastSeenEpochMs());

        directory.recordLastSeen(ALICE, 5_000L);
        TabDirectoryEntry afterQuit = directory.lookup(ALICE).entry().orElseThrow();
        assertEquals(1_000L, afterQuit.firstSeenEpochMs(), "first seen must not move");
        assertEquals(5_000L, afterQuit.lastSeenEpochMs());
    }

    @Test
    void quitNeverCreatesOrBackfillsAnEntry() {
        directory.recordLastSeen(NOBODY, 5_000L);
        assertEquals(TabDirectoryStatus.NOT_FOUND, directory.lookup(NOBODY).status());
        assertEquals(0, directory.indexedCount());
    }

    @Test
    void exactNameWinsThenPrefixAmbiguityIsRejected() {
        directory.recordSeen(ALICE, "Alice", 1_000L);
        directory.recordSeen(BOB, "bob", 2_000L);
        directory.recordSeen(BOBBY, "bobby", 3_000L);

        assertEquals("bob", directory.resolve("bob").candidates().get(0).currentName());
        assertEquals(TabDirectoryStatus.AMBIGUOUS, directory.resolve("bo").status());
        assertEquals(TabDirectoryStatus.OK, directory.resolve("ali").status());
        assertEquals("bob", directory.resolve("BOB").candidates().get(0).currentName());
        assertEquals(TabDirectoryStatus.NOT_FOUND, directory.resolve("carol").status());
    }

    @Test
    void uuidResolutionUsesTheIndexNotTheName() {
        directory.recordSeen(ALICE, "Alice", 1_000L);
        assertEquals(
                ALICE,
                directory.resolve(ALICE.toString()).candidates().get(0).playerId());
        assertEquals(TabDirectoryStatus.NOT_FOUND, directory.resolve(NOBODY.toString()).status());
        // Loose UUID forms are names, not ids, so they must not hit the UUID branch.
        assertEquals(TabDirectoryStatus.NOT_FOUND, directory.resolve("1-1-1-1-1").status());
    }

    @Test
    void underscoreIsLiteralNotAWildcard() {
        directory.recordSeen(ALICE, "abc", 1_000L);
        directory.recordSeen(BOB, "ab_c", 2_000L);

        List<TabDirectoryEntry> literal = directory.searchByName("ab_", 10);
        assertEquals(1, literal.size());
        assertEquals("ab_c", literal.get(0).currentName());

        TabDirectoryResolution resolution = directory.resolve("ab_");
        assertEquals(TabDirectoryStatus.OK, resolution.status());
        assertEquals("ab_c", resolution.candidates().get(0).currentName());
    }

    @Test
    void nameChangeKeepsTheUuidAndDoesNotResolveTheOldName() {
        directory.recordSeen(ALICE, "Alice", 1_000L);
        directory.recordSeen(ALICE, "Zed", 4_000L);

        TabDirectoryEntry entry = directory.lookup(ALICE).entry().orElseThrow();
        assertEquals("Zed", entry.currentName());
        assertEquals(1_000L, entry.firstSeenEpochMs());
        assertEquals(4_000L, entry.lastSeenEpochMs());
        assertEquals(TabDirectoryStatus.NOT_FOUND, directory.resolve("Alice").status());
        assertEquals(1, directory.indexedCount());
    }

    @Test
    void searchLimitIsClampedAndIllegalInputIsRejected() {
        directory.recordSeen(ALICE, "Alice", 1_000L);
        assertTrue(directory.searchByName("alice", 0).isEmpty());
        assertEquals(1, directory.searchByName("alice", 5).size());
        assertTrue(directory.searchByName("bad name", 5).isEmpty());
        assertTrue(directory.searchByName(null, 5).isEmpty());
    }

    @Test
    void illegalNamesAreRefusedInsteadOfStored() {
        assertThrows(IllegalArgumentException.class, () -> directory.recordSeen(ALICE, "", 1_000L));
        assertThrows(IllegalArgumentException.class, () -> directory.recordSeen(ALICE, "a b", 1_000L));
        assertThrows(
                IllegalArgumentException.class,
                () -> directory.recordSeen(ALICE, "abcdefghijklmnopq", 1_000L));
        assertEquals(0, directory.indexedCount());
    }

    @Test
    void timestampsNeverMoveBackwardsBelowFirstSeen() {
        directory.recordSeen(ALICE, "Alice", 5_000L);

        // A skewed-clock login with an older timestamp still refreshes the name, but
        // last_seen must not regress below first_seen.
        directory.recordSeen(ALICE, "Alice2", 1_000L);
        TabDirectoryEntry afterSkewedLogin = directory.lookup(ALICE).entry().orElseThrow();
        assertEquals("Alice2", afterSkewedLogin.currentName());
        assertEquals(5_000L, afterSkewedLogin.firstSeenEpochMs());
        assertEquals(5_000L, afterSkewedLogin.lastSeenEpochMs());

        // A skewed-clock quit cannot move last_seen backwards either.
        directory.recordLastSeen(ALICE, 3_000L);
        TabDirectoryEntry afterSkewedQuit = directory.lookup(ALICE).entry().orElseThrow();
        assertEquals(5_000L, afterSkewedQuit.firstSeenEpochMs());
        assertEquals(5_000L, afterSkewedQuit.lastSeenEpochMs());

        // Forward movement still works on both writers.
        directory.recordSeen(ALICE, "Alice2", 7_000L);
        directory.recordLastSeen(ALICE, 9_000L);
        TabDirectoryEntry afterForward = directory.lookup(ALICE).entry().orElseThrow();
        assertEquals(5_000L, afterForward.firstSeenEpochMs(), "first seen must not move");
        assertEquals(9_000L, afterForward.lastSeenEpochMs());
    }

    @Test
    void submittedWritesAreVisibleAfterTheWriterDrains() throws Exception {
        directory.submitSeen(BOB, "bob", 2_000L).get();
        directory.submitLastSeen(BOB, 9_000L).get();
        TabDirectoryEntry entry = directory.lookup(BOB).entry().orElseThrow();
        assertEquals("bob", entry.currentName());
        assertEquals(9_000L, entry.lastSeenEpochMs());
        assertFalse(directory.searchByName("bo", 10).isEmpty());
    }
}
