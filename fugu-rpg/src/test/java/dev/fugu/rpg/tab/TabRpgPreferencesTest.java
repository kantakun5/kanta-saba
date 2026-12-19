package dev.fugu.rpg.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TabRpgPreferencesTest {
    @TempDir Path dir;

    private TabRpgPreferences store() {
        return new TabRpgPreferences(dir.resolve("tab-rpg.yml"), Logger.getGlobal());
    }

    @Test
    void defaultIsPublicAndNoRepresentative() {
        TabRpgPreferences prefs = store();
        prefs.load();
        UUID id = UUID.randomUUID();
        assertTrue(prefs.lifetimeXpPublic(id));
        assertTrue(prefs.afkPublic(id));
        assertEquals("", prefs.representativeJob(id));
        assertFalse(prefs.corrupt());
    }

    @Test
    void hiddenAndRepresentativeSurviveAReload() {
        UUID id = UUID.randomUUID();
        TabRpgPreferences prefs = store();
        prefs.load();
        prefs.setLifetimeXpPublic(id, false);
        prefs.setAfkPublic(id, false);
        prefs.setRepresentativeJob(id, "Miner");

        TabRpgPreferences reloaded = store();
        reloaded.load();
        assertFalse(reloaded.lifetimeXpPublic(id));
        assertFalse(reloaded.afkPublic(id));
        assertEquals("Miner", reloaded.representativeJob(id));
    }

    @Test
    void publicExplicitlyCanBeRestored() {
        UUID id = UUID.randomUUID();
        TabRpgPreferences prefs = store();
        prefs.load();
        prefs.setLifetimeXpPublic(id, false);
        prefs.setLifetimeXpPublic(id, true);
        assertTrue(prefs.lifetimeXpPublic(id));
        assertEquals(0, prefs.size());
    }

    @Test
    void unknownVisibilityTokenIsHiddenNotPublic() throws Exception {
        UUID id = UUID.randomUUID();
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("tab-rpg.yml"),
                "players:\n  " + id + ":\n    lifetime-xp: yes\n    afk: maybe\n");
        TabRpgPreferences prefs = store();
        prefs.load();
        assertFalse(prefs.lifetimeXpPublic(id));
        assertFalse(prefs.afkPublic(id));
    }

    @Test
    void brokenStoreFallsBackToHidden() throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tab-rpg.yml"), "players: [this is not a section\n");
        TabRpgPreferences prefs = store();
        prefs.load();
        assertTrue(prefs.corrupt());
        UUID id = UUID.randomUUID();
        assertFalse(prefs.lifetimeXpPublic(id));
        assertFalse(prefs.afkPublic(id));
    }

    @Test
    void saveOnCorruptStorePreservesBrokenFileAndStaysFailClosedOnReload() throws Exception {
        String broken = "players: [this is not a section\n";
        Files.createDirectories(dir);
        Path file = dir.resolve("tab-rpg.yml");
        Files.writeString(file, broken);
        TabRpgPreferences prefs = store();
        prefs.load();
        assertTrue(prefs.corrupt());

        // The shutdown path must not replace the broken file with an empty all-public YAML.
        prefs.save();
        assertEquals(broken, Files.readString(file));
        assertFalse(Files.exists(dir.resolve("tab-rpg.yml.tmp")));

        TabRpgPreferences reloaded = store();
        reloaded.load();
        assertTrue(reloaded.corrupt());
        UUID id = UUID.randomUUID();
        assertFalse(reloaded.lifetimeXpPublic(id));
        assertFalse(reloaded.afkPublic(id));

        // An explicit change is still the repair path: it clears corrupt and persists again.
        prefs.setLifetimeXpPublic(id, false);
        assertFalse(prefs.corrupt());
        TabRpgPreferences repaired = store();
        repaired.load();
        assertFalse(repaired.corrupt());
        assertFalse(repaired.lifetimeXpPublic(id));
    }

    @Test
    void nonUuidKeyMarksTheStoreCorrupt() throws Exception {
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("tab-rpg.yml"),
                "players:\n  not-a-uuid:\n    lifetime-xp: public\n");
        TabRpgPreferences prefs = store();
        prefs.load();
        assertTrue(prefs.corrupt());
        assertFalse(prefs.lifetimeXpPublic(UUID.randomUUID()));
    }

    @Test
    void saveLeavesNoTemporaryFile() {
        TabRpgPreferences prefs = store();
        prefs.load();
        prefs.setRepresentativeJob(UUID.randomUUID(), "Miner");
        assertFalse(Files.exists(dir.resolve("tab-rpg.yml.tmp")));
        assertTrue(Files.isRegularFile(dir.resolve("tab-rpg.yml")));
    }

    @Test
    void clearRepresentativeRemovesTheEntry() {
        UUID id = UUID.randomUUID();
        TabRpgPreferences prefs = store();
        prefs.load();
        prefs.setRepresentativeJob(id, "Miner");
        prefs.clearRepresentativeJob(id);
        assertEquals("", prefs.representativeJob(id));
        assertEquals(0, prefs.size());
    }

    @Test
    void explicitChangeRepairsACorruptStoreInOneSnapshot() throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tab-rpg.yml"), "players: [broken\n");
        UUID id = UUID.randomUUID();
        TabRpgPreferences prefs = store();
        prefs.load();
        assertTrue(prefs.corrupt());
        prefs.setLifetimeXpPublic(id, true);
        assertFalse(prefs.corrupt());
        TabRpgPreferences.PlayerPreferences value = prefs.effective(id);
        assertTrue(value.lifetimeXpPublic());
        // The untouched field stays on the non-public side; a repair must not publish everything.
        assertFalse(value.afkPublic());
        assertEquals("", value.representativeJob());
    }

    @Test
    void loadReplacesTheSnapshotOnlyAfterTheWholeFileParses() throws Exception {
        UUID id = UUID.randomUUID();
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tab-rpg.yml"), "players: [broken\n");
        TabRpgPreferences prefs = store();
        prefs.load();
        assertTrue(prefs.corrupt());

        Files.writeString(
                dir.resolve("tab-rpg.yml"),
                "players:\n  " + id + ":\n    lifetime-xp: hidden\n    afk: hidden\n    representative-job: Miner\n");
        prefs.load();
        assertFalse(prefs.corrupt());
        TabRpgPreferences.PlayerPreferences value = prefs.effective(id);
        assertFalse(value.lifetimeXpPublic());
        assertFalse(value.afkPublic());
        assertEquals("Miner", value.representativeJob());
    }

    @Test
    void updateSwapsACompleteSnapshotAndKeepsOldRecordsUsable() {
        UUID id = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        TabRpgPreferences prefs = store();
        prefs.load();
        prefs.setLifetimeXpPublic(id, false);
        prefs.setAfkPublic(id, false);
        prefs.setRepresentativeJob(id, "Miner");
        prefs.setRepresentativeJob(other, "Farmer");

        TabRpgPreferences.PlayerPreferences old = prefs.effective(id);
        prefs.setRepresentativeJob(id, "Woodcutter");

        // The record captured before the swap is immutable and still complete.
        assertEquals(new TabRpgPreferences.PlayerPreferences(false, false, "Miner"), old);
        TabRpgPreferences.PlayerPreferences now = prefs.effective(id);
        assertFalse(now.lifetimeXpPublic());
        assertFalse(now.afkPublic());
        assertEquals("Woodcutter", now.representativeJob());
        // Another player's entry is preserved by the copy-on-write swap.
        assertEquals("Farmer", prefs.effective(other).representativeJob());
    }

    @Test
    void nullRootPlayersIsCorruptHiddenAndSavePreservesFile() throws Exception {
        // Every present-null root shape must stay hidden for everyone, and save() must not
        // overwrite the broken file with an empty (all-public) store.
        Files.createDirectories(dir);
        Path file = dir.resolve("tab-rpg.yml");
        String[] damagedShapes = {
            "players:\n",
            "players: null\n",
            "players: ~\n",
            "players: # comment\n",
            "players: null\t# comment\n",
            "players: ~\t# comment\n",
            "players:\t# comment\n",
        };
        for (String damaged : damagedShapes) {
            Files.writeString(file, damaged);
            TabRpgPreferences prefs = store();
            prefs.load();
            assertTrue(prefs.corrupt(), () -> "not corrupt for: " + damaged.replace("\n", "\\n"));
            UUID id = UUID.randomUUID();
            assertFalse(prefs.lifetimeXpPublic(id));
            assertFalse(prefs.afkPublic(id));
            assertEquals("", prefs.representativeJob(id));

            prefs.save();
            assertEquals(damaged, Files.readString(file));
            assertFalse(Files.exists(dir.resolve("tab-rpg.yml.tmp")));
        }
    }

    @Test
    void nullNestedEntriesAreCorruptHiddenAndSavePreservesFile() throws Exception {
        // SnakeYAML drops null-valued player entries and leaves, so each shape below would
        // otherwise fall back to the public default for that player (fail-open).
        Files.createDirectories(dir);
        Path file = dir.resolve("tab-rpg.yml");
        UUID id = UUID.randomUUID();
        String[] damagedShapes = {
            "players:\n  " + id + ":\n",
            "players:\n  " + id + ": null\n",
            "players:\n  " + id + ": ~\n",
            "players:\n  " + id + ": null\t# comment\n",
            "players: {" + id + ": null}\n",
            "players: {" + id + ":}\n",
            "players: {" + id + ": {lifetime-xp:}}\n",
            "players:\n  " + id + ":\n    lifetime-xp:\n    afk: public\n",
            "players:\n  " + id + ":\n    lifetime-xp: null\n    afk: public\n",
            "players:\n  " + id + ":\n    lifetime-xp:\t# comment\n    afk: public\n",
            "players:\n  " + id + ":\n    afk:\n",
            "players:\n  " + id + ":\n    representative-job:\n    afk: public\n",
            "players:\n  " + id + ": {lifetime-xp:}\n",
            "players:\n  " + id + ": {lifetime-xp: null}\n",
        };
        for (String damaged : damagedShapes) {
            Files.writeString(file, damaged);
            TabRpgPreferences prefs = store();
            prefs.load();
            assertTrue(prefs.corrupt(), () -> "not corrupt for: " + damaged.replace("\n", "\\n"));
            assertFalse(prefs.lifetimeXpPublic(id));
            assertFalse(prefs.afkPublic(id));
            assertEquals("", prefs.representativeJob(id));
            prefs.save();
            assertEquals(damaged, Files.readString(file));
            assertFalse(Files.exists(dir.resolve("tab-rpg.yml.tmp")));
        }
    }

    @Test
    void duplicatePlayersRootIsCorruptHiddenAndSavePreservesFile() throws Exception {
        Files.createDirectories(dir);
        Path file = dir.resolve("tab-rpg.yml");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String[] damagedShapes = {
            "players:\n  " + first + ":\n    lifetime-xp: hidden\n"
                    + "players:\n  " + second + ":\n    lifetime-xp: hidden\n",
            "players: {}\n" + "players:\n  " + first + ":\n    lifetime-xp: hidden\n",
        };
        for (String damaged : damagedShapes) {
            Files.writeString(file, damaged);
            TabRpgPreferences prefs = store();
            prefs.load();
            assertTrue(prefs.corrupt(), () -> "not corrupt for: " + damaged.replace("\n", "\\n"));
            assertFalse(prefs.lifetimeXpPublic(first));
            assertFalse(prefs.lifetimeXpPublic(second));
            assertFalse(prefs.afkPublic(UUID.randomUUID()));
            prefs.save();
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test
    void validNestedEntriesAndFlowAreNotCorrupt() throws Exception {
        Files.createDirectories(dir);
        Path file = dir.resolve("tab-rpg.yml");
        UUID id = UUID.randomUUID();

        // Block form with trailing comments stays healthy; a job name that merely
        // contains a null-like substring is not a null token.
        Files.writeString(
                file,
                "players:\n  " + id + ": # player\n    lifetime-xp: hidden # xp\n"
                        + "    afk: public # afk\n    representative-job: Nullstone\n");
        TabRpgPreferences prefs = store();
        prefs.load();
        assertFalse(prefs.corrupt());
        assertFalse(prefs.lifetimeXpPublic(id));
        assertTrue(prefs.afkPublic(id));
        assertEquals("Nullstone", prefs.representativeJob(id));

        // Flow form with complete values stays healthy.
        Files.writeString(
                file,
                "players: {" + id + ": {lifetime-xp: hidden, afk: public,"
                        + " representative-job: Miner}}\n");
        TabRpgPreferences flow = store();
        flow.load();
        assertFalse(flow.corrupt());
        assertFalse(flow.lifetimeXpPublic(id));
        assertTrue(flow.afkPublic(id));
        assertEquals("Miner", flow.representativeJob(id));
    }

    @Test
    void emptyAndCommentOnlyFilesAreLegitimateEmptyStores() throws Exception {
        Files.createDirectories(dir);
        Path file = dir.resolve("tab-rpg.yml");
        for (String empty : new String[] {"", "# not written yet\n"}) {
            Files.writeString(file, empty);
            TabRpgPreferences prefs = store();
            prefs.load();
            assertFalse(prefs.corrupt());
            UUID id = UUID.randomUUID();
            assertTrue(prefs.lifetimeXpPublic(id));
            assertTrue(prefs.afkPublic(id));
            assertEquals("", prefs.representativeJob(id));
        }
    }

    @Test
    void emptyFlowPlayersIsLegitimateEmptyStore() throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tab-rpg.yml"), "players: {}\n");
        TabRpgPreferences prefs = store();
        prefs.load();
        assertFalse(prefs.corrupt());
        UUID id = UUID.randomUUID();
        assertTrue(prefs.lifetimeXpPublic(id));
        assertTrue(prefs.afkPublic(id));
    }

    @Test
    void commentedPlayersWithValidEntriesIsHealthy() throws Exception {
        UUID id = UUID.randomUUID();
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("tab-rpg.yml"),
                "players: # comment\n  " + id + ":\n    lifetime-xp: hidden\n    afk: hidden\n");
        TabRpgPreferences prefs = store();
        prefs.load();
        assertFalse(prefs.corrupt());
        assertFalse(prefs.lifetimeXpPublic(id));
        assertFalse(prefs.afkPublic(id));
        assertTrue(prefs.lifetimeXpPublic(UUID.randomUUID()));
    }

    @Test
    void concurrentReadersSeeOldOrNewButNeverAPartialOrMissingMap() throws Exception {
        UUID changing = UUID.randomUUID();
        UUID stable = UUID.randomUUID();
        TabRpgPreferences prefs = store();
        prefs.load();
        prefs.setRepresentativeJob(changing, "Miner");
        prefs.setRepresentativeJob(stable, "Farmer");

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean stop = new AtomicBoolean(false);
        Thread reader =
                new Thread(
                        () -> {
                            try {
                                while (!stop.get()) {
                                    TabRpgPreferences.PlayerPreferences value =
                                            prefs.effective(changing);
                                    if (value == null) {
                                        throw new AssertionError("reader saw no record");
                                    }
                                    String job = value.representativeJob();
                                    if (!job.equals("Miner")
                                            && !job.equals("Woodcutter")
                                            && !job.isEmpty()) {
                                        throw new AssertionError("partial job value: " + job);
                                    }
                                    // A write for one player must never drop another player's row.
                                    TabRpgPreferences.PlayerPreferences fixed =
                                            prefs.effective(stable);
                                    if (!"Farmer".equals(fixed.representativeJob())) {
                                        throw new AssertionError("other player's row was lost");
                                    }
                                }
                            } catch (Throwable ex) {
                                failure.set(ex);
                            }
                        },
                        "tab-preferences-reader");
        reader.start();
        try {
            for (int i = 0; i < 50; i++) {
                prefs.setRepresentativeJob(changing, i % 2 == 0 ? "Miner" : "Woodcutter");
                prefs.setLifetimeXpPublic(changing, i % 2 == 0);
                prefs.setAfkPublic(changing, i % 3 == 0);
            }
        } finally {
            stop.set(true);
            reader.join(5_000L);
        }
        assertNull(failure.get(), () -> "reader failed: " + failure.get());
    }
}
