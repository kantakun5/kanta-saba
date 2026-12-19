package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.PlayerCombatStore.LoadHealth;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-257/B222-D025 (P0) preservation tests for {@link PlayerCombatStore}: a normal-empty store
 * saves freely, but an unreadable file or any rejected row blocks replacement (even at shutdown)
 * so the original {@code players.yml} is never overwritten with a partial/empty image; failed
 * preservation/write keeps the dirty flag; delayed/stale generations never clobber newer state;
 * a closed store is sealed against delayed flushes.
 */
final class B257PlayerCombatStoreTest {

    private static PlayerCombatStore newStore(Path dir) {
        return new PlayerCombatStore(dir.toFile(), Logger.getAnonymousLogger());
    }

    private static CombatPlayer reloadPlayer(Path dir, UUID id) {
        PlayerCombatStore fresh = newStore(dir);
        fresh.load();
        return fresh.get(id);
    }

    // -------------------------------------------------------------------------------------------------
    // Normal empty is distinguishable from unreadable/rejected, and saves normally.
    // -------------------------------------------------------------------------------------------------

    @Test
    void missingEmptyAndEmptySectionFilesLoadAsEmptyOkAndSave(@TempDir Path dir) throws Exception {
        // Missing file.
        PlayerCombatStore missing = newStore(dir.resolve("a"));
        missing.load();
        assertEquals(LoadHealth.EMPTY_OK, missing.loadHealth());
        assertFalse(missing.isReplacementBlocked());

        // Zero-byte file.
        Path emptyDir = Files.createDirectory(dir.resolve("b"));
        Files.writeString(emptyDir.resolve("players.yml"), "");
        PlayerCombatStore empty = newStore(emptyDir);
        empty.load();
        assertEquals(LoadHealth.EMPTY_OK, empty.loadHealth());
        assertFalse(empty.isReplacementBlocked());

        // Explicit empty players section.
        Path sectionDir = Files.createDirectory(dir.resolve("c"));
        Files.writeString(sectionDir.resolve("players.yml"), "players: {}\n");
        PlayerCombatStore section = newStore(sectionDir);
        section.load();
        assertEquals(LoadHealth.EMPTY_OK, section.loadHealth());
        assertFalse(section.isReplacementBlocked());

        // Saving from EMPTY_OK works and round-trips through a fresh store (restart).
        UUID id = UUID.randomUUID();
        CombatPlayer player = section.getOrCreate(id);
        player.job(CombatJob.HUNTER);
        player.souls(5);
        section.save(player);
        section.flush();
        assertFalse(section.isDirty());
        CombatPlayer reloaded = reloadPlayer(sectionDir, id);
        assertNotNull(reloaded);
        assertEquals(5, reloaded.souls());
        assertEquals(CombatJob.HUNTER, reloaded.job());
    }

    // -------------------------------------------------------------------------------------------------
    // Mixed / all-rejected / unreadable loads: replacement blocked, original preserved.
    // -------------------------------------------------------------------------------------------------

    @Test
    void mixedRejectedPlayerRowBlocksReplacementEvenAtShutdown(@TempDir Path dir) throws Exception {
        UUID validId = UUID.randomUUID();
        String content =
                String.join(
                        "\n",
                        "players:",
                        "  " + validId + ":",
                        "    job: hunter",
                        "    souls: 7",
                        "  not-a-uuid:",
                        "    job: warrior",
                        "    souls: 999");
        Files.writeString(dir.resolve("players.yml"), content);

        PlayerCombatStore store = newStore(dir);
        store.load();
        assertEquals(LoadHealth.PARTIAL_REJECTED, store.loadHealth());
        assertTrue(store.isReplacementBlocked());
        assertEquals(1, store.rejectedPlayerRows());
        assertEquals(0, store.rejectedSkillRows());
        CombatPlayer valid = store.get(validId);
        assertNotNull(valid);
        assertEquals(7, valid.souls());

        valid.souls(8);
        store.save(valid);
        store.flush();
        store.saveAll();
        store.close(); // shutdown must not replace either
        assertEquals(content, Files.readString(dir.resolve("players.yml")));

        // Restart: the original (including the rejected row) is still there, still blocked.
        PlayerCombatStore restarted = newStore(dir);
        restarted.load();
        assertEquals(LoadHealth.PARTIAL_REJECTED, restarted.loadHealth());
        assertEquals(7, restarted.get(validId).souls());
        assertTrue(Files.readString(dir.resolve("players.yml")).contains("not-a-uuid"));
    }

