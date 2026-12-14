package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-243a Wave 1b-2: SlotMachineStore strict YAML (section 1.4 R3) semantics. */
class SlotMachineStoreStrictTest {
    @TempDir Path temp;

    private static final UUID WORLD_ID = UUID.randomUUID();
    private static final UUID MACHINE_ID = UUID.randomUUID();

    private String validYaml() {
        return "machines:\n"
                + "  "
                + MACHINE_ID
                + ":\n"
                + "    world-uid: "
                + WORLD_ID
                + "\n"
                + "    world: world\n"
                + "    seat: [10, 64, 10]\n"
                + "    facing: EAST\n"
                + "    blocks:\n"
                + "      - x: 10\n"
                + "        y: 64\n"
                + "        z: 10\n"
                + "        material: DARK_OAK_STAIRS\n"
                + "      - x: 11\n"
                + "        y: 64\n"
                + "        z: 10\n"
                + "        material: JUKEBOX\n";
    }

    @Test
    void missingFileAndCanonicalEmptyLoadSuccessfully() throws Exception {
        SlotMachineStore missing = new SlotMachineStore(temp.toFile(), logger());
        assertTrue(missing.loadedSuccessfully(), "missing file loads as successful empty store");
        assertEquals(1L, missing.loadGeneration());
        assertTrue(missing.all().isEmpty());

        Path file = temp.resolve("slot-machines.yml");
        Files.writeString(file, "machines: {}\n", StandardCharsets.UTF_8);
        SlotMachineStore empty = new SlotMachineStore(temp.toFile(), logger());
        assertTrue(empty.loadedSuccessfully());
        assertEquals(1L, empty.loadGeneration());
        assertTrue(empty.all().isEmpty());
    }

    @Test
    void validFileLoadsAtomicallyAndRoundTrips() throws Exception {
        Path file = temp.resolve("slot-machines.yml");
        Files.writeString(file, validYaml(), StandardCharsets.UTF_8);
        SlotMachineStore store = new SlotMachineStore(temp.toFile(), logger());
        assertTrue(store.loadedSuccessfully());
        assertEquals(1L, store.loadGeneration());
        assertEquals(1, store.all().size());
        SlotMachineStore.Record rec = store.all().iterator().next();
        assertEquals(MACHINE_ID, rec.id());
        assertEquals(WORLD_ID, rec.worldId());
        assertEquals(10, rec.seatX());
        assertEquals(64, rec.seatY());
        assertEquals(2, rec.blocks().size());
        assertEquals("JUKEBOX", rec.blocks().get(1).material());

        store.save();
        String saved = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(saved.contains(MACHINE_ID.toString()), saved);
        SlotMachineStore reloaded = new SlotMachineStore(temp.toFile(), logger());
        assertTrue(reloaded.loadedSuccessfully());
        assertEquals(1, reloaded.all().size());

        // Empty store saves the canonical empty form.
        assertTrue(reloaded.remove(MACHINE_ID) != null);
        assertEquals("machines: {}\n", Files.readString(file, StandardCharsets.UTF_8));
        assertFalse(Files.exists(temp.resolve("slot-machines.yml.tmp")), "tmp must be moved away");
    }

    @Test
    void legacyOptionalKeysDefault() throws Exception {
        Path file = temp.resolve("slot-machines.yml");
        String yaml =
                "machines:\n"
                        + "  "
                        + MACHINE_ID
                        + ":\n"
                        + "    world-uid: "
                        + WORLD_ID
                        + "\n"
                        + "    seat: [1, 2, 3]\n"
                        + "    blocks: []\n";
        Files.writeString(file, yaml, StandardCharsets.UTF_8);
        SlotMachineStore store = new SlotMachineStore(temp.toFile(), logger());
        assertTrue(store.loadedSuccessfully(), "legacy-omitted world/facing must load");
        SlotMachineStore.Record rec = store.all().iterator().next();
        assertEquals("world", rec.worldName());
        assertEquals("SOUTH", rec.facing());
    }

