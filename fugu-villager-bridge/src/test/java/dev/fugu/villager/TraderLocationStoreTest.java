package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.villager.TraderLocationStore.TraderLocation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TraderLocationStoreTest {
    @TempDir Path temp;

    @Test
    void persistsAtomicallyReloadsSortedAndRemovesCleanly() throws Exception {
        Path file = temp.resolve("trader-locations.yml");
        Logger logger = Logger.getLogger("TraderLocationStoreTest");
        TraderLocationStore store = new TraderLocationStore(file, logger);

        UUID uWeapons = UUID.randomUUID();
        UUID uArmor = UUID.randomUUID();
        assertTrue(store.upsert("Weapons", "world", 10.5, 65.0, -30.25, uWeapons, 1_000L));
        assertTrue(store.upsert("armor", "world_nether", 2.0, 70.0, 8.0, uArmor, 2_000L));

        assertTrue(Files.isRegularFile(file));
        try (var stream = Files.list(temp)) {
            assertFalse(
                    stream.anyMatch(p -> p.getFileName().toString().contains(".tmp.")),
                    "temporary file must be cleaned up after atomic move");
        }

        List<TraderLocation> all = store.all();
        assertEquals(2, all.size());
        assertEquals("armor", all.get(0).traderId());
        assertEquals("weapons", all.get(1).traderId());
        assertThrows(UnsupportedOperationException.class, () -> all.add(all.get(0)));

        TraderLocationStore reloaded = new TraderLocationStore(file, logger);
        reloaded.load();
        TraderLocation loadedWeapons = reloaded.get("  WEAPONS ").orElseThrow();
        assertEquals("world", loadedWeapons.worldName());
        assertEquals(10.5, loadedWeapons.x());
        assertEquals(65.0, loadedWeapons.y());
        assertEquals(-30.25, loadedWeapons.z());
        assertEquals(uWeapons, loadedWeapons.entityUuid());
        assertEquals(1_000L, loadedWeapons.updatedAtMs());

        assertTrue(reloaded.remove("weapons"));
        assertFalse(reloaded.remove("weapons"));
        assertEquals(1, reloaded.removeByEntityUuid(uArmor));
        assertEquals(0, reloaded.removeByEntityUuid(uArmor));
        assertTrue(reloaded.all().isEmpty());

        TraderLocationStore afterDelete = new TraderLocationStore(file, logger);
        afterDelete.load();
        assertTrue(afterDelete.all().isEmpty());
    }

    @Test
    void suppressesDiskWriteForTinyMovesAndWritesSignificantMoves() throws Exception {
        Path file = temp.resolve("trader-locations.yml");
        TraderLocationStore store = new TraderLocationStore(file, Logger.getLogger("MoveTest"));
        UUID entityId = UUID.randomUUID();

        assertTrue(store.upsert("food", "world", 100.0, 64.0, 200.0, entityId, 1_000L));
        String originalYaml = Files.readString(file);

        // Distance < 0.5 blocks with same world & UUID -> suppressed (neither memory nor disk changes)
        assertFalse(store.upsert("food", "world", 100.3, 64.1, 200.1, entityId, 9_999L));
        assertEquals(originalYaml, Files.readString(file));
        assertEquals(100.0, store.get("food").orElseThrow().x());
        assertEquals(1_000L, store.get("food").orElseThrow().updatedAtMs());

        // Distance >= 0.5 blocks -> persisted
        assertTrue(store.upsert("food", "world", 100.6, 64.0, 200.0, entityId, 12_000L));
        assertEquals(100.6, store.get("food").orElseThrow().x());
        assertEquals(12_000L, store.get("food").orElseThrow().updatedAtMs());

        // Same coordinate but different entity UUID -> persisted
        UUID newEntity = UUID.randomUUID();
        assertTrue(store.upsert("food", "world", 100.6, 64.0, 200.0, newEntity, 13_000L));
        assertEquals(newEntity, store.get("food").orElseThrow().entityUuid());
        store.flush();
    }

    @Test
    void skipsCorruptYamlAndBadEntriesSafelyAndValidatesRecord() throws Exception {
        Path file = temp.resolve("trader-locations.yml");
        Files.writeString(file, "traders: [unclosed_yaml");
        Logger logger = Logger.getLogger("CorruptTest");
        TraderLocationStore store = new TraderLocationStore(file, logger);
        store.load();
        assertTrue(store.all().isEmpty());

        UUID validUuid = UUID.randomUUID();
        Files.writeString(
                file,
                """
                traders:
                  bad_coord:
                    world: world
                    x: not_a_number
                    y: 64.0
                    z: 0.0
                  bad_uuid:
                    world: world
                    x: 1.0
                    y: 64.0
                    z: 1.0
                    entityUuid: not-a-uuid
                  blank_world:
                    world: ""
                    x: 1.0
                    y: 64.0
                    z: 1.0
                  potion:
                    world: world
                    x: 12.5
                    y: 65.0
                    z: -4.5
                    entityUuid: %s
                    updatedAtMs: 777
                """
                        .formatted(validUuid));

        store.load();
        assertEquals(1, store.all().size());
        assertEquals("potion", store.all().get(0).traderId());
        assertEquals(validUuid, store.all().get(0).entityUuid());

        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderLocation("", "world", 0, 0, 0, validUuid, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TraderLocation("potion", "world", Double.NaN, 0, 0, validUuid, 0));
    }
}
