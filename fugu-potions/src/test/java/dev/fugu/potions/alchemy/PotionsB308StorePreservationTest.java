package dev.fugu.potions.alchemy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.potions.PotionKind;
import dev.fugu.potions.alchemy.AlchemyCauldronStore.BlockPosKey;
import dev.fugu.potions.alchemy.AlchemyCauldronStore.FurnaceRecord;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.BlockPos;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Facing;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-308 Lane 1: strict-load / preservation / rollback contract for the two potions stores.
 * No JUnit assumptions are used (skipped must stay 0); symlink creation is only wrapped so
 * environments without symlink privilege still run every other assertion.
 */
class PotionsB308StorePreservationTest {
    private static final Logger LOG = Logger.getLogger("PotionsB308StorePreservationTest");
    private static final byte[] INVALID_UTF8 = new byte[] {(byte) 0xFF, (byte) 0xFE, 'x', '\n'};

    // ---------------------------------------------------------------- progress store

    @Test
    void progressAbsentCanonicalEmptyAndRoundTrip(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-progress.yml");
        UUID pid = UUID.randomUUID();

        AlchemyProgressStore store = new AlchemyProgressStore(file, LOG);
        store.load();
        assertTrue(store.isLoadedSuccessfully());
        assertFalse(store.isDegraded());
        assertEquals(1L, store.loadGeneration());
        assertEquals(0, store.snapshot(pid).totalBrews());

        // Saving the empty store writes the canonical empty form, never 0 bytes.
        assertTrue(store.trySaveSync());
        assertEquals("players: {}\n", Files.readString(file, StandardCharsets.UTF_8));

        AlchemyProgressStore.BrewProgressResult result =
                store.recordFuguBrew(pid, PotionKind.MAGNET, false, false);
        assertTrue(result.newDiscovery());
        assertTrue(result.xpGained() > 0);
        store.shutdown();

        AlchemyProgressStore reloaded = new AlchemyProgressStore(file, LOG);
        reloaded.load();
        assertTrue(reloaded.isLoadedSuccessfully());
        AlchemyProgressStore.ProgressSnapshot snap = reloaded.snapshot(pid);
        assertEquals(1, snap.totalBrews());
        assertEquals(1, snap.discoveredCount());
        assertEquals(Integer.valueOf(1), snap.discoveredCounts().get("magnet"));
        reloaded.shutdown();

        // A canonical-empty file loads healthy and stays canonical after a save.
        Path emptyFile = dir.resolve("empty-progress.yml");
        Files.writeString(emptyFile, "players: {}\n", StandardCharsets.UTF_8);
        AlchemyProgressStore emptyStore = new AlchemyProgressStore(emptyFile, LOG);
        emptyStore.load();
        assertTrue(emptyStore.isLoadedSuccessfully());
        assertEquals(1L, emptyStore.loadGeneration());
        emptyStore.saveSync();
        assertEquals("players: {}\n", Files.readString(emptyFile, StandardCharsets.UTF_8));
        emptyStore.shutdown();
    }

    @Test
    void progressCorruptVariantsPreserveOriginalAndSuppressWrites(@TempDir Path dir) throws Exception {
        Map<String, byte[]> cases = new LinkedHashMap<>();
        cases.put("zero-byte", new byte[0]);
        cases.put("blank", "   \n\n".getBytes(StandardCharsets.UTF_8));
        cases.put("comment-only", "# only a comment\n".getBytes(StandardCharsets.UTF_8));
        cases.put("invalid-utf8", INVALID_UTF8);
        cases.put("syntax-broken", ":::not: [valid: yaml\n".getBytes(StandardCharsets.UTF_8));
        cases.put("duplicate-keys", "players: {}\nplayers: {}\n".getBytes(StandardCharsets.UTF_8));
        cases.put("root-empty-map", "{}\n".getBytes(StandardCharsets.UTF_8));
        cases.put("section-missing", "other: {}\n".getBytes(StandardCharsets.UTF_8));
        cases.put("section-null", "players:\n".getBytes(StandardCharsets.UTF_8));
        cases.put("section-non-map", "players: 123\n".getBytes(StandardCharsets.UTF_8));

        UUID pid = UUID.randomUUID();
        int index = 0;
        for (Map.Entry<String, byte[]> entry : cases.entrySet()) {
            Path caseDir = Files.createDirectories(dir.resolve("progress-case-" + index++));
            Path file = caseDir.resolve("alchemy-progress.yml");
            Files.write(file, entry.getValue());

            AlchemyProgressStore store = new AlchemyProgressStore(file, LOG);
            store.load();
            assertProgressDegraded(store, file, entry.getValue(), entry.getKey());
            assertPreservationCopyExists(caseDir, entry.getValue(), entry.getKey());

            AlchemyProgressStore.BrewProgressResult brew =
                    store.recordFuguBrew(pid, PotionKind.MAGNET, false, false);
            assertEquals(new AlchemyProgressStore.BrewProgressResult(false, 0, 1, 1, 0, false), brew, entry.getKey());
            assertEquals(0, store.recordVanillaBrew(pid, false).xpGained(), entry.getKey());
            assertNull(store.tryToggleMinigame(pid), entry.getKey());
            assertTrue(store.toggleMinigame(pid), "degraded toggle falls back to snapshot default: " + entry.getKey());
            assertFalse(store.needsCompletionReward(pid), entry.getKey());
            assertFalse(store.markCompletionRewardClaimed(pid), entry.getKey());
            assertFalse(store.trySaveSync(), entry.getKey());
            store.saveSync();
            assertEquals(0, store.snapshot(pid).totalBrews(), entry.getKey());
            store.shutdown();
            assertArrayEquals(entry.getValue(), Files.readAllBytes(file), entry.getKey());
        }

        // A directory at the target path is a non-regular file: rejected, never written to.
        Path dirCase = Files.createDirectories(dir.resolve("progress-directory-case"));
        Path dirFile = Files.createDirectory(dirCase.resolve("alchemy-progress.yml"));
        AlchemyProgressStore dirStore = new AlchemyProgressStore(dirFile, LOG);
        dirStore.load();
        assertFalse(dirStore.isLoadedSuccessfully());
        assertTrue(dirStore.isDegraded());
        assertEquals(0L, dirStore.loadGeneration());
        dirStore.saveSync();
        dirStore.shutdown();
        assertTrue(Files.isDirectory(dirFile));
    }