    @Test
    void allRejectedRowsBlockReplacementAndPreserveOriginal(@TempDir Path dir) throws Exception {
        String content =
                String.join(
                        "\n",
                        "players:",
                        "  bad-one:",
                        "    job: hunter",
                        "    souls: 42",
                        "  bad-two:",
                        "    job: warrior",
                        "    souls: 43");
        Files.writeString(dir.resolve("players.yml"), content);

        PlayerCombatStore store = newStore(dir);
        store.load();
        assertEquals(LoadHealth.ALL_REJECTED, store.loadHealth());
        assertTrue(store.isReplacementBlocked());
        assertEquals(2, store.rejectedPlayerRows());
        assertNull(store.get(UUID.randomUUID()));

        // Even creating a brand-new in-memory row must not overwrite the original at shutdown.
        CombatPlayer created = store.getOrCreate(UUID.randomUUID());
        created.souls(1);
        store.save(created);
        store.close();
        assertEquals(content, Files.readString(dir.resolve("players.yml")));

        PlayerCombatStore restarted = newStore(dir);
        restarted.load();
        assertEquals(LoadHealth.ALL_REJECTED, restarted.loadHealth());
    }

    @Test
    void rejectedSkillRowBlocksReplacementAndPreservesOriginal(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        String content =
                String.join(
                        "\n",
                        "players:",
                        "  " + id + ":",
                        "    job: hunter",
                        "    souls: 4",
                        "    skills:",
                        "      good-uid:",
                        "        skill-id: hunter_rapid",
                        "        level: 2",
                        "        rarity: common",
                        "      bad-uid:",
                        "        skill-id: ''",
                        "        level: 1",
                        "        rarity: common");
        Files.writeString(dir.resolve("players.yml"), content);

        PlayerCombatStore store = newStore(dir);
        store.load();
        assertEquals(LoadHealth.PARTIAL_REJECTED, store.loadHealth());
        assertEquals(0, store.rejectedPlayerRows());
        assertEquals(1, store.rejectedSkillRows());
        CombatPlayer loaded = store.get(id);
        assertNotNull(loaded);
        assertEquals(1, loaded.storage().size());

        loaded.souls(9);
        store.save(loaded);
        store.close();
        assertEquals(content, Files.readString(dir.resolve("players.yml")));
    }

    @Test
    void unreadableYamlBlocksReplacementAndPreservesOriginal(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        String content = "players:\n\t" + id + ": [unclosed\n";
        Files.writeString(dir.resolve("players.yml"), content);

        PlayerCombatStore store = newStore(dir);
        store.load();
        assertEquals(LoadHealth.UNREADABLE, store.loadHealth());
        assertTrue(store.isReplacementBlocked());
        assertNull(store.get(id));

        CombatPlayer created = store.getOrCreate(id);
        created.souls(3);
        store.save(created);
        store.close();
        assertEquals(content, Files.readString(dir.resolve("players.yml")));
    }

    @Test
    void contentWithoutPlayersSectionIsUnreadableNotEmpty(@TempDir Path dir) throws Exception {
        String content = "other:\n  a: 1\n";
        Files.writeString(dir.resolve("players.yml"), content);

        PlayerCombatStore store = newStore(dir);
        store.load();
        assertEquals(LoadHealth.UNREADABLE, store.loadHealth());
        assertTrue(store.isReplacementBlocked());

        store.getOrCreate(UUID.randomUUID());
        store.saveAll();
        assertEquals(content, Files.readString(dir.resolve("players.yml")));
    }

    // -------------------------------------------------------------------------------------------------
    // Preservation / write failures: abort replacement, keep dirty, original untouched.
    // -------------------------------------------------------------------------------------------------

