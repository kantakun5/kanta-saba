package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * R3-P0-01 / R4-P0-01 recovery store: YAML round-trip, restart simulation, injected write/move/
 * delete failures, corrupt-file quarantine and read-only degraded fail-closed behavior.
 */
final class RaidRecoveryStoreTest {
    private static final Logger LOGGER = Logger.getLogger("RaidRecoveryStoreTest");
    private static final UUID PLAYER =
            UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    static {
        LOGGER.setLevel(Level.OFF);
    }

    private static RaidRecoveryStore.StoredPendingItem item(
            String key,
            String b64,
            int count,
            boolean outcomeUnknown,
            boolean overworld,
            int remSeq) {
        return new RaidRecoveryStore.StoredPendingItem(
                key, b64, count, outcomeUnknown, overworld, remSeq);
    }

    private static RaidRecoveryStore.StoredRecoveryEntry entry(UUID uuid) {
        return new RaidRecoveryStore.StoredRecoveryEntry(
                uuid,
                "world_the_end",
                -123.5,
                64.25,
                45.75,
                90.5f,
                -12.25f,
                "run-7",
                List.of(
                        item(
                                "raid:p4:run-7:" + uuid + ":extract:slot41",
                                "U0VMRl9PVkVS",
                                3,
                                false,
                                true,
                                0),
                        item(
                                "raid:p4:run-7:" + uuid + ":timeout:craft1",
                                "VElNRURfT1VU",
                                7,
                                true,
                                false,
                                2)));
    }

    private static RaidRecoveryStore.StoredRecoveryEntry differentEntry(UUID uuid) {
        return new RaidRecoveryStore.StoredRecoveryEntry(
                uuid,
                "different_world",
                9.0,
                9.0,
                9.0,
                1.0f,
                2.0f,
                "run-other",
                List.of(item("raid:p4:run-other:" + uuid + ":extract:slot0", "REVG", 1, false, false, 0)));
    }

    @Test
    void saveAndReloadFromANewStorePreservesEveryField(@TempDir Path tempDir) {
        Path file = tempDir.resolve("pending-recoveries.yml");
        RaidRecoveryStore.StoredRecoveryEntry expected = entry(PLAYER);

        assertTrue(new RaidRecoveryStore(file, LOGGER).save(Map.of(PLAYER, expected)));
        assertTrue(Files.exists(file), "save must create the real YAML file");

        // A brand-new instance simulates a server/JVM restart.
        Map<UUID, RaidRecoveryStore.StoredRecoveryEntry> loaded =
                new RaidRecoveryStore(file, LOGGER).load();

        assertEquals(1, loaded.size());
        RaidRecoveryStore.StoredRecoveryEntry actual = loaded.get(PLAYER);
        assertNotNull(actual);
        assertEquals(expected, actual, "record equality must survive save -> new store load");
        assertEquals(PLAYER, actual.playerId());
        assertEquals("world_the_end", actual.worldName());
        assertEquals(-123.5, actual.x(), 0.0);
        assertEquals(64.25, actual.y(), 0.0);
        assertEquals(45.75, actual.z(), 0.0);
        assertEquals(90.5f, actual.yaw());
        assertEquals(-12.25f, actual.pitch());
        assertEquals("run-7", actual.settledRunId());
        assertEquals(2, actual.items().size());

        RaidRecoveryStore.StoredPendingItem selfOverflow = actual.items().get(0);
        assertEquals("raid:p4:run-7:" + PLAYER + ":extract:slot41", selfOverflow.idempotencyKey());
        assertEquals("U0VMRl9PVkVS", selfOverflow.itemB64());
        assertEquals(3, selfOverflow.count());
        assertFalse(selfOverflow.outcomeUnknown());
        assertTrue(selfOverflow.overworld());
        assertEquals(0, selfOverflow.remSeq());

        RaidRecoveryStore.StoredPendingItem timeoutKept = actual.items().get(1);
        assertEquals("raid:p4:run-7:" + PLAYER + ":timeout:craft1", timeoutKept.idempotencyKey());
        assertEquals("VElNRURfT1VU", timeoutKept.itemB64());
        assertEquals(7, timeoutKept.count());
        assertTrue(timeoutKept.outcomeUnknown());
        assertFalse(timeoutKept.overworld());
        assertEquals(2, timeoutKept.remSeq());
    }