    @Test
    void progressInvalidRowsDegrade(@TempDir Path dir) throws Exception {
        UUID pid = UUID.randomUUID();
        String pidStr = pid.toString();
        String upper = pidStr.toUpperCase(Locale.ROOT);
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("non-uuid-key", "players:\n  not-a-uuid:\n    xp: 1\n");
        cases.put(
                "case-duplicate-uuid",
                "players:\n  " + pidStr + ":\n    xp: 1\n  " + upper + ":\n    xp: 2\n");
        cases.put("unknown-row-key", progressRow(pidStr, "xp: 1", "bogus: 1"));
        cases.put("negative-xp", progressRow(pidStr, "xp: -1"));
        cases.put("float-xp", progressRow(pidStr, "xp: 1.5"));
        cases.put("string-xp", progressRow(pidStr, "xp: \"10\""));
        cases.put("non-boolean-flag", progressRow(pidStr, "minigame-enabled: 1"));
        cases.put("rank-out-of-range", progressRow(pidStr, "rank-level: 99"));
        cases.put("empty-row", "players:\n  " + pidStr + ": {}\n");
        cases.put("non-map-row", "players:\n  " + pidStr + ": 7\n");
        cases.put("unknown-kind", progressRow(pidStr, "discovered:", "  unknown_kind: 1"));
        cases.put("uppercase-kind", progressRow(pidStr, "discovered:", "  MAGNET: 1"));
        cases.put("zero-discovered", progressRow(pidStr, "discovered:", "  magnet: 0"));
        cases.put("discovered-non-map", progressRow(pidStr, "discovered: 7"));

        int index = 0;
        for (Map.Entry<String, String> entry : cases.entrySet()) {
            Path caseDir = Files.createDirectories(dir.resolve("progress-row-" + index++));
            Path file = caseDir.resolve("alchemy-progress.yml");
            byte[] original = entry.getValue().getBytes(StandardCharsets.UTF_8);
            Files.write(file, original);

            AlchemyProgressStore store = new AlchemyProgressStore(file, LOG);
            store.load();
            assertProgressDegraded(store, file, original, entry.getKey());
            store.saveSync();
            store.shutdown();
            assertArrayEquals(original, Files.readAllBytes(file), entry.getKey());
        }
    }

    @Test
    void progressHealthyReloadThenCorruptRetainsRunningMemory(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-progress.yml");
        UUID pid = UUID.randomUUID();
        AlchemyProgressStore store = new AlchemyProgressStore(file, LOG);
        store.load();
        store.recordFuguBrew(pid, PotionKind.MAGNET, false, false);
        assertTrue(store.trySaveSync());
        AlchemyProgressStore.ProgressSnapshot before = store.snapshot(pid);
        assertEquals(1, before.totalBrews());

        byte[] corrupt = "players: 123\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertTrue(store.isDegraded());
        assertEquals(0L, store.loadGeneration());
        assertEquals(before, store.snapshot(pid), "failed reload must not touch running memory");
        store.shutdown();
        assertEquals(before, store.snapshot(pid));
        assertArrayEquals(corrupt, Files.readAllBytes(file), "shutdown must not overwrite while degraded");
    }

    @Test
    void progressSaveFailureRollsBackToggleAndClaim(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-progress.yml");
        UUID pid = UUID.randomUUID();
        AlchemyProgressStore store = new AlchemyProgressStore(file, LOG);
        store.load();
        store.recordFuguBrew(pid, PotionKind.MAGNET, false, false);
        assertTrue(store.trySaveSync());
        assertTrue(store.snapshot(pid).minigameEnabled());
        assertFalse(store.snapshot(pid).completionRewardClaimed());

        // Inject a save failure: replace the target file with a directory.
        Files.delete(file);
        Path dirTarget = Files.createDirectory(file);
        assertNull(store.tryToggleMinigame(pid));
        assertTrue(store.snapshot(pid).minigameEnabled(), "failed toggle must roll back");
        assertTrue(store.toggleMinigame(pid), "legacy toggle falls back to the unchanged snapshot");
        assertFalse(store.markCompletionRewardClaimed(pid));
        assertFalse(store.snapshot(pid).completionRewardClaimed(), "failed claim must roll back");

        UUID newPid = UUID.randomUUID();
        assertNull(store.tryToggleMinigame(newPid));
        assertTrue(store.snapshot(newPid).minigameEnabled(), "rolled-back new row must be removed");
        assertEquals(0, store.snapshot(newPid).totalBrews());

        // Removing the injected directory lets shutdown persist the (unchanged) memory.
        Files.delete(dirTarget);
        store.shutdown();
        AlchemyProgressStore reloaded = new AlchemyProgressStore(file, LOG);
        reloaded.load();
        assertTrue(reloaded.isLoadedSuccessfully());
        AlchemyProgressStore.ProgressSnapshot snap = reloaded.snapshot(pid);
        assertTrue(snap.minigameEnabled());
        assertFalse(snap.completionRewardClaimed());
        assertEquals(1, snap.discoveredCount());
        reloaded.shutdown();
    }

