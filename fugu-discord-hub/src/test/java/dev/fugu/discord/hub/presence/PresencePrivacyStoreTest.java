package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PresencePrivacyStoreTest {
    private static final Logger LOG = Logger.getLogger("presence-privacy-test");

    @TempDir Path dir;

    @Test
    void missingFileMeansPublic() {
        PresencePrivacyStore store = new PresencePrivacyStore(dir.resolve("presence-privacy.yml"), LOG);
        UUID player = UUID.randomUUID();
        assertEquals(PresencePrivacyStore.Visibility.PUBLIC, store.visibility(player));
        assertTrue(store.isPublic(player));
        assertFalse(store.isCorrupt());
        assertEquals(0, store.hiddenCount());
    }

    @Test
    void hiddenChoiceSurvivesReload() {
        Path file = dir.resolve("presence-privacy.yml");
        UUID player = UUID.randomUUID();
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);

        assertTrue(store.setPublic(player, false));
        assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(player));
        assertEquals(1, store.hiddenCount());

        PresencePrivacyStore reloaded = new PresencePrivacyStore(file, LOG);
        assertEquals(PresencePrivacyStore.Visibility.HIDDEN, reloaded.visibility(player));
        assertEquals(1, reloaded.hiddenCount());
    }

    @Test
    void publicChoiceRemovesTheEntry() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        UUID player = UUID.randomUUID();
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
        assertTrue(store.setPublic(player, false));

        assertTrue(store.setPublic(player, true));
        assertEquals(PresencePrivacyStore.Visibility.PUBLIC, store.visibility(player));
        assertEquals(0, store.hiddenCount());

        PresencePrivacyStore reloaded = new PresencePrivacyStore(file, LOG);
        assertEquals(PresencePrivacyStore.Visibility.PUBLIC, reloaded.visibility(player));
        assertFalse(Files.readString(file).contains(player.toString()));
    }

    @Test
    void onlyThePresenceFileIsWritten() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
        assertTrue(store.setPublic(UUID.randomUUID(), false));

        try (var files = Files.list(dir)) {
            List<String> names = files.map(p -> p.getFileName().toString()).sorted().toList();
            assertEquals(List.of("presence-privacy.yml"), names);
        }
    }

    @Test
    void brokenYamlFailsClosedAndRefusesWrites() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        Files.writeString(file, "presence: [unclosed\n");
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);

        assertTrue(store.isCorrupt());
        assertEquals(
                PresencePrivacyStore.Visibility.HIDDEN, store.visibility(UUID.randomUUID()));
        assertFalse(store.setPublic(UUID.randomUUID(), true));
        assertEquals(
                PresencePrivacyStore.Visibility.HIDDEN, store.visibility(UUID.randomUUID()));
    }

    @Test
    void nonMapPresenceRootFailsClosed() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        Files.writeString(file, "presence: broken\n");
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);

        assertTrue(store.isCorrupt());
        assertEquals(
                PresencePrivacyStore.Visibility.HIDDEN, store.visibility(UUID.randomUUID()));
    }

    @Test
    void nonUuidKeyFailsClosedForEveryone() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        UUID hiddenPlayer = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Files.writeString(
                file, "presence:\n  not-a-uuid: hidden\n  " + hiddenPlayer + ": hidden\n");
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);

        assertTrue(store.isCorrupt());
        assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(hiddenPlayer));
        assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(other));
        assertFalse(store.isPublic(other));
        // Partial entries are discarded and writes are refused while the file is damaged.
        assertEquals(0, store.hiddenCount());
        assertFalse(store.setPublic(hiddenPlayer, true));
        assertFalse(store.setPublic(other, true));
    }

    @Test
    void nullRootPresenceIsCorruptHiddenAndRefusesWrites() throws IOException {
        // Every present-null root shape must stay hidden for everyone and refuse writes, so
        // the broken file is preserved instead of being republished as public.
        Path file = dir.resolve("presence-privacy.yml");
        String[] damagedShapes = {
            "presence:\n",
            "presence: null\n",
            "presence: ~\n",
            "presence: # comment\n",
            "presence: null\t# comment\n",
            "presence: ~\t# comment\n",
            "presence:\t# comment\n",
        };
        for (String damaged : damagedShapes) {
            Files.writeString(file, damaged);
            PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
            UUID player = UUID.randomUUID();

            assertTrue(store.isCorrupt(), () -> "not corrupt for: " + damaged.replace("\n", "\\n"));
            assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(player));
            assertFalse(store.isPublic(player));
            assertFalse(store.setPublic(player, true));
            assertFalse(store.setPublic(player, false));
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test
    void nullNestedEntriesAreCorruptHiddenAndRefuseWrites() throws IOException {
        // SnakeYAML drops null-valued player entries, so each shape below would otherwise
        // publish that player (fail-open) instead of keeping them hidden.
        Path file = dir.resolve("presence-privacy.yml");
        UUID player = UUID.randomUUID();
        String[] damagedShapes = {
            "presence:\n  " + player + ":\n",
            "presence:\n  " + player + ": null\n",
            "presence:\n  " + player + ": ~\n",
            "presence:\n  " + player + ": null\t# comment\n",
            "presence: {" + player + ": null}\n",
            "presence: {" + player + ":}\n",
        };
        for (String damaged : damagedShapes) {
            Files.writeString(file, damaged);
            PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
            assertTrue(store.isCorrupt(), () -> "not corrupt for: " + damaged.replace("\n", "\\n"));
            assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(player));
            assertEquals(
                    PresencePrivacyStore.Visibility.HIDDEN, store.visibility(UUID.randomUUID()));
            assertFalse(store.setPublic(player, true));
            assertFalse(store.setPublic(player, false));
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test
    void duplicatePresenceRootIsCorruptHiddenAndRefusesWrites() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        String[] damagedShapes = {
            "presence:\n  " + first + ": hidden\npresence:\n  " + second + ": hidden\n",
            "presence: {}\npresence:\n  " + first + ": hidden\n",
        };
        for (String damaged : damagedShapes) {
            Files.writeString(file, damaged);
            PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
            assertTrue(store.isCorrupt(), () -> "not corrupt for: " + damaged.replace("\n", "\\n"));
            assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(first));
            assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(second));
            assertEquals(
                    PresencePrivacyStore.Visibility.HIDDEN, store.visibility(UUID.randomUUID()));
            assertFalse(store.setPublic(first, true));
            assertFalse(store.setPublic(second, true));
            assertEquals(damaged, Files.readString(file));
        }
    }

    @Test
    void validFlowAndCommentedEntriesAreNotCorrupt() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        UUID player = UUID.randomUUID();

        Files.writeString(file, "presence: {" + player + ": hidden}\n");
        PresencePrivacyStore flow = new PresencePrivacyStore(file, LOG);
        assertFalse(flow.isCorrupt());
        assertEquals(PresencePrivacyStore.Visibility.HIDDEN, flow.visibility(player));
        assertEquals(PresencePrivacyStore.Visibility.PUBLIC, flow.visibility(UUID.randomUUID()));

        Files.writeString(file, "presence:\n  " + player + ": hidden # opted out\n");
        PresencePrivacyStore commented = new PresencePrivacyStore(file, LOG);
        assertFalse(commented.isCorrupt());
        assertEquals(PresencePrivacyStore.Visibility.HIDDEN, commented.visibility(player));
        assertEquals(
                PresencePrivacyStore.Visibility.PUBLIC, commented.visibility(UUID.randomUUID()));
    }

    @Test
    void emptyAndCommentOnlyFilesAreLegitimateEmptyStores() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        for (String empty : new String[] {"", "# not written yet\n"}) {
            Files.writeString(file, empty);
            PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
            UUID player = UUID.randomUUID();
            assertFalse(store.isCorrupt());
            assertEquals(PresencePrivacyStore.Visibility.PUBLIC, store.visibility(player));
            assertTrue(store.isPublic(player));
        }
    }

    @Test
    void emptyFlowPresenceIsLegitimateEmptyStore() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        Files.writeString(file, "presence: {}\n");
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
        UUID player = UUID.randomUUID();
        assertFalse(store.isCorrupt());
        assertEquals(PresencePrivacyStore.Visibility.PUBLIC, store.visibility(player));
    }

    @Test
    void commentedPresenceWithValidEntryIsHealthy() throws IOException {
        Path file = dir.resolve("presence-privacy.yml");
        UUID hiddenPlayer = UUID.randomUUID();
        Files.writeString(file, "presence: # comment\n  " + hiddenPlayer + ": hidden\n");
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
        assertFalse(store.isCorrupt());
        assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(hiddenPlayer));
        assertEquals(PresencePrivacyStore.Visibility.PUBLIC, store.visibility(UUID.randomUUID()));
    }

    @Test
    void concurrentReadersNeverSeeClearedSnapshot() throws Exception {
        Path file = dir.resolve("presence-privacy.yml");
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
        List<UUID> alwaysHidden =
                List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        for (UUID player : alwaysHidden) {
            assertTrue(store.setPublic(player, false));
        }
        UUID toggled = UUID.randomUUID();
        AtomicBoolean writing = new AtomicBoolean(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable reader = () -> {
            try {
                while (writing.get()) {
                    for (UUID player : alwaysHidden) {
                        if (store.visibility(player) != PresencePrivacyStore.Visibility.HIDDEN) {
                            throw new AssertionError("always-hidden player became visible");
                        }
                    }
                    if (store.hiddenCount() < alwaysHidden.size()) {
                        throw new AssertionError("reader saw a cleared intermediate snapshot");
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
                writing.set(false);
            }
        };
        Thread first = new Thread(reader, "privacy-reader-1");
        Thread second = new Thread(reader, "privacy-reader-2");
        first.start();
        second.start();
        try {
            for (int i = 0; i < 30; i++) {
                assertTrue(store.setPublic(toggled, i % 2 != 0));
            }
        } finally {
            writing.set(false);
        }
        first.join(10_000L);
        second.join(10_000L);
        assertFalse(first.isAlive());
        assertFalse(second.isAlive());
        assertTrue(failure.get() == null, () -> String.valueOf(failure.get()));
    }

    @Test
    void failedSaveKeepsThePreviousState() throws IOException {
        Path blocker = dir.resolve("blocker");
        Files.writeString(blocker, "not a directory");
        Path file = blocker.resolve("presence-privacy.yml");
        PresencePrivacyStore store = new PresencePrivacyStore(file, LOG);
        UUID player = UUID.randomUUID();

        assertFalse(store.setPublic(player, false));
        assertTrue(store.isPublic(player));
        assertEquals(0, store.hiddenCount());
        assertFalse(Files.exists(file));
    }

    @Test
    void nullPlayerIsNeverPublished() {
        PresencePrivacyStore store = new PresencePrivacyStore(dir.resolve("presence-privacy.yml"), LOG);
        assertEquals(PresencePrivacyStore.Visibility.HIDDEN, store.visibility(null));
        assertFalse(store.isPublic(null));
    }
}