    @Test
    void corruptFilesDegradeWholeStoreAndSuppressWrites() throws Exception {
        Path file = temp.resolve("slot-machines.yml");
        Files.writeString(file, validYaml(), StandardCharsets.UTF_8);
        SlotMachineStore store = new SlotMachineStore(temp.toFile(), logger());
        assertTrue(store.loadedSuccessfully());
        assertEquals(1, store.all().size());
        long generationBefore = store.loadGeneration();

        String[] corruptCases = {
            "",
            "   \n\t \n",
            "machines: {}\nmachines: {}\n",
            "unknown-top: {}\nmachines: {}\n",
            "machines:\n  " + MACHINE_ID + ":\n    world-uid: " + WORLD_ID + "\n    seat: [10.5, 64, 10]\n    blocks: []\n",
            "machines:\n  " + MACHINE_ID + ":\n    world-uid: " + WORLD_ID + "\n    seat: [10, 64]\n    blocks: []\n",
            "machines:\n  " + MACHINE_ID + ":\n    world-uid: not-a-uuid\n    seat: [10, 64, 10]\n    blocks: []\n",
            "machines:\n  " + MACHINE_ID + ":\n    seat: [10, 64, 10]\n    blocks: []\n",
            "machines:\n  " + MACHINE_ID + ":\n    world-uid: " + WORLD_ID + "\n    seat: [10, 64, 10]\n    facing: SIDEWAYS\n    blocks: []\n",
            "machines:\n  " + MACHINE_ID + ":\n    world-uid: " + WORLD_ID + "\n    seat: [10, 64, 10]\n    blocks:\n      - x: 10\n        y: 64\n        z: 10\n",
            "machines:\n  " + MACHINE_ID + ":\n    world-uid: " + WORLD_ID + "\n    seat: [10, 64, 10]\n    blocks: []\n    bogus: 1\n",
            "players: {}\n",
        };
        for (String corrupt : corruptCases) {
            Files.writeString(file, corrupt, StandardCharsets.UTF_8);
            store.load();
            assertFalse(store.loadedSuccessfully(), "corrupt case must degrade: " + abbreviate(corrupt));
            assertEquals(0L, store.loadGeneration(), "failed load resets generation to 0");
            assertEquals(1, store.all().size(), "staging failure must not pollute live map");
            // save()/put/remove suppressed while degraded.
            String before = Files.readString(file, StandardCharsets.UTF_8);
            store.save();
            store.put(
                    new SlotMachineStore.Record(
                            UUID.randomUUID(),
                            WORLD_ID,
                            "world",
                            0,
                            0,
                            0,
                            "SOUTH",
                            List.of()));
            assertNull(store.remove(MACHINE_ID));
            assertEquals(before, Files.readString(file, StandardCharsets.UTF_8));
            assertEquals(1, store.all().size());
            assertTrue(generationBefore > 0);
        }

        // Recovery: valid file again loads and increments generation.
        Files.writeString(file, "machines: {}\n", StandardCharsets.UTF_8);
        store.load();
        assertTrue(store.loadedSuccessfully());
        assertEquals(1L, store.loadGeneration());
        assertTrue(store.all().isEmpty());
    }

    /** Patrol P2: case-variant UUID keys are the same machine and must be rejected, not overwritten. */
    @Test
    void duplicateUuidCaseVariantsAreRejectedWithoutOverwrite() throws Exception {
        Path file = temp.resolve("slot-machines.yml");
        Files.writeString(file, validYaml(), StandardCharsets.UTF_8);
        SlotMachineStore store = new SlotMachineStore(temp.toFile(), logger());
        assertTrue(store.loadedSuccessfully());
        assertEquals(1, store.all().size());

        String upper = MACHINE_ID.toString().toUpperCase(Locale.ROOT);
        String duplicateYaml =
                "machines:\n"
                        + "  "
                        + MACHINE_ID
                        + ":\n"
                        + "    world-uid: "
                        + WORLD_ID
                        + "\n"
                        + "    seat: [10, 64, 10]\n"
                        + "    blocks: []\n"
                        + "  "
                        + upper
                        + ":\n"
                        + "    world-uid: "
                        + WORLD_ID
                        + "\n"
                        + "    seat: [99, 64, 99]\n"
                        + "    blocks: []\n";
        Files.writeString(file, duplicateYaml, StandardCharsets.UTF_8);
        store.load();
        assertFalse(store.loadedSuccessfully(), "normalized duplicate uuid must degrade the store");
        assertEquals(0L, store.loadGeneration());
        assertEquals(1, store.all().size(), "live map must be unpolluted");
        assertEquals(
                10,
                store.all().iterator().next().seatX(),
                "the case-variant second row must not overwrite the first");
    }