    // ---------------------------------------------------------------- cauldron store

    @Test
    void cauldronAbsentCanonicalEmptyAndRoundTrip(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-cauldrons.yml");
        UUID owner = UUID.randomUUID();

        AlchemyCauldronStore store = new AlchemyCauldronStore(file, LOG);
        store.load();
        assertTrue(store.isLoadedSuccessfully());
        assertFalse(store.isDegraded());
        assertEquals(1L, store.loadGeneration());
        assertTrue(store.trySaveSync());
        assertEquals("cauldrons: {}\n", Files.readString(file, StandardCharsets.UTF_8));

        FurnaceRecord rec = store.put("world", 10, 64, -20, Facing.SOUTH, owner);
        assertNotNull(rec);
        assertEquals(1, store.countByOwner(owner));
        store.shutdown();

        AlchemyCauldronStore reloaded = new AlchemyCauldronStore(file, LOG);
        reloaded.load();
        assertTrue(reloaded.isLoadedSuccessfully());
        FurnaceRecord loaded = reloaded.findById(rec.id());
        assertNotNull(loaded);
        assertEquals(rec.origin(), loaded.origin());
        assertEquals(Facing.SOUTH, loaded.facing());
        assertEquals(owner, loaded.ownerUuid());
        assertEquals(rec.placedAtMs(), loaded.placedAtMs());

        // Removing the last furnace writes the canonical empty form, never 0 bytes.
        assertNotNull(reloaded.removeById(rec.id()));
        assertEquals("cauldrons: {}\n", Files.readString(file, StandardCharsets.UTF_8));
        reloaded.shutdown();

        AlchemyCauldronStore emptyReload = new AlchemyCauldronStore(file, LOG);
        emptyReload.load();
        assertTrue(emptyReload.isLoadedSuccessfully());
        assertTrue(emptyReload.all().isEmpty());
        emptyReload.shutdown();

        Path emptyFile = dir.resolve("empty-cauldrons.yml");
        Files.writeString(emptyFile, "cauldrons: {}\n", StandardCharsets.UTF_8);
        AlchemyCauldronStore emptyStore = new AlchemyCauldronStore(emptyFile, LOG);
        emptyStore.load();
        assertTrue(emptyStore.isLoadedSuccessfully());
        emptyStore.saveSync();
        assertEquals("cauldrons: {}\n", Files.readString(emptyFile, StandardCharsets.UTF_8));
        emptyStore.shutdown();
    }

    @Test
    void cauldronCorruptVariantsPreserveOriginalAndSuppressWrites(@TempDir Path dir) throws Exception {
        Map<String, byte[]> cases = new LinkedHashMap<>();
        cases.put("zero-byte", new byte[0]);
        cases.put("blank", "   \n\n".getBytes(StandardCharsets.UTF_8));
        cases.put("comment-only", "# only a comment\n".getBytes(StandardCharsets.UTF_8));
        cases.put("invalid-utf8", INVALID_UTF8);
        cases.put("syntax-broken", ":::not: [valid: yaml\n".getBytes(StandardCharsets.UTF_8));
        cases.put("duplicate-keys", "cauldrons: {}\ncauldrons: {}\n".getBytes(StandardCharsets.UTF_8));
        cases.put("root-empty-map", "{}\n".getBytes(StandardCharsets.UTF_8));
        cases.put("section-missing", "other: {}\n".getBytes(StandardCharsets.UTF_8));
        cases.put("section-null", "cauldrons:\n".getBytes(StandardCharsets.UTF_8));
        cases.put("section-non-map", "cauldrons: 123\n".getBytes(StandardCharsets.UTF_8));

        FurnaceRecord probe = new FurnaceRecord(
                "probe-1", new BlockPosKey("world", 0, 64, 0), Facing.SOUTH, UUID.randomUUID(), 123L);
        int index = 0;
        for (Map.Entry<String, byte[]> entry : cases.entrySet()) {
            Path caseDir = Files.createDirectories(dir.resolve("cauldron-case-" + index++));
            Path file = caseDir.resolve("alchemy-cauldrons.yml");
            Files.write(file, entry.getValue());

            AlchemyCauldronStore store = new AlchemyCauldronStore(file, LOG);
            store.load();
            assertCauldronDegraded(store, file, entry.getValue(), entry.getKey());
            assertPreservationCopyExists(caseDir, entry.getValue(), entry.getKey());

            assertNull(store.put("world", 0, 64, 0, Facing.SOUTH, probe.ownerUuid()), entry.getKey());
            assertFalse(store.tryPut(probe), entry.getKey());
            assertNull(store.removeById(probe.id()), entry.getKey());
            assertFalse(store.trySaveSync(), entry.getKey());
            store.saveSync();
            assertTrue(store.all().isEmpty(), entry.getKey());
            store.shutdown();
            assertArrayEquals(entry.getValue(), Files.readAllBytes(file), entry.getKey());
        }

        Path dirCase = Files.createDirectories(dir.resolve("cauldron-directory-case"));
        Path dirFile = Files.createDirectory(dirCase.resolve("alchemy-cauldrons.yml"));
        AlchemyCauldronStore dirStore = new AlchemyCauldronStore(dirFile, LOG);
        dirStore.load();
        assertFalse(dirStore.isLoadedSuccessfully());
        assertTrue(dirStore.isDegraded());
        assertEquals(0L, dirStore.loadGeneration());
        assertNull(dirStore.put("world", 0, 64, 0, Facing.SOUTH, UUID.randomUUID()));
        dirStore.saveSync();
        dirStore.shutdown();
        assertTrue(Files.isDirectory(dirFile));
    }