    @Test
    void backupPreservationFailureAbortsReplacementUntilFixed(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store = newStore(dir);
        store.load();
        CombatPlayer player = store.getOrCreate(id);
        player.souls(1);
        store.save(player);
        store.flush();
        String firstImage = Files.readString(dir.resolve("players.yml"));
        assertTrue(firstImage.contains("souls: 1"));

        // Break preservation: players.yml.bak is a non-empty directory, so the verified copy
        // cannot replace it on any platform (an empty directory could be replaced on Windows).
        Files.createDirectory(dir.resolve("players.yml.bak"));
        Files.writeString(dir.resolve("players.yml.bak").resolve("blocker.txt"), "blocker");
        player.souls(2);
        store.save(player);
        store.flush();
        assertTrue(store.isDirty(), "failed preservation must not clear the unsaved state");
        assertEquals(firstImage, Files.readString(dir.resolve("players.yml")));
        assertEquals(1, reloadPlayer(dir, id).souls());

        // Fix preservation: the next flush commits and the backup holds the previous image.
        Files.delete(dir.resolve("players.yml.bak").resolve("blocker.txt"));
        Files.delete(dir.resolve("players.yml.bak"));
        store.flush();
        assertFalse(store.isDirty());
        assertEquals(2, reloadPlayer(dir, id).souls());
        assertTrue(Files.readString(dir.resolve("players.yml.bak")).contains("souls: 1"));
    }

    @Test
    void tempWriteFailureKeepsDirtyAndOriginal(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store = newStore(dir);
        store.load();
        CombatPlayer player = store.getOrCreate(id);
        player.souls(1);
        store.save(player);
        store.flush();
        String firstImage = Files.readString(dir.resolve("players.yml"));

        // Break the temp write: players.yml.tmp is a directory.
        Files.createDirectory(dir.resolve("players.yml.tmp"));
        player.souls(2);
        store.save(player);
        store.flush();
        assertTrue(store.isDirty());
        assertEquals(firstImage, Files.readString(dir.resolve("players.yml")));
        assertEquals(1, reloadPlayer(dir, id).souls());

        // Recover (the failed save may already have cleaned the temp path up).
        Files.deleteIfExists(dir.resolve("players.yml.tmp"));
        store.flush();
        assertFalse(store.isDirty());
        assertEquals(2, reloadPlayer(dir, id).souls());
    }

    // -------------------------------------------------------------------------------------------------
    // Generations: a delayed snapshot must not clear newer unsaved state nor overwrite a newer
    // committed image; closing seals the store against delayed flushes.
    // -------------------------------------------------------------------------------------------------

    @Test
    void delayedSnapshotDoesNotClearNewerUnsavedState(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store = newStore(dir);
        store.load();
        CombatPlayer player = store.getOrCreate(id);
        player.souls(10);
        store.save(player);

        // Simulate a save() landing after the snapshot image was composed but before commit.
        store.setSaveSnapshotHookForTest(
                () -> {
                    player.souls(99);
                    store.save(player);
                });
        store.saveAll();
        assertEquals(2, store.generation());
        assertEquals(1, store.committedGeneration());
        assertTrue(store.isDirty(), "newer unsaved state must remain dirty after the older commit");
        assertEquals(10, reloadPlayer(dir, id).souls(), "the committed snapshot image is generation 1");

        store.setSaveSnapshotHookForTest(null);
        store.flush();
        assertFalse(store.isDirty());
        assertEquals(2, store.committedGeneration());
        assertEquals(99, reloadPlayer(dir, id).souls());
    }

    @Test
    void staleSnapshotDoesNotOverwriteNewerCommittedImage(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store = newStore(dir);
        store.load();
        CombatPlayer player = store.getOrCreate(id);
        player.souls(10);
        store.save(player);

        // Simulate a newer save committing while the older snapshot is still in flight:
        // the reentrant saveAll commits generation 2 first, the outer generation-1 attempt
        // must then abort instead of overwriting it.
        store.setSaveSnapshotHookForTest(
                () -> {
                    store.setSaveSnapshotHookForTest(null);
                    player.souls(77);
                    store.save(player);
                    store.saveAll();
                });
        store.saveAll();
        assertEquals(2, store.committedGeneration());
        assertFalse(store.isDirty(), "the newest image was committed; the stale abort must not re-dirty it");
        assertEquals(77, reloadPlayer(dir, id).souls());
    }

    @Test
    void closeSealsStoreAgainstDelayedFlush(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        PlayerCombatStore store = newStore(dir);
        store.load();
        CombatPlayer player = store.getOrCreate(id);
        player.souls(3);
        store.save(player);
        store.close();
        assertTrue(store.isClosed());
        assertEquals(3, reloadPlayer(dir, id).souls(), "close performs the final flush");

        // Delayed periodic flush / shutdown saveAll after close must not replace the file.
        player.souls(55);
        store.save(player);
        store.flush();
        store.saveAll();
        store.close(); // idempotent
        assertEquals(3, reloadPlayer(dir, id).souls());
    }
}
