package dev.fugu.jukebox.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-243a Wave 1a: JukeboxRegistry loadGeneration / loadedSuccessfully staging semantics. */
class JukeboxRegistryLoadGenerationTest {
    @Test
    void loadGenerationStartsAtZeroAndIncrementsOnEachSuccessfulLoad(@TempDir Path tempDir)
            throws Exception {
        Path file = tempDir.resolve("registry.ndjson");
        JukeboxRegistry registry = new JukeboxRegistry(file);
        assertEquals(0L, registry.loadGeneration());
        assertFalse(registry.isLoadedSuccessfully());

        registry.load();
        assertEquals(1L, registry.loadGeneration(), "missing file is a successful empty load");
        assertTrue(registry.isLoadedSuccessfully());

        registry.load();
        assertEquals(2L, registry.loadGeneration());
        assertTrue(registry.isLoadedSuccessfully());

        registry.registerPlaced(UUID.randomUUID(), new BlockKey(UUID.randomUUID(), 1, 64, 1));
        JukeboxRegistry reloaded = new JukeboxRegistry(file);
        assertEquals(0L, reloaded.loadGeneration());
        assertFalse(reloaded.isLoadedSuccessfully());
        reloaded.load();
        assertEquals(1L, reloaded.loadGeneration());
        assertTrue(reloaded.isLoadedSuccessfully());
        assertEquals(1, reloaded.findAllActive().size());
    }

    @Test
    void failedLoadResetsGenerationToZeroAndClearsLoadedSuccessfully(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("registry.ndjson");
        JukeboxRegistry registry = new JukeboxRegistry(file);
        registry.load();
        assertEquals(1L, registry.loadGeneration());
        assertTrue(registry.isLoadedSuccessfully());

        // 0xFF is never valid UTF-8, so AtomicFileStore.readNdjson fails the load.
        Files.write(file, new byte[] {(byte) 0xFF, (byte) 0xFE, 0x41});
        assertThrows(IOException.class, registry::load);
        assertEquals(0L, registry.loadGeneration(), "a failed load must reset the generation to 0");
        assertFalse(registry.isLoadedSuccessfully());
        assertTrue(registry.findAllActive().isEmpty());
    }

    @Test
    void corruptRowFailsWholeLoadWithoutPollutingExistingMap(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("registry.ndjson");
        JukeboxRegistry registry = new JukeboxRegistry(file);
        registry.load();
        UUID owner = UUID.randomUUID();
        UUID oldId =
                registry.registerPlaced(owner, new BlockKey(UUID.randomUUID(), 1, 64, 1)).instanceId();
        assertEquals(1L, registry.loadGeneration());

        // One valid staged row followed by one corrupt row: the whole load must fail
        // and the previously loaded map must remain untouched (no partial swap).
        String validRow =
                "{\"instanceId\":\"" + UUID.randomUUID() + "\",\"ownerUuid\":\"" + owner
                        + "\",\"state\":\"PLACED\",\"version\":1,\"nonce\":\"n\",\"worldUuid\":\""
                        + UUID.randomUUID() + "\",\"blockX\":2,\"blockY\":64,\"blockZ\":2,"
                        + "\"activeTrackId\":\"\",\"activeAlbumId\":\"\",\"albumIndex\":0,"
                        + "\"positionMs\":0,\"paused\":false,\"updatedAtMs\":1}";
        Files.writeString(
                file, validRow + "\n{\"instanceId\":\"not-a-uuid\"}\n", StandardCharsets.UTF_8);

        assertThrows(IOException.class, registry::load);
        assertEquals(0L, registry.loadGeneration(), "any corrupt row resets the generation to 0");
        assertFalse(registry.isLoadedSuccessfully());
        assertEquals(1, registry.findAllActive().size(), "staged valid row must not leak into the live map");
        assertEquals(oldId, registry.findAllActive().get(0).instanceId(), "old map must be unpolluted");

        Files.delete(file);
        registry.load();
        assertEquals(1L, registry.loadGeneration(), "the next successful load increments from 0");
        assertTrue(registry.isLoadedSuccessfully());
        assertTrue(registry.findAllActive().isEmpty());
    }
}