    @Test
    void cauldronInvalidRowsDegrade(@TempDir Path dir) throws Exception {
        UUID owner = UUID.randomUUID();
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("facing-missing", cauldronYaml("c1", "id: c1", "world: world", "x: 10", "y: 64", "z: -20", "placed-at: 5"));
        cases.put("facing-invalid", cauldronYaml("c1", "world: world", "x: 10", "y: 64", "z: -20", "facing: UP"));
        cases.put("facing-non-string", cauldronYaml("c1", "world: world", "x: 10", "y: 64", "z: -20", "facing: 123"));
        cases.put("id-mismatch", cauldronYaml("c1", "id: c2", "world: world", "x: 10", "y: 64", "z: -20", "facing: SOUTH"));
        cases.put("id-blank", cauldronYaml("c1", "id: ''", "world: world", "x: 10", "y: 64", "z: -20", "facing: SOUTH"));
        cases.put("world-missing", cauldronYaml("c1", "x: 10", "y: 64", "z: -20", "facing: SOUTH"));
        cases.put("x-missing", cauldronYaml("c1", "world: world", "y: 64", "z: -20", "facing: SOUTH"));
        cases.put("x-float", cauldronYaml("c1", "world: world", "x: 1.5", "y: 64", "z: -20", "facing: SOUTH"));
        cases.put("owner-invalid", cauldronYaml("c1", "world: world", "x: 10", "y: 64", "z: -20", "facing: SOUTH", "owner: not-a-uuid"));
        cases.put("owner-non-string", cauldronYaml("c1", "world: world", "x: 10", "y: 64", "z: -20", "facing: SOUTH", "owner: 123"));
        cases.put("placed-negative", cauldronYaml("c1", "world: world", "x: 10", "y: 64", "z: -20", "facing: SOUTH", "placed-at: -1"));
        cases.put("placed-float", cauldronYaml("c1", "world: world", "x: 10", "y: 64", "z: -20", "facing: SOUTH", "placed-at: 1.5"));
        cases.put("unknown-row-key", cauldronYaml("c1", "world: world", "x: 10", "y: 64", "z: -20", "facing: SOUTH", "bogus: 1"));
        cases.put("empty-row", "cauldrons:\n  c1: {}\n");
        cases.put("non-map-row", "cauldrons:\n  c1: 7\n");
        cases.put(
                "blank-entry-key",
                "cauldrons:\n  '':\n    world: world\n    x: 10\n    y: 64\n    z: -20\n    facing: SOUTH\n");
        cases.put(
                "spatial-overlap",
                cauldronYaml("c1", "world: world", "x: 10", "y: 64", "z: -20", "facing: SOUTH", "owner: " + owner)
                        + "  c2:\n    world: world\n    x: 10\n    y: 64\n    z: -20\n    facing: SOUTH\n");

        int index = 0;
        for (Map.Entry<String, String> entry : cases.entrySet()) {
            Path caseDir = Files.createDirectories(dir.resolve("cauldron-row-" + index++));
            Path file = caseDir.resolve("alchemy-cauldrons.yml");
            byte[] original = entry.getValue().getBytes(StandardCharsets.UTF_8);
            Files.write(file, original);

            AlchemyCauldronStore store = new AlchemyCauldronStore(file, LOG);
            store.load();
            assertCauldronDegraded(store, file, original, entry.getKey());
            store.saveSync();
            store.shutdown();
            assertArrayEquals(original, Files.readAllBytes(file), entry.getKey());
        }
    }

    @Test
    void cauldronSaveFailureRollsBackPutAndRemove(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-cauldrons.yml");
        UUID owner = UUID.randomUUID();
        AlchemyCauldronStore store = new AlchemyCauldronStore(file, LOG);
        store.load();
        FurnaceRecord r1 = store.put("world", 10, 64, -20, Facing.SOUTH, owner);
        assertNotNull(r1);
        assertEquals(1, store.countByOwner(owner));

        // Inject a save failure: replace the target file with a directory.
        Files.delete(file);
        Path dirTarget = Files.createDirectory(file);

        FurnaceRecord r2 = new FurnaceRecord(
                "cauldron-2", new BlockPosKey("world", 100, 64, 100), Facing.SOUTH, owner, 999L);
        assertFalse(store.tryPut(r2), "save onto a directory must fail and roll back");
        assertNull(store.findById(r2.id()));
        assertNull(store.findByFootprint("world", 100, 64, 100));
        assertEquals(1, store.all().size());
        assertEquals(1, store.countByOwner(owner));

        assertNull(store.put("world", 200, 64, 200, Facing.EAST, owner));
        assertEquals(1, store.all().size());

        assertNull(store.removeById(r1.id()), "failed remove must roll back");
        assertNotNull(store.findById(r1.id()));
        assertEquals(r1.id(), store.findByFootprint("world", 10, 64, -20).id());
        assertEquals(1, store.countByOwner(owner));

        Files.delete(dirTarget);
        store.shutdown();

        AlchemyCauldronStore reloaded = new AlchemyCauldronStore(file, LOG);
        reloaded.load();
        assertTrue(reloaded.isLoadedSuccessfully());
        assertEquals(1, reloaded.all().size());
        assertNotNull(reloaded.findById(r1.id()));
        assertNull(reloaded.findById(r2.id()));
        reloaded.shutdown();
    }

