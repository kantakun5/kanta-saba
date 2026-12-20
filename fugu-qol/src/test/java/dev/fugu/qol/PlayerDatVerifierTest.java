package dev.fugu.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Assumptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerDatVerifierTest {

    @TempDir Path tempDir;

    private PureJavaNbt.Tag playerRoot(boolean equipmentOffhand, boolean opStampWithLong) {
        PureJavaNbt.Tag inventory =
                PureJavaNbt.Tag.ofList(
                        "Inventory",
                        PureJavaNbt.TAG_COMPOUND,
                        List.of(
                                NbtFixtures.item(0, "minecraft:diamond", 3),
                                NbtFixtures.item(-106, "minecraft:iron_ingot", 99)));
        PureJavaNbt.Tag bukkitValues;
        if (opStampWithLong) {
            bukkitValues =
                    NbtFixtures.compound(
                            "BukkitValues",
                            PureJavaNbt.Tag.ofString("fuguqol:last_qol_op_id", "op-1"),
                            PureJavaNbt.Tag.ofLong("fuguqol:last_qol_op_gen", 9L));
        } else {
            bukkitValues =
                    NbtFixtures.compound(
                            "BukkitValues",
                            PureJavaNbt.Tag.ofString("fuguqol:last_qol_op_id", "op-1"),
                            PureJavaNbt.Tag.ofInt("fuguqol:last_qol_op_gen", 9));
        }
        List<PureJavaNbt.Tag> children = new java.util.ArrayList<>();
        children.add(PureJavaNbt.Tag.ofInt("DataVersion", 4440));
        children.add(PureJavaNbt.Tag.ofInt("XpLevel", 12));
        children.add(PureJavaNbt.Tag.ofFloat("XpP", 0.25f));
        children.add(inventory);
        if (equipmentOffhand) {
            PureJavaNbt.Tag offhand = NbtFixtures.item(0, "minecraft:coal", 4);
            // equipment.offhand items carry no Slot semantics; the verifier assigns slot -106.
            children.add(NbtFixtures.compound("equipment", offhandNamed(offhand)));
        }
        children.add(bukkitValues);
        java.util.Map<String, PureJavaNbt.Tag> map = new java.util.LinkedHashMap<>();
        for (PureJavaNbt.Tag child : children) {
            map.put(child.name(), child);
        }
        return PureJavaNbt.Tag.ofCompound("", map);
    }

    private PureJavaNbt.Tag offhandNamed(PureJavaNbt.Tag item) {
        // Rebuild the item compound without relying on its Slot byte (equipment entries omit it in 26.2
        // fixtures used here; the verifier's equipment path does not require Slot).
        java.util.Map<String, PureJavaNbt.Tag> children = new java.util.LinkedHashMap<>(item.compound());
        children.remove("Slot");
        children.put("id", PureJavaNbt.Tag.ofString("id", "minecraft:coal"));
        children.put("count", PureJavaNbt.Tag.ofInt("count", 4));
        return PureJavaNbt.Tag.ofCompound("offhand", children);
    }

    @Test
    void strictVerificationAndEquipmentOffhandPrecedence() throws Exception {
        PlayerDatVerifier verifier = new PlayerDatVerifier();
        var result = verifier.verify(PureJavaNbt.gzip(playerRoot(true, true)));
        assertTrue(result.ok(), result.reason());
        assertEquals(4440, result.dataVersion());
        assertEquals(12, result.xpLevel());
        assertEquals(3L, result.countOf("minecraft:diamond"));
        // equipment.offhand wins as the single representative; Slot -106 in Inventory is not double-counted into it.
        assertTrue(result.offhandRepresentative().isPresent());
        assertEquals("minecraft:coal", result.offhandRepresentative().get().id());
        assertEquals(4, result.offhandRepresentative().get().count());
        assertTrue(verifier.verifyQolOpStamp(result, "op-1", 9L));
        assertFalse(verifier.verifyQolOpStamp(result, "op-1", 10L));
        assertFalse(verifier.verifyQolOpStamp(result, "op-2", 9L));

        // Without equipment, Slot -106 is the representative.
        var legacy = verifier.verify(PureJavaNbt.gzip(playerRoot(false, true)));
        assertTrue(legacy.ok(), legacy.reason());
        assertEquals("minecraft:iron_ingot", legacy.offhandRepresentative().get().id());
    }

    @Test
    void opStampGenMustBeLongNotInt() throws Exception {
        PlayerDatVerifier verifier = new PlayerDatVerifier();
        var result = verifier.verify(PureJavaNbt.gzip(playerRoot(false, false)));
        assertTrue(result.ok(), result.reason());
        assertFalse(verifier.verifyQolOpStamp(result, "op-1", 9L), "TAG_Int op_gen must not satisfy the LONG stamp contract");
    }

    @Test
    void emptyInventoryEndFormIsAccepted() throws Exception {
        PureJavaNbt.Tag root =
                NbtFixtures.compound(
                        "",
                        PureJavaNbt.Tag.ofInt("DataVersion", 1),
                        PureJavaNbt.Tag.ofInt("XpLevel", 0),
                        PureJavaNbt.Tag.ofFloat("XpP", 0f),
                        PureJavaNbt.Tag.ofList("Inventory", PureJavaNbt.TAG_END, List.of()));
        PlayerDatVerifier verifier = new PlayerDatVerifier();
        var result = verifier.verify(PureJavaNbt.gzip(root));
        assertTrue(result.ok(), result.reason());
        assertTrue(result.inventoryBySlot().isEmpty());
    }

    @Test
    void brokenGzipAndWrongXpTagTypeFailClosed() throws Exception {
        PlayerDatVerifier verifier = new PlayerDatVerifier();
        assertFalse(verifier.verify(new byte[] {1, 2, 3}).ok());

        PureJavaNbt.Tag root =
                NbtFixtures.compound(
                        "",
                        PureJavaNbt.Tag.ofInt("DataVersion", 1),
                        PureJavaNbt.Tag.ofInt("XpLevel", 0),
                        PureJavaNbt.Tag.ofDouble("XpP", 0.0),
                        PureJavaNbt.Tag.ofList("Inventory", PureJavaNbt.TAG_END, List.of()));
        assertFalse(verifier.verify(PureJavaNbt.gzip(root)).ok(), "XpP as TAG_Double must fail the strict TAG_Float contract");
    }

    @Test
    void damageZeroNormalizationFingerprint() {
        var withZeroDamage = NbtFixtures.item(0, "minecraft:iron_pickaxe", 1, 0);
        var withoutDamage = NbtFixtures.item(0, "minecraft:iron_pickaxe", 1, null);
        var withDamage = NbtFixtures.item(0, "minecraft:iron_pickaxe", 1, 5);
        assertEquals(PlayerDatVerifier.fingerprint(withoutDamage), PlayerDatVerifier.fingerprint(withZeroDamage));
        assertFalse(PlayerDatVerifier.fingerprint(withDamage).equals(PlayerDatVerifier.fingerprint(withoutDamage)));
    }

    @Test
    void modernLayoutWinsOverLegacy() throws Exception {
        UUID uuid = UUID.randomUUID();
        Path levelRoot = tempDir.resolve("world");
        Files.createDirectories(levelRoot.resolve("players").resolve("data"));
        Files.createDirectories(levelRoot.resolve("playerdata"));
        Path modern = levelRoot.resolve("players").resolve("data").resolve(uuid + ".dat");
        Files.write(modern, new byte[] {1});
        Files.write(levelRoot.resolve("playerdata").resolve(uuid + ".dat"), new byte[] {2});
        assertEquals(modern, PlayerDatVerifier.resolve(levelRoot.resolve("dimensions").resolve("minecraft").resolve("overworld"), uuid));
        assertTrue(PlayerDatVerifier.isModernLayout(levelRoot));

        // No players/ directory -> legacy.
        Path legacyRoot = tempDir.resolve("legacy-world");
        Files.createDirectories(legacyRoot.resolve("playerdata"));
        Files.writeString(legacyRoot.resolve("level.dat"), "x");
        Path legacy = legacyRoot.resolve("playerdata").resolve(uuid + ".dat");
        Files.write(legacy, new byte[] {3});
        assertEquals(legacy, PlayerDatVerifier.resolve(legacyRoot, uuid));
        assertFalse(PlayerDatVerifier.isModernLayout(legacyRoot));
    }

    @Test
    void saveAndSnapshotMetricsAreSeparate() {
        PlayerDatVerifier verifier = new PlayerDatVerifier();
        for (int i = 1; i <= 100; i++) {
            verifier.recordDatSaveWrite(i);
            verifier.recordDatSnapshotRead(1000 - i);
        }
        var metrics = verifier.metrics();
        assertEquals(95.0, metrics.datSaveWriteP95Ms(), 0.001);
        assertEquals(100.0, metrics.datSaveWriteMaxMs(), 0.001);
        // snapshot values are 999..900, p95 (index 94 of 100 ascending) is 994
        assertEquals(994.0, metrics.datSnapshotReadP95Ms(), 0.001);
        assertEquals(999.0, metrics.datSnapshotReadMaxMs(), 0.001);
    }

    @Test
    void durationSeriesCountsStayBoundedAt1024() {
        PlayerDatVerifier verifier = new PlayerDatVerifier();
        for (int i = 0; i < 1500; i++) {
            verifier.recordDatSaveWrite(i);
            verifier.recordDatSnapshotRead(i);
        }
        var metrics = verifier.metrics();
        assertEquals(1024L, metrics.datSaveWriteCount());
        assertEquals(1024L, metrics.datSnapshotReadCount());
    }

    @Test
    void snapshotRoutesAcceptRegularDatUnderLevelRoot() throws Exception {
        UUID uuid = UUID.randomUUID();
        Path levelRoot = tempDir.resolve("world");
        Path dataDir = levelRoot.resolve("players").resolve("data");
        Files.createDirectories(dataDir);
        Path dat = dataDir.resolve(uuid + ".dat");
        byte[] bytes = PureJavaNbt.gzip(playerRoot(false, true));
        Files.write(dat, bytes);
        PlayerDatVerifier verifier = new PlayerDatVerifier();
        assertEquals(bytes.length, verifier.readSnapshot(dat).length);
        assertTrue(verifier.verifyFile(dat).ok());
    }

    @Test
    void symlinkDatIsRejectedByEverySnapshotRoute() throws Exception {
        Path levelRoot = tempDir.resolve("symlink-world");
        Path dataDir = levelRoot.resolve("players").resolve("data");
        Files.createDirectories(dataDir);
        Path target = tempDir.resolve("outside.dat");
        Files.write(target, PureJavaNbt.gzip(playerRoot(false, true)));
        Path link = dataDir.resolve(UUID.randomUUID() + ".dat");
        try {
            Files.createSymbolicLink(link, target);
        } catch (RuntimeException | java.io.IOException ex) {
            Assumptions.abort("symbolic links cannot be created in this environment: " + ex);
            return;
        }
        PlayerDatVerifier verifier = new PlayerDatVerifier();
        assertFalse(PlayerDatVerifier.isSafeDatPath(levelRoot, link));
        assertThrows(java.io.IOException.class, () -> verifier.readSnapshot(link));
        assertFalse(verifier.verifyFile(link).ok(), verifier.verifyFile(link).reason());
    }
}
