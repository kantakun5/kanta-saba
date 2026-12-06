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