    @Test
    void savingAnEmptyMapDeletesTheFileAndReloadsEmpty(@TempDir Path tempDir) {
        Path file = tempDir.resolve("pending-recoveries.yml");
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);
        assertTrue(store.save(Map.of(PLAYER, entry(PLAYER))));
        assertTrue(Files.exists(file));

        assertTrue(store.save(Map.of()));

        assertFalse(Files.exists(file), "empty snapshot must delete the YAML file");
        assertFalse(
                Files.exists(tempDir.resolve("pending-recoveries.yml.tmp")),
                "temporary file must not be left behind");
        assertTrue(new RaidRecoveryStore(file, LOGGER).load().isEmpty());
    }

    @Test
    void missingFileLoadsAsAnEmptyMapOnFirstBoot(@TempDir Path tempDir) {
        Path file = tempDir.resolve("does-not-exist.yml");
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);

        Map<UUID, RaidRecoveryStore.StoredRecoveryEntry> loaded = store.load();

        assertTrue(loaded.isEmpty());
        assertFalse(Files.exists(file), "load must not create the file");
    }

    @Test
    void savingEmptyMapWhenNoFileExistsIsSafe(@TempDir Path tempDir) {
        Path file = tempDir.resolve("pending-recoveries.yml");
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);

        assertTrue(store.save(Map.of()));

        assertFalse(Files.exists(file));
        assertTrue(new RaidRecoveryStore(file, LOGGER).load().isEmpty());
    }

    @Test
    void writeFailureReturnsFalseAndKeepsTheExistingFile(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        assertTrue(new RaidRecoveryStore(file, LOGGER).save(Map.of(PLAYER, entry(PLAYER))));
        byte[] before = Files.readAllBytes(file);

        RecoveryFileOps ops = RecoveryFileOps.normal();
        ops.failWrite = true;
        RaidRecoveryStore failing = new RaidRecoveryStore(file, LOGGER, ops);

        assertFalse(failing.save(Map.of(PLAYER, differentEntry(PLAYER))));
        assertArrayEquals(
                before, Files.readAllBytes(file), "write failure must not corrupt the old file");
    }

    @Test
    void moveFailureReturnsFalseAndKeepsTheExistingFile(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        assertTrue(new RaidRecoveryStore(file, LOGGER).save(Map.of(PLAYER, entry(PLAYER))));
        byte[] before = Files.readAllBytes(file);

        RecoveryFileOps ops = RecoveryFileOps.normal();
        ops.failMove = true;
        RaidRecoveryStore failing = new RaidRecoveryStore(file, LOGGER, ops);

        assertFalse(failing.save(Map.of(PLAYER, differentEntry(PLAYER))));
        assertArrayEquals(
                before, Files.readAllBytes(file), "move failure must leave the old file intact");
    }

    @Test
    void deleteFailureOnEmptySaveReturnsFalse(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        assertTrue(new RaidRecoveryStore(file, LOGGER).save(Map.of(PLAYER, entry(PLAYER))));
        byte[] before = Files.readAllBytes(file);

        RecoveryFileOps ops = RecoveryFileOps.normal();
        ops.failDelete = true;
        RaidRecoveryStore failing = new RaidRecoveryStore(file, LOGGER, ops);

        assertFalse(failing.save(Map.of()));
        assertTrue(Files.exists(file), "a failed delete must not silently lose the file");
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test
    void syntaxCorruptYamlIsUnreadableDegradedAndLeavesOriginalUntouched(@TempDir Path tempDir)
            throws IOException {
        // B-230 §3.3: parse failure is "original unreadable" - degraded, file left in place,
        // and every save (including shutdown auto-save) is refused.
        Path file = tempDir.resolve("pending-recoveries.yml");
        byte[] corrupt = "players: [broken".getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);

        assertTrue(store.load().isEmpty());
        assertTrue(store.isDegraded());
        assertEquals(RaidRecoveryStore.LoadStatus.UNREADABLE_DEGRADED, store.lastLoadReport().status());
        assertNull(store.lastQuarantinedPath());
        assertTrue(Files.exists(file), "the original must stay in place for operator repair");
        assertArrayEquals(corrupt, Files.readAllBytes(file));

        assertFalse(store.save(Map.of(PLAYER, entry(PLAYER))));
        assertFalse(store.save(Map.of()));
        assertArrayEquals(corrupt, Files.readAllBytes(file));

        // Restart: still degraded, still untouched.
        RaidRecoveryStore restarted = new RaidRecoveryStore(file, LOGGER);
        assertTrue(restarted.load().isEmpty());
        assertTrue(restarted.isDegraded());
        assertArrayEquals(corrupt, Files.readAllBytes(file));
    }

    @Test
    void invalidRootSchemaIsUnreadableDegraded(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        byte[] invalid = "version: 1\nplayers: not-a-section\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, invalid);
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);

        assertTrue(store.load().isEmpty());
        assertTrue(store.isDegraded());
        assertEquals(RaidRecoveryStore.LoadStatus.UNREADABLE_DEGRADED, store.lastLoadReport().status());
        assertArrayEquals(invalid, Files.readAllBytes(file));
    }

    @Test
    void zeroByteFileIsCorruptQuarantinedAndResetsGeneration(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);
        assertTrue(store.load().isEmpty());
        assertEquals(1L, store.loadGeneration());
        assertFalse(store.isDegraded(), "missing-file load explicitly clears degraded state");

        Files.write(file, new byte[0]);
        assertTrue(store.load().isEmpty());
        assertFalse(store.loadedSuccessfully(), "0-byte truncated file must not be a success");
        assertEquals(0L, store.loadGeneration());
        assertNotNull(store.lastQuarantinedPath(), "0-byte file must be quarantined");
        assertFalse(Files.exists(file));
    }

    @Test
    void whitespaceOnlyFileIsEmptyNormal(@TempDir Path tempDir) throws IOException {
        // Merged semantics: whitespace-only content is main's EMPTY_NORMAL (B-230
        // classification); only a zero-length file remains corrupt-quarantined above.
        Path file = tempDir.resolve("pending-recoveries.yml");
        Files.writeString(file, "  \n\t ", StandardCharsets.UTF_8);
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);

        assertTrue(store.load().isEmpty());
        assertTrue(store.loadedSuccessfully(), "whitespace-only file loads as a normal empty store");
        assertEquals(1L, store.loadGeneration());
        assertFalse(store.isDegraded());
        assertEquals(RaidRecoveryStore.LoadStatus.EMPTY_NORMAL, store.lastLoadReport().status());
        assertNull(store.lastQuarantinedPath());
        assertTrue(Files.exists(file));
    }

    @Test
    void quarantineFailureEntersDegradedModeAndRefusesEverySave(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        byte[] corrupt = ":: not yaml ::".getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);

        RecoveryFileOps ops = RecoveryFileOps.normal();
        ops.failMove = true;
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER, ops);

        assertTrue(store.load().isEmpty());
        assertTrue(store.isDegraded(), "failed quarantine must force read-only degraded mode");
        assertNull(store.lastQuarantinedPath());
        assertTrue(Files.exists(file), "the original file must be left untouched");
        assertArrayEquals(corrupt, Files.readAllBytes(file));

        assertFalse(store.save(Map.of(PLAYER, entry(PLAYER))));
        assertFalse(store.save(Map.of()));
    }

    @Test
    void readFailureIsUnreadableDegradedAndRefusesEverySave(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        assertTrue(new RaidRecoveryStore(file, LOGGER).save(Map.of(PLAYER, entry(PLAYER))));
        byte[] before = Files.readAllBytes(file);

        RecoveryFileOps ops = RecoveryFileOps.normal();
        ops.failRead = true;
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER, ops);

        assertTrue(store.load().isEmpty());
        assertTrue(store.isDegraded(), "read failure must force read-only degraded mode");
        assertEquals(RaidRecoveryStore.LoadStatus.UNREADABLE_DEGRADED, store.lastLoadReport().status());
        assertNull(store.lastQuarantinedPath());
        assertArrayEquals(before, Files.readAllBytes(file));

        assertFalse(store.save(Map.of(PLAYER, differentEntry(PLAYER))));
        assertFalse(store.save(Map.of()));
        assertArrayEquals(
                before, Files.readAllBytes(file), "degraded store must never touch the original");
    }

    private static final UUID PLAYER2 =
            UUID.fromString("00000000-0000-0000-0000-0000000000a2");

    private static String mixedYaml() {
        return """
                version: 1
                players:
                  %s:
                    worldName: world
                    x: 1.0
                    y: 64.0
                    z: 2.0
                    yaw: 0.0
                    pitch: 0.0
                    settledRunId: run-good
                    items:
                      0:
                        idempotencyKey: raid:p4:run-good:%s:extract:slot0
                        itemB64: R09PRA==
                        count: 2
                        outcomeUnknown: false
                        overworld: false
                        remSeq: 0
                  not-a-uuid:
                    worldName: world
                    x: 0.0
                  %s:
                    worldName: world
                    x: 3.0
                    y: 64.0
                    z: 4.0
                    yaw: 0.0
                    pitch: 0.0
                    settledRunId: run-mixed
                    items:
                      0:
                        idempotencyKey: raid:p4:run-mixed:%s:timeout:slot1
                        itemB64: R09PRA==
                        count: 5
                        outcomeUnknown: true
                        overworld: false
                        remSeq: 0
                      1:
                        idempotencyKey: raid:p4:run-mixed:%s:timeout:slot2
                        itemB64: ""
                        count: 0
                """.formatted(PLAYER, PLAYER, PLAYER2, PLAYER2, PLAYER2);
    }

    @Test
    void mixedRowsKeepValidEntriesAndPreserveOriginalCopyBeforeAnySave(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        String original = mixedYaml();
        Files.writeString(file, original, StandardCharsets.UTF_8);
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);

        Map<UUID, RaidRecoveryStore.StoredRecoveryEntry> loaded = store.load();

        assertEquals(2, loaded.size(), "both valid player entries survive");
        assertEquals(1, loaded.get(PLAYER).items().size());
        assertEquals(
                RaidRecoveryStore.LoadStatus.PARTIAL_REJECTED, store.lastLoadReport().status());
        assertEquals(2, store.lastLoadReport().acceptedCount());
        assertEquals(2, store.lastLoadReport().rejectedCount(), "bad UUID entry + bad item");
        assertFalse(store.isDegraded());

        // Only the good item of the mixed player survives; the malformed item is isolated.
        var mixedPlayer = loaded.get(PLAYER2);
        assertNotNull(mixedPlayer);
        assertEquals(1, mixedPlayer.items().size());
        assertEquals(5, mixedPlayer.items().get(0).count());
        assertTrue(mixedPlayer.items().get(0).outcomeUnknown());

        // Original bytes preserved by copy before any replacement is allowed.
        Path quarantined = store.lastQuarantinedPath();
        assertNotNull(quarantined);
        assertTrue(
                quarantined.getFileName().toString().startsWith("pending-recoveries.yml.corrupt-"));
        assertEquals(original, Files.readString(quarantined, StandardCharsets.UTF_8));
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8), "original still in place");

        // Save now replaces the file with the accepted subset only; restart loads clean.
        assertTrue(store.save(loaded));
        RaidRecoveryStore restarted = new RaidRecoveryStore(file, LOGGER);
        Map<UUID, RaidRecoveryStore.StoredRecoveryEntry> reloaded = restarted.load();
        assertEquals(2, reloaded.size());
        assertEquals(RaidRecoveryStore.LoadStatus.OK, restarted.lastLoadReport().status());
        assertEquals(1, reloaded.get(PLAYER2).items().size());
    }

    @Test
    void allRowsRejectedIsDegradedAndLeavesOriginalUntouchedAcrossRestart(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        String original =
                "version: 1\nplayers:\n  not-a-uuid:\n    worldName: world\n    x: 0.0\n";
        Files.writeString(file, original, StandardCharsets.UTF_8);
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER);

        assertTrue(store.load().isEmpty());
        assertTrue(store.isDegraded());
        assertEquals(
                RaidRecoveryStore.LoadStatus.ALL_REJECTED_DEGRADED, store.lastLoadReport().status());
        assertNull(store.lastQuarantinedPath(), "all-rejected must not quarantine-move the only copy");
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));

        assertFalse(store.save(Map.of(PLAYER, entry(PLAYER))));
        assertFalse(store.save(Map.of()), "shutdown auto-save must be refused while degraded");
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));

        RaidRecoveryStore restarted = new RaidRecoveryStore(file, LOGGER);
        assertTrue(restarted.load().isEmpty());
        assertTrue(restarted.isDegraded(), "restart must stay degraded until repaired");
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void partialLoadCopyFailureKeepsValidRowsInMemoryButRefusesSaves(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("pending-recoveries.yml");
        String original = mixedYaml();
        Files.writeString(file, original, StandardCharsets.UTF_8);

        RecoveryFileOps ops = RecoveryFileOps.normal();
        ops.failCopy = true;
        RaidRecoveryStore store = new RaidRecoveryStore(file, LOGGER, ops);

        Map<UUID, RaidRecoveryStore.StoredRecoveryEntry> loaded = store.load();
        assertEquals(2, loaded.size(), "valid rows remain available in memory");
        assertTrue(store.isDegraded(), "failed preservation must force degraded mode");
        assertEquals(
                RaidRecoveryStore.LoadStatus.PARTIAL_REJECTED, store.lastLoadReport().status());
        assertNull(store.lastLoadReport().quarantinedPathOrNull());
        assertNull(store.lastQuarantinedPath());
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));

        assertFalse(store.save(loaded));
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void blankAndEmptyPlayersSectionAreNormalEmpty(@TempDir Path tempDir) throws IOException {
        Path blank = tempDir.resolve("blank.yml");
        Files.writeString(blank, "  \n", StandardCharsets.UTF_8);
        RaidRecoveryStore blankStore = new RaidRecoveryStore(blank, LOGGER);
        assertTrue(blankStore.load().isEmpty());
        assertFalse(blankStore.isDegraded());
        assertEquals(
                RaidRecoveryStore.LoadStatus.EMPTY_NORMAL, blankStore.lastLoadReport().status());
        assertTrue(blankStore.save(Map.of(PLAYER, entry(PLAYER))), "normal empty may save");

        Path emptyPlayers = tempDir.resolve("empty-players.yml");
        Files.writeString(emptyPlayers, "version: 1\nplayers: {}\n", StandardCharsets.UTF_8);
        RaidRecoveryStore emptyStore = new RaidRecoveryStore(emptyPlayers, LOGGER);
        assertTrue(emptyStore.load().isEmpty());
        assertFalse(emptyStore.isDegraded());
        assertEquals(
                RaidRecoveryStore.LoadStatus.EMPTY_NORMAL, emptyStore.lastLoadReport().status());
    }
}