    @Test
    void cauldronTryPutSpatialOverlapRejectedAndAllIndicesPreserved(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-cauldrons.yml");
        UUID owner = UUID.randomUUID();
        AlchemyCauldronStore store = new AlchemyCauldronStore(file, LOG);
        store.load();
        FurnaceRecord existing = new FurnaceRecord(
                "existing-1", new BlockPosKey("world", 10, 64, -20), Facing.SOUTH, owner, 111L);
        assertTrue(store.tryPut(existing));

        FurnaceRecord overlapping = new FurnaceRecord(
                "overlap-1", new BlockPosKey("world", 10, 64, -20), Facing.SOUTH, owner, 222L);
        assertFalse(store.tryPut(overlapping), "spatially overlapping different id must be rejected");

        assertEquals(existing, store.findById(existing.id()));
        assertNull(store.findById(overlapping.id()));
        assertEquals(existing, store.findByFootprint("world", 10, 64, -20));
        assertEquals(existing, store.findByFootprint("world", 11, 64, -19));
        assertEquals(existing, store.findByProtectedBlock("world", 10, 64, -20));
        assertEquals(existing, store.findByProtectedBlock("world", 10, 63, -20));
        assertEquals(existing, store.findByProtectedBlock("world", 11, 65, -19));
        assertTrue(store.hasOverlap("world", new BlockPos(10, 64, -20), Facing.SOUTH));
        assertFalse(store.hasOverlap("world", new BlockPos(100, 64, 100), Facing.SOUTH));
        assertEquals(List.of(existing), store.allInWorld("world"));
        assertEquals(1, store.countByOwner(owner));
        assertEquals(1, store.all().size());
        assertTrue(store.isLoadedSuccessfully());
        assertFalse(store.isDegraded());
        store.shutdown();
    }

    @Test
    void cauldronDotContainingIdRoundTripsWithoutDegradation(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-cauldrons.yml");
        UUID owner = UUID.randomUUID();
        AlchemyCauldronStore store = new AlchemyCauldronStore(file, LOG);
        store.load();
        FurnaceRecord rec = new FurnaceRecord(
                "zone.furnace.1", new BlockPosKey("world", 30, 64, 30), Facing.EAST, owner, 4242L);
        assertTrue(store.tryPut(rec));
        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(text.contains("zone.furnace.1"), text);
        assertFalse(text.contains("zone:\n"), "dotted id must not be nested: " + text);
        store.shutdown();

        AlchemyCauldronStore reloaded = new AlchemyCauldronStore(file, LOG);
        reloaded.load();
        assertTrue(reloaded.isLoadedSuccessfully());
        assertFalse(reloaded.isDegraded());
        assertEquals(rec, reloaded.findById("zone.furnace.1"));
        assertEquals(rec, reloaded.findByFootprint("world", 30, 64, 30));
        assertEquals(rec, reloaded.findByFootprint("world", 31, 64, 29));
        assertEquals(rec, reloaded.findByProtectedBlock("world", 31, 63, 30));
        assertEquals(List.of(rec), reloaded.allInWorld("world"));
        assertEquals(1, reloaded.countByOwner(owner));
        reloaded.shutdown();
    }

    @Test
    void cauldronCorruptReloadRetainsAllSixIndices(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-cauldrons.yml");
        UUID owner = UUID.randomUUID();
        AlchemyCauldronStore store = new AlchemyCauldronStore(file, LOG);
        store.load();
        FurnaceRecord rec = new FurnaceRecord(
                "keep-1", new BlockPosKey("world", 10, 64, -20), Facing.SOUTH, owner, 777L);
        assertTrue(store.tryPut(rec));

        FurnaceRecord byIdBefore = store.findById(rec.id());
        FurnaceRecord byFootprintBefore = store.findByFootprint("world", 10, 64, -20);
        FurnaceRecord byProtectedBefore = store.findByProtectedBlock("world", 10, 63, -20);
        boolean overlapBefore = store.hasOverlap("world", new BlockPos(10, 64, -20), Facing.SOUTH);
        boolean overlapFarBefore = store.hasOverlap("world", new BlockPos(100, 64, 100), Facing.SOUTH);
        List<FurnaceRecord> allInWorldBefore = store.allInWorld("world");
        int ownerCountBefore = store.countByOwner(owner);
        assertEquals(rec, byIdBefore);
        assertTrue(overlapBefore);
        assertFalse(overlapFarBefore);

        byte[] corrupt = "cauldrons: 123\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, corrupt);
        store.load();
        assertFalse(store.isLoadedSuccessfully());
        assertTrue(store.isDegraded());
        assertEquals(0L, store.loadGeneration());

        assertEquals(byIdBefore, store.findById(rec.id()), "findById must be retained after degraded reload");
        assertEquals(byFootprintBefore, store.findByFootprint("world", 10, 64, -20));
        assertEquals(byProtectedBefore, store.findByProtectedBlock("world", 10, 63, -20));
        assertEquals(
                byIdBefore,
                store.findByProtectedBlock("world", 11, 65, -19),
                "findByProtectedBlock (required air) must be retained");
        assertEquals(overlapBefore, store.hasOverlap("world", new BlockPos(10, 64, -20), Facing.SOUTH));
        assertEquals(overlapFarBefore, store.hasOverlap("world", new BlockPos(100, 64, 100), Facing.SOUTH));
        assertEquals(allInWorldBefore, store.allInWorld("world"));
        assertEquals(ownerCountBefore, store.countByOwner(owner));
        assertEquals(List.of(rec), store.allInWorld("world"));

        store.shutdown();
        assertArrayEquals(corrupt, Files.readAllBytes(file), "shutdown must not overwrite while degraded");
    }