    /** Patrol P2: world names containing YAML specials must round-trip through save/load. */
    @Test
    void worldNameWithYamlSpecialsRoundTrips() throws Exception {
        Path dir = temp.resolve("quoted");
        Files.createDirectories(dir);
        SlotMachineStore store = new SlotMachineStore(dir.toFile(), logger());
        assertTrue(store.loadedSuccessfully());

        String nastyWorld = "world: nasty #tag \"quoted\" \\back";
        store.put(
                new SlotMachineStore.Record(
                        MACHINE_ID,
                        WORLD_ID,
                        nastyWorld,
                        10,
                        64,
                        10,
                        "EAST",
                        List.of(new SlotMachineStore.PlacedBlock(11, 64, 10, "JUKEBOX"))));
        assertTrue(store.save(), "save must report success only when the file was replaced");
        String saved = Files.readString(dir.resolve("slot-machines.yml"), StandardCharsets.UTF_8);
        assertTrue(saved.contains("\\\"quoted\\\""), "world name must be YAML-escaped: " + saved);

        SlotMachineStore reloaded = new SlotMachineStore(dir.toFile(), logger());
        assertTrue(reloaded.loadedSuccessfully(), "escaped world name must reload cleanly");
        assertEquals(1, reloaded.all().size());
        assertEquals(nastyWorld, reloaded.all().iterator().next().worldName());
    }

    /** Patrol P2: save IOExceptions must roll back mutations and surface as explicit errors. */
    @Test
    void saveFailureRollsBackPutAndRemoveAndSaveReturnsFalse() throws Exception {
        // dataFolder is a regular file, so createDirectories in save() fails with IOException.
        Path blocker = temp.resolve("blocker");
        Files.writeString(blocker, "x", StandardCharsets.UTF_8);
        SlotMachineStore failing = new SlotMachineStore(blocker.toFile(), logger());
        assertTrue(failing.loadedSuccessfully(), "absent file under a file path loads as empty");
        SlotMachineStore.Record record =
                new SlotMachineStore.Record(
                        MACHINE_ID, WORLD_ID, "world", 10, 64, 10, "SOUTH", List.of());
        assertThrows(IllegalStateException.class, () -> failing.put(record));
        assertTrue(failing.all().isEmpty(), "a failed put must roll back its in-memory mutation");
        assertFalse(failing.save(), "a failed save must not fake success");

        // Healthy store whose target path is replaced by a directory: move must fail.
        Path dir = temp.resolve("savefail");
        Files.createDirectories(dir);
        SlotMachineStore store = new SlotMachineStore(dir.toFile(), logger());
        store.put(record);
        assertEquals(1, store.all().size());
        Path file = dir.resolve("slot-machines.yml");
        Files.delete(file);
        Files.createDirectory(file);
        assertFalse(store.save(), "save onto a directory must report failure");
        assertThrows(IllegalStateException.class, () -> store.remove(MACHINE_ID));
        assertEquals(1, store.all().size(), "a failed remove must roll back its in-memory mutation");
        assertTrue(Files.isDirectory(file));
        assertFalse(
                Files.exists(dir.resolve("slot-machines.yml.tmp")),
                "tmp file must be cleaned up after a failed save");
    }

    private static String abbreviate(String text) {
        String flat = text.replace('\n', ' ').trim();
        return flat.length() <= 80 ? flat : flat.substring(0, 80) + "...";
    }

    private static Logger logger() {
        return Logger.getLogger("SlotMachineStoreStrictTest");
    }
}
