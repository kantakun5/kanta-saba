package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.model.PlayerDatProbeState;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PlayerDatFileProbe (Fix-3 item 1 + Stage 2 P2-5): real .dat file states —
 * clean, with custom markers, owner mismatch, absent, corrupt/multiple —
 * plus the marker-level preEffectAbsenceProved used by the NO_EFFECT close.
 * Fixtures are structurally valid NBT documents (the probe now parses NBT
 * instead of raw-substring matching), capped at the frozen 4 MiB budget for
 * both compressed and decompressed bytes.
 */
class PlayerDatFileProbeTest {
    @TempDir
    Path tempDir;

    private static final String UUID_TEXT = "123e4567-e89b-42d3-a456-426614174000";
    private static final UUID ACTOR = UUID.fromString(UUID_TEXT);
    private static final UUID OTHER = UUID.fromString("123e4567-e89b-42d3-a456-426614174099");
    private static final int FOUR_MIB = 4 * 1024 * 1024;

    // ------------------------------------------------------------ NBT builders

    private interface NbtBytes {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] nbt(NbtBytes writer) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            writer.write(new DataOutputStream(baos));
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        return baos.toByteArray();
    }

    private static byte[] tagString(String name, String value) {
        return nbt(out -> {
            out.writeByte(8);
            out.writeUTF(name);
            out.writeUTF(value);
        });
    }

    private static byte[] tagByteArray(String name, byte[] value) {
        return nbt(out -> {
            out.writeByte(7);
            out.writeUTF(name);
            out.writeInt(value.length);
            out.write(value);
        });
    }

    private static byte[] tagCompound(String name, byte[]... entries) {
        return nbt(out -> {
            out.writeByte(10);
            out.writeUTF(name);
            for (byte[] entry : entries) {
                out.write(entry);
            }
            out.writeByte(0);
        });
    }

    private static byte[] rootCompound(byte[]... entries) {
        return tagCompound("", entries);
    }

    private static byte[] tagIntList(String name, int length) {
        return nbt(out -> {
            out.writeByte(9);
            out.writeUTF(name);
            out.writeByte(3);
            out.writeInt(length);
            for (int i = 0; i < length; i++) {
                out.writeInt(0);
            }
        });
    }

    private Path writeGzipped(Path world, byte[] decompressed) throws Exception {
        Path dir = world.resolve("playerdata");
        Files.createDirectories(dir);
        Path file = dir.resolve(UUID_TEXT + ".dat");
        try (var gz = new GZIPOutputStream(Files.newOutputStream(file))) {
            gz.write(decompressed);
        }
        return file;
    }

    private Path writeGzippedTo(Path file, byte[] decompressed) throws Exception {
        Files.createDirectories(file.getParent());
        try (var gz = new GZIPOutputStream(Files.newOutputStream(file))) {
            gz.write(decompressed);
        }
        return file;
    }

    private Path writeDat(Path world, UUID owner, String extraText) throws Exception {
        byte[] uuidTag = tagString("UUID", (owner == null ? ACTOR : owner).toString());
        byte[] root = extraText == null
                ? rootCompound(uuidTag)
                : rootCompound(uuidTag, tagString("CustomText", extraText));
        return writeGzipped(world, root);
    }

    // ------------------------------------------------------------------ tests

    @Test
    void absentFileIsFileAbsent() {
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.FILE_ABSENT, probe.state());
        assertNull(probe.fileSha256());
    }

    @Test
    void cleanOwnerFileIsReadableClean() throws Exception {
        writeDat(tempDir, ACTOR, "vanilla player data");
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, probe.state());
        assertTrue(probe.ownerMatched());
        assertNull(probe.assetGenMarker());
    }

    @Test
    void dimensionFolderResolvesModernPlayersDataAtLevelRoot() throws Exception {
        // Paper 26.2: probe receives <level>/dimensions/minecraft/overworld
        // but the .dat lives at <level>/players/data/<uuid>.dat.
        Path levelRoot = tempDir.resolve("world");
        Path dimFolder = levelRoot.resolve("dimensions").resolve("minecraft").resolve("overworld");
        Files.createDirectories(dimFolder);
        Path modernFile = levelRoot.resolve("players").resolve("data").resolve(UUID_TEXT + ".dat");
        byte[] root = rootCompound(
                tagString("UUID", UUID_TEXT),
                tagString("CustomText", "vanilla player data"));
        writeGzippedTo(modernFile, root);

        assertEquals(levelRoot, PlayerDatFileProbe.resolveLevelRoot(dimFolder));
        assertEquals(modernFile, PlayerDatFileProbe.candidatePaths(dimFolder, UUID_TEXT).get(0));
        var probe = new PlayerDatFileProbe().probe(dimFolder, UUID_TEXT);
        assertEquals(PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, probe.state());
        assertTrue(probe.ownerMatched());
        assertEquals(modernFile, probe.file());
    }

    @Test
    void dimensionFolderResolvesLegacyPlayerdataAtLevelRoot() throws Exception {
        Path levelRoot = tempDir.resolve("world");
        Path dimFolder = levelRoot.resolve("dimensions").resolve("minecraft").resolve("overworld");
        Files.createDirectories(dimFolder);
        writeDat(levelRoot, ACTOR, "vanilla player data");

        assertEquals(levelRoot, PlayerDatFileProbe.resolveLevelRoot(dimFolder));
        var probe = new PlayerDatFileProbe().probe(dimFolder, UUID_TEXT);
        assertEquals(PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, probe.state());
        assertTrue(probe.ownerMatched());
        assertEquals(levelRoot.resolve("playerdata").resolve(UUID_TEXT + ".dat"), probe.file());
    }

    @Test
    void levelRootPassesThroughResolveLevelRootUnchanged() {
        assertEquals(tempDir, PlayerDatFileProbe.resolveLevelRoot(tempDir));
        Path notDimension = tempDir.resolve("world").resolve("region");
        assertEquals(notDimension, PlayerDatFileProbe.resolveLevelRoot(notDimension));
    }

    @Test
    void markerFileIsReadableWithCustomMarkers() throws Exception {
        String marker = "fugu_blocks:asset_gen_v1 v1|3|2|" + "a".repeat(64)
                + " fugu_blocks:save_barrier_nonce nonce-att-9";
        writeDat(tempDir, ACTOR, marker);
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, probe.state());
        assertEquals("v1|3|2|" + "a".repeat(64), probe.assetGenMarker());
        assertTrue(probe.containsText("nonce-att-9"));
    }

    @Test
    void pdcShapedMarkersMatchStructurally() throws Exception {
        // Marker family as PDC keys: tag names carry the namespaced keys and
        // string payloads carry the values — exactly the Paper .dat shape.
        byte[] root = rootCompound(
                tagString("UUID", UUID_TEXT),
                tagCompound("PublicBukkitValues",
                        tagString("fugu_blocks:asset_gen_v1", "v1|9|4|" + "d".repeat(64)),
                        tagString("fugu_blocks:save_barrier_nonce", "nonce-structural")));
        writeGzipped(tempDir, root);
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.READABLE_WITH_CUSTOM_MARKERS, probe.state());
        assertEquals("v1|9|4|" + "d".repeat(64), probe.assetGenMarker());
        assertTrue(probe.containsText("nonce-structural"));
        assertTrue(probe.containsText("fugu_blocks:asset_gen_v1"));
    }

    @Test
    void foreignOwnerIsOwnerMismatch() throws Exception {
        writeDat(tempDir, OTHER, "someone else");
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.OWNER_MISMATCH, probe.state());
        assertFalse(probe.ownerMatched());
    }

    @Test
    void corruptAndMultipleCandidatesAreMultipleOrCorrupt() throws Exception {
        Path dir = tempDir.resolve("playerdata");
        Files.createDirectories(dir);
        Files.write(dir.resolve(UUID_TEXT + ".dat"), "not gzip at all".getBytes(StandardCharsets.UTF_8));
        var corrupt = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, corrupt.state());

        // Both layouts present at once is multiple-candidate corruption.
        Path modern = tempDir.resolve("players").resolve("data");
        Files.createDirectories(modern);
        Files.write(modern.resolve(UUID_TEXT + ".dat"), new byte[] {1});
        var multiple = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, multiple.state());
    }

    @Test
    void compressedOverFourMiBIsCorrupt() throws Exception {
        Path dir = tempDir.resolve("playerdata");
        Files.createDirectories(dir);
        byte[] oversized = new byte[FOUR_MIB + 1];
        java.util.Arrays.fill(oversized, (byte) 0x5A);
        Files.write(dir.resolve(UUID_TEXT + ".dat"), oversized);
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, probe.state(),
                "compressed .dat over the frozen 4 MiB budget must be rejected");
        assertNull(probe.fileSha256());
    }

    @Test
    void decompressedOverFourMiBIsCorrupt() throws Exception {
        // Highly compressible payload: the gzip file stays far below 4 MiB,
        // but the decompressed image exceeds the 4 MiB budget.
        byte[] root = rootCompound(
                tagString("UUID", UUID_TEXT),
                tagByteArray("Blob", new byte[FOUR_MIB + 32]));
        writeGzipped(tempDir, root);
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, probe.state(),
                "decompressed .dat over the frozen 4 MiB budget must be rejected");
    }

    @Test
    void overDepthNbtIsCorrupt() throws Exception {
        byte[] wrapped = tagString("UUID", UUID_TEXT);
        for (int i = 0; i < 70; i++) {
            wrapped = tagCompound("a", wrapped);
        }
        writeGzipped(tempDir, rootCompound(wrapped));
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, probe.state(),
                "NBT nested deeper than the structural bound must be rejected");
    }

    @Test
    void overTagCountNbtIsCorrupt() throws Exception {
        byte[] root = rootCompound(
                tagString("UUID", UUID_TEXT),
                tagIntList("Ints", 65_537));
        writeGzipped(tempDir, root);
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, probe.state(),
                "NBT with more tags than the structural bound must be rejected");
    }

    @Test
    void truncatedNbtIsCorrupt() throws Exception {
        byte[] root = rootCompound(tagString("UUID", UUID_TEXT), tagString("CustomText", "vanilla"));
        byte[] truncated = java.util.Arrays.copyOf(root, root.length - 3);
        writeGzipped(tempDir, truncated);
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, probe.state());
    }

    @Test
    void markerBytesInsideByteArrayPayloadDoNotCount() throws Exception {
        // Structural matching: marker text buried in an opaque byte-array
        // payload is not a tag name/string value, so it must not match.
        String rawMarker = "fugu_blocks:asset_gen_v1 v1|3|2|" + "a".repeat(64)
                + " fugu_blocks:save_barrier_nonce nonce-att-9";
        byte[] root = rootCompound(
                tagString("UUID", UUID_TEXT),
                tagByteArray("Blob", rawMarker.getBytes(StandardCharsets.UTF_8)));
        writeGzipped(tempDir, root);
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, probe.state(),
                "raw substring inside a byte-array payload is outside NBT string structure");
        assertNull(probe.assetGenMarker());
        assertFalse(probe.containsText("nonce-att-9"));
    }

    @Test
    void trailingRawMarkerBytesOutsideNbtAreCorrupt() throws Exception {
        byte[] root = rootCompound(tagString("UUID", UUID_TEXT));
        byte[] withTrailing = java.util.Arrays.copyOf(root, root.length + 32);
        System.arraycopy("fugu_blocks:asset_gen_v1 v1|1|0|".getBytes(StandardCharsets.UTF_8),
                0, withTrailing, root.length, 32);
        writeGzipped(tempDir, withTrailing);
        var probe = new PlayerDatFileProbe().probe(tempDir, UUID_TEXT);
        assertEquals(PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, probe.state(),
                "bytes after the root compound break the NBT structure and must be rejected");
    }

    @Test
    void preEffectAbsenceProvedIsMarkerLevelNotWholeFileHash() throws Exception {
        writeDat(tempDir, ACTOR, "vanilla v1 position");
        var probeTool = new PlayerDatFileProbe();
        var before = probeTool.probe(tempDir, UUID_TEXT);
        // Vanilla autosave changes bytes (and whole-file hash) but no markers.
        writeDat(tempDir, ACTOR, "vanilla v2 moved elsewhere");
        var afterVanilla = probeTool.probe(tempDir, UUID_TEXT);
        assertFalse(before.fileSha256().equals(afterVanilla.fileSha256()));
        assertTrue(PlayerDatFileProbe.preEffectAbsenceProved(
                before, afterVanilla, "nonce-att-1", "o1:att-1"));

        // Marker stamped with this attempt's nonce defeats the proof.
        writeDat(tempDir, ACTOR, "fugu_blocks:save_barrier_nonce nonce-att-1");
        var afterStamped = probeTool.probe(tempDir, UUID_TEXT);
        assertFalse(PlayerDatFileProbe.preEffectAbsenceProved(
                before, afterStamped, "nonce-att-1", "o1:att-1"));

        // asset_gen marker change defeats the proof for with-marker images.
        String gen1 = "fugu_blocks:asset_gen_v1 v1|1|0|" + "b".repeat(64);
        String gen2 = "fugu_blocks:asset_gen_v1 v1|2|1|" + "c".repeat(64);
        writeDat(tempDir, ACTOR, gen1);
        var g1 = probeTool.probe(tempDir, UUID_TEXT);
        writeDat(tempDir, ACTOR, gen2);
        var g2 = probeTool.probe(tempDir, UUID_TEXT);
        assertFalse(PlayerDatFileProbe.preEffectAbsenceProved(g1, g2, "nonce-x", "o1:att-2"));
        assertTrue(PlayerDatFileProbe.preEffectAbsenceProved(g1, g1, "nonce-x", "o1:att-2"));
    }
}