    @Test
    void cauldronSaveFailureRollbackRetainsProtectedOverlapAndWorldIndices(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("alchemy-cauldrons.yml");
        UUID owner = UUID.randomUUID();
        AlchemyCauldronStore store = new AlchemyCauldronStore(file, LOG);
        store.load();
        FurnaceRecord r1 = new FurnaceRecord(
                "rollback-1", new BlockPosKey("world", 10, 64, -20), Facing.SOUTH, owner, 111L);
        assertTrue(store.tryPut(r1));

        // Inject a save failure: replace the target file with a directory.
        Files.delete(file);
        Path dirTarget = Files.createDirectory(file);

        FurnaceRecord r2 = new FurnaceRecord(
                "rollback-2", new BlockPosKey("world", 100, 64, 100), Facing.SOUTH, owner, 222L);
        assertFalse(store.tryPut(r2), "failed put must roll back");
        assertNull(store.findById(r2.id()));
        assertNull(store.findByFootprint("world", 100, 64, 100));
        assertNull(store.findByProtectedBlock("world", 100, 64, 100));
        assertNull(store.findByProtectedBlock("world", 100, 63, 100));
        assertFalse(store.hasOverlap("world", new BlockPos(100, 64, 100), Facing.SOUTH));
        assertEquals(r1, store.findByProtectedBlock("world", 10, 63, -20));
        assertEquals(r1, store.findByProtectedBlock("world", 11, 65, -19));
        assertTrue(store.hasOverlap("world", new BlockPos(10, 64, -20), Facing.SOUTH));
        assertEquals(List.of(r1), store.allInWorld("world"));
        assertEquals(1, store.countByOwner(owner));

        assertNull(store.removeById(r1.id()), "failed remove must roll back");
        assertEquals(r1, store.findById(r1.id()));
        assertEquals(r1, store.findByFootprint("world", 10, 64, -20));
        assertEquals(r1, store.findByProtectedBlock("world", 10, 63, -20));
        assertTrue(store.hasOverlap("world", new BlockPos(10, 64, -20), Facing.SOUTH));
        assertEquals(List.of(r1), store.allInWorld("world"));
        assertEquals(1, store.countByOwner(owner));

        Files.delete(dirTarget);
        store.shutdown();
    }

    @Test
    void loadGenerationIsMonotonicallyIncreasingAcrossDegradation(@TempDir Path dir) throws Exception {
        Path progressFile = dir.resolve("alchemy-progress.yml");
        AlchemyProgressStore progress = new AlchemyProgressStore(progressFile, LOG);
        progress.load();
        assertEquals(1L, progress.loadGeneration());
        assertTrue(progress.isLoadedSuccessfully());
        progress.markDegraded("patrol-test");
        assertEquals(0L, progress.loadGeneration());
        assertTrue(progress.isDegraded());
        progress.load();
        assertEquals(2L, progress.loadGeneration(), "progress generation 1 must never be reused");
        assertTrue(progress.isLoadedSuccessfully());
        assertFalse(progress.isDegraded());
        progress.shutdown();

        Path cauldronFile = dir.resolve("alchemy-cauldrons.yml");
        AlchemyCauldronStore cauldron = new AlchemyCauldronStore(cauldronFile, LOG);
        cauldron.load();
        assertEquals(1L, cauldron.loadGeneration());
        assertTrue(cauldron.isLoadedSuccessfully());
        cauldron.markDegraded("patrol-test");
        assertEquals(0L, cauldron.loadGeneration());
        assertTrue(cauldron.isDegraded());
        cauldron.load();
        assertEquals(2L, cauldron.loadGeneration(), "cauldron generation 1 must never be reused");
        assertTrue(cauldron.isLoadedSuccessfully());
        assertFalse(cauldron.isDegraded());
        cauldron.shutdown();
    }

    @Test
    void symlinkLoadDegradesWithoutPreservationCopyOrTargetMutation(@TempDir Path dir) throws Exception {
        Path progressDir = Files.createDirectories(dir.resolve("progress-link-case"));
        Path progressTarget = progressDir.resolve("target.yml");
        byte[] progressBytes = "players: {}\n".getBytes(StandardCharsets.UTF_8);
        Files.write(progressTarget, progressBytes);
        Path progressLink = progressDir.resolve("alchemy-progress.yml");
        Path progressBroken = progressDir.resolve("broken-progress.yml");

        Path cauldronDir = Files.createDirectories(dir.resolve("cauldron-link-case"));
        Path cauldronTarget = cauldronDir.resolve("target.yml");
        byte[] cauldronBytes = "cauldrons: {}\n".getBytes(StandardCharsets.UTF_8);
        Files.write(cauldronTarget, cauldronBytes);
        Path cauldronLink = cauldronDir.resolve("alchemy-cauldrons.yml");
        Path cauldronBroken = cauldronDir.resolve("broken-cauldrons.yml");

        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(progressLink, progressTarget);
            Files.createSymbolicLink(progressBroken, progressDir.resolve("missing-progress.yml"));
            Files.createSymbolicLink(cauldronLink, cauldronTarget);
            Files.createSymbolicLink(cauldronBroken, cauldronDir.resolve("missing-cauldron.yml"));
            symlinkCreated = true;
        } catch (UnsupportedOperationException | FileSystemException ignored) {
            // No symlink privilege on this host: only run the symlink assertions when created.
        }
        if (!symlinkCreated) {
            return;
        }

