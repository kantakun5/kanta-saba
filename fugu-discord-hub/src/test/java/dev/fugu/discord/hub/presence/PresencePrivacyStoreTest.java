package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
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