        AlchemyProgressStore progressStore = new AlchemyProgressStore(progressLink, LOG);
        progressStore.load();
        assertFalse(progressStore.isLoadedSuccessfully());
        assertTrue(progressStore.isDegraded());
        assertEquals(0L, progressStore.loadGeneration());
        assertFalse(progressStore.trySaveSync());
        progressStore.shutdown();
        assertArrayEquals(progressBytes, Files.readAllBytes(progressTarget));
        assertTrue(Files.isSymbolicLink(progressLink));
        assertNoCorruptCopy(progressDir);

        AlchemyProgressStore progressBrokenStore = new AlchemyProgressStore(progressBroken, LOG);
        progressBrokenStore.load();
        assertFalse(progressBrokenStore.isLoadedSuccessfully());
        assertTrue(progressBrokenStore.isDegraded());
        assertEquals(0L, progressBrokenStore.loadGeneration());
        progressBrokenStore.shutdown();
        assertArrayEquals(progressBytes, Files.readAllBytes(progressTarget));
        assertTrue(Files.isSymbolicLink(progressBroken));
        assertNoCorruptCopy(progressDir);

        AlchemyCauldronStore cauldronStore = new AlchemyCauldronStore(cauldronLink, LOG);
        cauldronStore.load();
        assertFalse(cauldronStore.isLoadedSuccessfully());
        assertTrue(cauldronStore.isDegraded());
        assertEquals(0L, cauldronStore.loadGeneration());
        assertFalse(cauldronStore.trySaveSync());
        cauldronStore.shutdown();
        assertArrayEquals(cauldronBytes, Files.readAllBytes(cauldronTarget));
        assertTrue(Files.isSymbolicLink(cauldronLink));
        assertNoCorruptCopy(cauldronDir);

        AlchemyCauldronStore cauldronBrokenStore = new AlchemyCauldronStore(cauldronBroken, LOG);
        cauldronBrokenStore.load();
        assertFalse(cauldronBrokenStore.isLoadedSuccessfully());
        assertTrue(cauldronBrokenStore.isDegraded());
        assertEquals(0L, cauldronBrokenStore.loadGeneration());
        cauldronBrokenStore.shutdown();
        assertArrayEquals(cauldronBytes, Files.readAllBytes(cauldronTarget));
        assertTrue(Files.isSymbolicLink(cauldronBroken));
        assertNoCorruptCopy(cauldronDir);
    }

    // ---------------------------------------------------------------- preservation + helpers

    @Test
    void preserveCorruptCopyCollisionIsDeterministicAndNonOverwriting(@TempDir Path dir) throws Exception {
        long epoch = 1_700_000_000_000L;

        Path progressFile = dir.resolve("alchemy-progress.yml");
        byte[] progressBytes = "corrupt-progress-bytes".getBytes(StandardCharsets.UTF_8);
        Files.write(progressFile, progressBytes);
        Path progressBase = dir.resolve("alchemy-progress.yml.corrupt-" + epoch);
        Path progressMinus1 = dir.resolve("alchemy-progress.yml.corrupt-" + epoch + "-1");
        Files.writeString(progressBase, "keep0", StandardCharsets.UTF_8);
        Files.writeString(progressMinus1, "keep1", StandardCharsets.UTF_8);
        AlchemyProgressStore.preserveCorruptOriginal(progressFile, LOG, epoch);
        assertArrayEquals(progressBytes, Files.readAllBytes(progressFile), "original must stay in place");
        assertEquals("keep0", Files.readString(progressBase, StandardCharsets.UTF_8));
        assertEquals("keep1", Files.readString(progressMinus1, StandardCharsets.UTF_8));
        assertArrayEquals(
                progressBytes,
                Files.readAllBytes(dir.resolve("alchemy-progress.yml.corrupt-" + epoch + "-2")));

        Path cauldronFile = dir.resolve("alchemy-cauldrons.yml");
        byte[] cauldronBytes = "corrupt-cauldron-bytes".getBytes(StandardCharsets.UTF_8);
        Files.write(cauldronFile, cauldronBytes);
        Path cauldronBase = dir.resolve("alchemy-cauldrons.yml.corrupt-" + epoch);
        Path cauldronMinus1 = dir.resolve("alchemy-cauldrons.yml.corrupt-" + epoch + "-1");
        Files.writeString(cauldronBase, "keep0", StandardCharsets.UTF_8);
        Files.writeString(cauldronMinus1, "keep1", StandardCharsets.UTF_8);
        AlchemyCauldronStore.preserveCorruptOriginal(cauldronFile, LOG, epoch);
        assertArrayEquals(cauldronBytes, Files.readAllBytes(cauldronFile), "original must stay in place");
        assertEquals("keep0", Files.readString(cauldronBase, StandardCharsets.UTF_8));
        assertEquals("keep1", Files.readString(cauldronMinus1, StandardCharsets.UTF_8));
        assertArrayEquals(
                cauldronBytes,
                Files.readAllBytes(dir.resolve("alchemy-cauldrons.yml.corrupt-" + epoch + "-2")));
    }

    @Test
    void storeHelpersAbsentRegularSymlinkAndStrictReaders(@TempDir Path dir) throws Exception {
        Path absent = dir.resolve("absent.yml");
        Path regular = dir.resolve("regular.yml");
        Files.writeString(regular, "players: {}\n", StandardCharsets.UTF_8);
        Path directory = Files.createDirectory(dir.resolve("a-directory"));

        for (Path path : new Path[] {absent, regular, directory}) {
            assertEquals(AlchemyProgressStore.isAbsentNoFollow(path), AlchemyCauldronStore.isAbsentNoFollow(path));
            assertEquals(
                    AlchemyProgressStore.isRegularFileNoFollow(path),
                    AlchemyCauldronStore.isRegularFileNoFollow(path));
        }
        assertTrue(AlchemyProgressStore.isAbsentNoFollow(absent));
        assertFalse(AlchemyProgressStore.isRegularFileNoFollow(absent));
        assertFalse(AlchemyProgressStore.isAbsentNoFollow(regular));
        assertTrue(AlchemyProgressStore.isRegularFileNoFollow(regular));
        assertFalse(AlchemyProgressStore.isAbsentNoFollow(directory));
        assertFalse(AlchemyProgressStore.isRegularFileNoFollow(directory));
        assertTrue(AlchemyCauldronStore.isAbsentNoFollow(absent));
        assertTrue(AlchemyCauldronStore.isRegularFileNoFollow(regular));

        Path link = dir.resolve("link.yml");
        Path brokenLink = dir.resolve("broken-link.yml");
        boolean symlinkCreated = false;
        try {
            Files.createSymbolicLink(link, regular);
            Files.createSymbolicLink(brokenLink, dir.resolve("missing-target.yml"));
            symlinkCreated = true;
        } catch (UnsupportedOperationException | FileSystemException ignored) {
            // No symlink privilege on this host: the absent/regular assertions above already ran.
        }
        if (symlinkCreated) {
            assertFalse(AlchemyProgressStore.isAbsentNoFollow(link));
            assertFalse(AlchemyProgressStore.isRegularFileNoFollow(link));
            assertFalse(AlchemyProgressStore.isAbsentNoFollow(brokenLink));
            assertFalse(AlchemyProgressStore.isRegularFileNoFollow(brokenLink));
            assertFalse(AlchemyCauldronStore.isRegularFileNoFollow(link));
        }

        Path badUtf8 = dir.resolve("bad-utf8.yml");
        Files.write(badUtf8, INVALID_UTF8);
        assertThrows(IOException.class, () -> AlchemyProgressStore.readStrictUtf8(badUtf8));
        assertThrows(IOException.class, () -> AlchemyCauldronStore.readStrictUtf8(badUtf8));
        assertThrows(
                IllegalArgumentException.class,
                () -> AlchemyProgressStore.strictYamlLoad("a: 1\na: 2\n"));
        assertThrows(
                IllegalArgumentException.class,
                () -> AlchemyCauldronStore.strictYamlLoad("a: 1\na: 2\n"));
    }

    // ---------------------------------------------------------------- helpers

    private static void assertProgressDegraded(
            AlchemyProgressStore store, Path file, byte[] original, String label) throws Exception {
        assertFalse(store.isLoadedSuccessfully(), label);
        assertTrue(store.isDegraded(), label);
        assertEquals(0L, store.loadGeneration(), label);
        assertArrayEquals(original, Files.readAllBytes(file), label);
    }

    private static void assertCauldronDegraded(
            AlchemyCauldronStore store, Path file, byte[] original, String label) throws Exception {
        assertFalse(store.isLoadedSuccessfully(), label);
        assertTrue(store.isDegraded(), label);
        assertEquals(0L, store.loadGeneration(), label);
        assertArrayEquals(original, Files.readAllBytes(file), label);
    }

    private static void assertNoCorruptCopy(Path caseDir) throws Exception {
        try (Stream<Path> files = Files.list(caseDir)) {
            boolean found = files.anyMatch(p -> p.getFileName().toString().contains(".corrupt-"));
            assertFalse(found, "no .corrupt-* preservation copy expected in " + caseDir);
        }
    }

    private static void assertPreservationCopyExists(Path caseDir, byte[] original, String label) throws Exception {
        try (Stream<Path> files = Files.list(caseDir)) {
            boolean found = files
                    .filter(p -> p.getFileName().toString().contains(".corrupt-"))
                    .anyMatch(p -> {
                        try {
                            return Arrays.equals(Files.readAllBytes(p), original);
                        } catch (IOException ex) {
                            return false;
                        }
                    });
            assertTrue(found, "byte-identical .corrupt-* preservation copy expected for " + label);
        }
    }

    /** Builds a one-player progress YAML; row lines are indented by 4 (nested lines add their own). */
    private static String progressRow(String pidStr, String... rowLines) {
        StringBuilder sb = new StringBuilder("players:\n  ").append(pidStr).append(":\n");
        for (String line : rowLines) {
            sb.append("    ").append(line).append("\n");
        }
        return sb.toString();
    }

    /** Builds a one-entry cauldron YAML; row lines are indented by 4. */
    private static String cauldronYaml(String key, String... rowLines) {
        StringBuilder sb = new StringBuilder("cauldrons:\n  ").append(key).append(":\n");
        for (String line : rowLines) {
            sb.append("    ").append(line).append("\n");
        }
        return sb.toString();
    }
}
