package dev.fugu.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.DeflaterOutputStream;
import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RegionBlockVerifierTest {

    @TempDir Path tempDir;

    // ---------- fixtures ----------

    private record Written(Path file, int sectorOffset, int sectorCount) {}

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var gz = new java.util.zip.GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    private static byte[] zlib(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var deflater = new DeflaterOutputStream(out)) {
            deflater.write(raw);
        }
        return out.toByteArray();
    }

    private static int indexOf(int cx, int cz) {
        return (cx & 31) + (cz & 31) * 32;
    }

    private Path writeRegion(String fileName, Map<Integer, byte[]> payloadByIndex, Map<Integer, Integer> typeByIndex) throws IOException {
        return writeRegion(fileName, payloadByIndex, typeByIndex, Map.of());
    }

    private Path writeRegion(
            String fileName, Map<Integer, byte[]> payloadByIndex, Map<Integer, Integer> typeByIndex, Map<Integer, byte[]> externalByIndex)
            throws IOException {
        Path file = tempDir.resolve(fileName);
        // header 2 sectors, then chunk sectors sequentially
        solveSectors(payloadByIndex);
        int sectorCursor = 2;
        Map<Integer, int[]> layout = new java.util.LinkedHashMap<>();
        for (Integer index : payloadByIndex.keySet()) {
            byte[] payload = payloadByIndex.get(index);
            int sectors = Math.max(1, (5 + payload.length + 4095) / 4096);
            layout.put(index, new int[] {sectorCursor, sectors});
            sectorCursor += sectors;
        }
        byte[] header = new byte[8192];
        int totalSectors = sectorCursor;
        byte[] fileBytes = new byte[totalSectors * 4096];
        System.arraycopy(header, 0, fileBytes, 0, 8192);
        for (Map.Entry<Integer, byte[]> e : payloadByIndex.entrySet()) {
            int index = e.getKey();
            int[] loc = layout.get(index);
            int locPos = index * 4;
            fileBytes[locPos] = (byte) ((loc[0] >> 16) & 0xFF);
            fileBytes[locPos + 1] = (byte) ((loc[0] >> 8) & 0xFF);
            fileBytes[locPos + 2] = (byte) (loc[0] & 0xFF);
            fileBytes[locPos + 3] = (byte) loc[1];
            int sectorStart = loc[0] * 4096;
            byte[] payload = e.getValue();
            int length = payload.length + 1;
            fileBytes[sectorStart] = (byte) ((length >> 24) & 0xFF);
            fileBytes[sectorStart + 1] = (byte) ((length >> 16) & 0xFF);
            fileBytes[sectorStart + 2] = (byte) ((length >> 8) & 0xFF);
            fileBytes[sectorStart + 3] = (byte) (length & 0xFF);
            fileBytes[sectorStart + 4] = (byte) (int) typeByIndex.getOrDefault(index, 3);
            System.arraycopy(payload, 0, fileBytes, sectorStart + 5, payload.length);
        }
        Files.write(file, fileBytes);
        for (Map.Entry<Integer, byte[]> e : externalByIndex.entrySet()) {
            int index = e.getKey();
            int cx = index % 32;
            int cz = index / 32;
            // External files for the fixtures below live in the same region (r.0.0).
            Files.write(tempDir.resolve("c." + cx + "." + cz + ".mcc"), e.getValue());
        }
        return file;
    }

    private static void solveSectors(Map<Integer, byte[]> payloadByIndex) {
        // (kept tiny: sector layout is computed in writeRegion)
    }

    private PureJavaNbt.Tag regionChunkRoot(
            int cx, int cz, List<PureJavaNbt.Tag> sections, boolean withLoaderValues, String status, boolean emptyPaletteSection) {
        List<PureJavaNbt.Tag> children = new ArrayList<>();
        children.add(PureJavaNbt.Tag.ofInt("xPos", cx));
        children.add(PureJavaNbt.Tag.ofInt("zPos", cz));
        children.add(PureJavaNbt.Tag.ofString("Status", status));
        children.add(PureJavaNbt.Tag.ofList("sections", PureJavaNbt.TAG_COMPOUND, sections));
        if (withLoaderValues) {
            children.add(
                    NbtFixtures.compound(
                            "ChunkBukkitValues",
                            PureJavaNbt.Tag.ofString("fuguqol:loader_id", "11111111-2222-3333-4444-555555555555"),
                            PureJavaNbt.Tag.ofString("fuguqol:loader_pos", "1,64,2")));
        }
        Map<String, PureJavaNbt.Tag> map = new java.util.LinkedHashMap<>();
        for (PureJavaNbt.Tag child : children) {
            map.put(child.name(), child);
        }
        return PureJavaNbt.Tag.ofCompound("", map);
    }

    private PureJavaNbt.Tag sectionWithStoneLodestone() {
        int[] indices = new int[4096];
        indices[0] = 1; // minecraft:stone at local (0,0,0)
        indices[(0 * 16 + 2) * 16 + 1] = 2; // lodestone at local x=1,z=2,y=0 -> block (1,64,2) in section Y=4
        long[] packed = NbtFixtures.packIndices(indices, 4);
        PureJavaNbt.Tag blockStates =
                NbtFixtures.compound(
                        "block_states",
                        PureJavaNbt.Tag.ofList(
                                "palette",
                                PureJavaNbt.TAG_COMPOUND,
                                List.of(
                                        NbtFixtures.paletteEntry("minecraft:air"),
                                        NbtFixtures.paletteEntry("minecraft:stone"),
                                        NbtFixtures.paletteEntry("minecraft:lodestone"))),
                        PureJavaNbt.Tag.ofLongArray("data", packed));
        return NbtFixtures.compound("", PureJavaNbt.Tag.ofByte("Y", (byte) 4), blockStates);
    }

    private PureJavaNbt.Tag omittedSection() {
        return NbtFixtures.compound("", PureJavaNbt.Tag.ofByte("Y", (byte) 5));
    }

    private byte[] standardRegionNbt() throws IOException {
        PureJavaNbt.Tag root =
                regionChunkRoot(0, 0, List.of(sectionWithStoneLodestone(), omittedSection()), true, "minecraft:full", false);
        return PureJavaNbt.toBytes(root);
    }

    // LZ4 fixture encoder: alternating RAW (0x10) and literal-only LZ4 (0x20) blocks, terminator included.
    private static byte[] encodeLz4Frame(byte[] data) {
        return encodeLz4Frame(data, true, false, 0);
    }

    private static byte[] encodeLz4Frame(byte[] data, boolean includeTerminator, boolean compressedHashOnly, int trailingBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int blockSize = 1024; // token exponent 0 -> 1 << (10+0)
        int pos = 0;
        int blockNo = 0;
        while (pos < data.length) {
            int len = Math.min(blockSize, data.length - pos);
            byte[] block = java.util.Arrays.copyOfRange(data, pos, pos + len);
            boolean raw = blockNo % 2 == 0;
            byte[] payload = raw ? block : encodeLz4LiteralBlock(block);
            int token = (raw ? 0x10 : 0x20) | 0;
            writeLz4Header(out, token, payload.length, len, compressedHashOnly ? payload : block);
            out.writeBytes(payload);
            pos += len;
            blockNo++;
        }
        if (includeTerminator) {
            writeLz4Header(out, 0, 0, 0, new byte[0]);
        }
        for (int i = 0; i < trailingBytes; i++) {
            out.write(0x7F);
        }
        return out.toByteArray();
    }

    private static byte[] encodeLz4LiteralBlock(byte[] block) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int len = block.length;
        if (len < 15) {
            out.write((len << 4));
        } else {
            out.write(0xF0);
            int remaining = len - 15;
            while (remaining >= 255) {
                out.write(255);
                remaining -= 255;
            }
            out.write(remaining);
        }
        out.writeBytes(block);
        return out.toByteArray();
    }

    private static void writeLz4Header(ByteArrayOutputStream out, int token, int compressedLen, int decompressedLen, byte[] decompressed) {
        out.writeBytes(new byte[] {'L', 'Z', '4', 'B', 'l', 'o', 'c', 'k'});
        out.write(token);
        writeIntLE(out, compressedLen);
        writeIntLE(out, decompressedLen);
        int hash = RegionBlockVerifier.xxHash32(decompressed, 0, decompressed.length, RegionBlockVerifier.LZ4_HASH_SEED) & 0x0FFF_FFFF;
        writeIntLE(out, decompressed.length == 0 && compressedLen == 0 ? 0 : hash);
    }

    private static void writeIntLE(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >> 8) & 0xFF);
        out.write((value >> 16) & 0xFF);
        out.write((value >> 24) & 0xFF);
    }

    private Path writeStandardWithType(int type, byte[] payload) throws IOException {
        return writeRegion("r.0.0.mca", Map.of(indexOf(0, 0), payload), Map.of(indexOf(0, 0), type));
    }

    // ---------- tests ----------

    @Test
    void gzipRegionChunkVerifiesBlockAndLoaderValues() throws Exception {
        Path file = writeStandardWithType(1, gzip(standardRegionNbt()));
        var chunk = RegionBlockVerifier.loadRegionChunk(file, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, chunk.verdict(), chunk.reason());
        assertEquals("minecraft:full", chunk.status());
        assertEquals("11111111-2222-3333-4444-555555555555", chunk.chunkBukkitValues().get("fuguqol:loader_id"));
        assertEquals("1,64,2", chunk.chunkBukkitValues().get("fuguqol:loader_pos"));
        assertTrue(chunk.hasLoaderTraces());

        var lodestone = chunk.blockAt(1, 64, 2, 0, 128);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, lodestone.verdict());
        assertEquals("minecraft:lodestone", lodestone.blockData());

        var stone = chunk.blockAt(0, 64, 0, 0, 128);
        assertEquals("minecraft:stone", stone.blockData());
    }

    @Test
    void zlibAndUncompressedRegionChunksVerify() throws Exception {
        Path zlibFile = tempDir.resolve("zlib");
        Files.createDirectories(zlibFile);
        Path zfile = writeRegionInDir(zlibFile, 2, zlib(standardRegionNbt()));
        var zchunk = RegionBlockVerifier.loadRegionChunk(zfile, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, zchunk.verdict(), zchunk.reason());
        assertEquals("minecraft:lodestone", zchunk.blockAt(1, 64, 2, 0, 128).blockData());

        Path rawFile = tempDir.resolve("raw");
        Files.createDirectories(rawFile);
        Path rfile = writeRegionInDir(rawFile, 3, standardRegionNbt());
        var rchunk = RegionBlockVerifier.loadRegionChunk(rfile, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, rchunk.verdict(), rchunk.reason());
        assertEquals("minecraft:stone", rchunk.blockAt(0, 64, 0, 0, 128).blockData());
    }

    private Path writeRegionInDir(Path dir, int type, byte[] payload) throws IOException {
        Path file = dir.resolve("r.0.0.mca");
        byte[] fileBytes = new byte[8192 + 8192];
        int index = indexOf(0, 0);
        int sectors = Math.max(1, (5 + payload.length + 4095) / 4096);
        fileBytes[index * 4] = 0;
        fileBytes[index * 4 + 1] = 0;
        fileBytes[index * 4 + 2] = 2;
        fileBytes[index * 4 + 3] = (byte) sectors;
        int start = 8192;
        int length = payload.length + 1;
        fileBytes[start] = (byte) ((length >> 24) & 0xFF);
        fileBytes[start + 1] = (byte) ((length >> 16) & 0xFF);
        fileBytes[start + 2] = (byte) ((length >> 8) & 0xFF);
        fileBytes[start + 3] = (byte) (length & 0xFF);
        fileBytes[start + 4] = (byte) type;
        System.arraycopy(payload, 0, fileBytes, start + 5, payload.length);
        Files.write(file, fileBytes);
        return file;
    }

    @Test
    void lz4RegionChunkVerifies() throws Exception {
        byte[] nbt = standardRegionNbt();
        assertTrue(nbt.length > 1024, "fixture should span multiple LZ4 blocks");
        Path file = writeStandardWithType(4, encodeLz4Frame(nbt));
        var chunk = RegionBlockVerifier.loadRegionChunk(file, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, chunk.verdict(), chunk.reason());
        assertEquals("minecraft:lodestone", chunk.blockAt(1, 64, 2, 0, 128).blockData());
        assertTrue(chunk.hasLoaderTraces());
    }

    @Test
    void lz4CorruptedHashIsRejected() throws Exception {
        byte[] payload = encodeLz4Frame(standardRegionNbt());
        // flip the last payload byte inside the compressed stream (before terminator tail is fine too)
        payload[payload.length - 30] ^= 0x5A;
        Path file = writeStandardWithType(4, payload);
        var chunk = RegionBlockVerifier.loadRegionChunk(file, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, chunk.verdict());
    }

    @Test
    void omittedSectionIsAllAirButEmptyPaletteIsCorrupt() throws Exception {
        Path file = writeStandardWithType(1, gzip(standardRegionNbt()));
        var chunk = RegionBlockVerifier.loadRegionChunk(file, 0, 0);
        // Section Y=5 exists without block_states, section Y=6 is absent entirely: both all-air.
        var omitted = chunk.blockAt(3, 5 * 16 + 2, 3, 0, 128);
        assertEquals(RegionBlockVerifier.Verdict.OMITTED_ALL_AIR, omitted.verdict());
        assertEquals("minecraft:air", omitted.blockData());
        var absent = chunk.blockAt(3, 6 * 16 + 2, 3, 0, 128);
        assertEquals(RegionBlockVerifier.Verdict.OMITTED_ALL_AIR, absent.verdict());

        // Empty palette -> corrupt.
        PureJavaNbt.Tag badSection =
                NbtFixtures.compound(
                        "",
                        PureJavaNbt.Tag.ofByte("Y", (byte) 4),
                        NbtFixtures.compound(
                                "block_states",
                                PureJavaNbt.Tag.ofList("palette", PureJavaNbt.TAG_COMPOUND, List.of())));
        PureJavaNbt.Tag root = regionChunkRoot(0, 0, List.of(badSection), false, "minecraft:full", true);
        Path badFile = writeStandardWithType(1, gzip(PureJavaNbt.toBytes(root)));
        var bad = RegionBlockVerifier.loadRegionChunk(badFile, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, bad.verdict());
    }

    @Test
    void coordinateAndStatusMismatchAreCorruptAndMissingChunkIsNotGenerated() throws Exception {
        // xPos mismatch
        PureJavaNbt.Tag wrongRoot = regionChunkRoot(7, 0, List.of(sectionWithStoneLodestone()), false, "minecraft:full", false);
        Path wrongFile = writeStandardWithType(1, gzip(PureJavaNbt.toBytes(wrongRoot)));
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadRegionChunk(wrongFile, 0, 0).verdict());

        // Status != full
        PureJavaNbt.Tag statusRoot = regionChunkRoot(0, 0, List.of(sectionWithStoneLodestone()), false, "minecraft:incremental", false);
        Path statusFile = writeStandardWithType(1, gzip(PureJavaNbt.toBytes(statusRoot)));
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadRegionChunk(statusFile, 0, 0).verdict());

        // Location zero for chunk (5,5) in the same file.
        Path file = writeStandardWithType(1, gzip(standardRegionNbt()));
        assertEquals(RegionBlockVerifier.Verdict.NOT_GENERATED, RegionBlockVerifier.loadRegionChunk(file, 5, 5).verdict());
        // Missing file entirely.
        assertEquals(RegionBlockVerifier.Verdict.NOT_GENERATED, RegionBlockVerifier.loadRegionChunk(tempDir.resolve("r.9.9.mca"), 288, 288).verdict());
    }

    @Test
    void externalMccChunkIsRead() throws Exception {
        byte[] payload = gzip(standardRegionNbt());
        Map<Integer, byte[]> byIndex = Map.of(indexOf(0, 0), new byte[] {0});
        Map<Integer, Integer> types = Map.of(indexOf(0, 0), 0x81); // GZIP + external bit
        Map<Integer, byte[]> external = Map.of(indexOf(0, 0), payload);
        Path file = writeRegion("r.0.0.mca", byIndex, types, external);
        var chunk = RegionBlockVerifier.loadRegionChunk(file, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, chunk.verdict(), chunk.reason());
        assertTrue(chunk.hasLoaderTraces());
    }

    @Test
    void entitiesChunkVerifiesPositionAndFrame() throws Exception {
        UUID frameUuid = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        int[] uuidInts =
                new int[] {
                    (int) (frameUuid.getMostSignificantBits() >> 32),
                    (int) frameUuid.getMostSignificantBits(),
                    (int) (frameUuid.getLeastSignificantBits() >> 32),
                    (int) frameUuid.getLeastSignificantBits()
                };
        PureJavaNbt.Tag frame =
                NbtFixtures.compound(
                        "",
                        PureJavaNbt.Tag.ofIntArray("UUID", uuidInts),
                        PureJavaNbt.Tag.ofString("id", "minecraft:item_frame"),
                        PureJavaNbt.Tag.ofByte("Invisible", (byte) 1),
                        NbtFixtures.compound("BukkitValues", PureJavaNbt.Tag.ofByte("fuguqol:hidden_frame", (byte) 1)));
        PureJavaNbt.Tag root =
                NbtFixtures.compound(
                        "",
                        PureJavaNbt.Tag.ofInt("DataVersion", 4440),
                        PureJavaNbt.Tag.ofIntArray("Position", new int[] {0, 0}),
                        PureJavaNbt.Tag.ofList("Entities", PureJavaNbt.TAG_COMPOUND, List.of(frame)));
        Path entitiesDir = tempDir.resolve("entities");
        Files.createDirectories(entitiesDir);
        Path file = entitiesDir.resolve("r.0.0.mca");
        byte[] nbt = PureJavaNbt.toBytes(root);
        byte[] payload = gzip(nbt);
        int index = indexOf(0, 0);
        byte[] fileBytes = new byte[16384];
        int sectors = Math.max(1, (5 + payload.length + 4095) / 4096);
        fileBytes[index * 4 + 2] = 2;
        fileBytes[index * 4 + 3] = (byte) sectors;
        int start = 8192;
        int length = payload.length + 1;
        fileBytes[start] = (byte) ((length >> 24) & 0xFF);
        fileBytes[start + 1] = (byte) ((length >> 16) & 0xFF);
        fileBytes[start + 2] = (byte) ((length >> 8) & 0xFF);
        fileBytes[start + 3] = (byte) (length & 0xFF);
        fileBytes[start + 4] = 1;
        System.arraycopy(payload, 0, fileBytes, start + 5, payload.length);
        Files.write(file, fileBytes);

        var chunk = RegionBlockVerifier.loadEntitiesChunk(file, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, chunk.verdict(), chunk.reason());
        assertEquals(4440, chunk.dataVersion());
        assertEquals(1, chunk.entities().size());
        var entity = chunk.entities().get(0);
        assertEquals(frameUuid.toString(), entity.uuid());
        assertEquals("minecraft:item_frame", entity.id());
        assertTrue(entity.invisible());
        assertTrue(entity.bukkitValueKeys().contains("fuguqol:hidden_frame"));

        // Position mismatch -> corrupt (root claims [1,0] while the file slot is chunk (0,0)).
        PureJavaNbt.Tag mismatchRoot =
                NbtFixtures.compound(
                        "",
                        PureJavaNbt.Tag.ofInt("DataVersion", 4440),
                        PureJavaNbt.Tag.ofIntArray("Position", new int[] {1, 0}),
                        PureJavaNbt.Tag.ofList("Entities", PureJavaNbt.TAG_COMPOUND, List.of(frame)));
        byte[] mismatchPayload = gzip(PureJavaNbt.toBytes(mismatchRoot));
        byte[] mismatchBytes = new byte[16384];
        int mismatchSectors = Math.max(1, (5 + mismatchPayload.length + 4095) / 4096);
        mismatchBytes[index * 4 + 2] = 2;
        mismatchBytes[index * 4 + 3] = (byte) mismatchSectors;
        int mismatchLength = mismatchPayload.length + 1;
        mismatchBytes[start] = (byte) ((mismatchLength >> 24) & 0xFF);
        mismatchBytes[start + 1] = (byte) ((mismatchLength >> 16) & 0xFF);
        mismatchBytes[start + 2] = (byte) ((mismatchLength >> 8) & 0xFF);
        mismatchBytes[start + 3] = (byte) (mismatchLength & 0xFF);
        mismatchBytes[start + 4] = 1;
        System.arraycopy(mismatchPayload, 0, mismatchBytes, start + 5, mismatchPayload.length);
        Path mismatchFile = entitiesDir.resolve("mismatch.mca");
        Files.write(mismatchFile, mismatchBytes);
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadEntitiesChunk(mismatchFile, 0, 0).verdict());
    }

    @Test
    void bagsYmlPureJavaGzipNbtVerification() throws Exception {
        String bagUuid = "12345678-1234-1234-1234-123456789abc";
        PureJavaNbt.Tag whiteConcrete =
                NbtFixtures.compound("", PureJavaNbt.Tag.ofString("id", "minecraft:white_concrete"), PureJavaNbt.Tag.ofInt("count", 3));
        String encoded = Base64.getEncoder().encodeToString(PureJavaNbt.gzip(whiteConcrete));
        String yaml =
                "bags:\n"
                        + "  " + bagUuid + ":\n"
                        + "    rarity: COMMON\n"
                        + "    slots:\n"
                        + "      '0':\n"
                        + "        count: 7\n"
                        + "        item-bytes: " + encoded + "\n"
                        + "      '1':\n"
                        + "        count: 2\n"
                        + "        item-bytes: " + encoded + "\n";
        Path bagsYml = tempDir.resolve("bags.yml");
        Files.writeString(bagsYml, yaml, StandardCharsets.UTF_8);

        var result = RegionBlockVerifier.verifyBagMaterial(bagsYml, bagUuid, "minecraft:white_concrete");
        assertTrue(result.ok(), result.reason());
        assertEquals(9L, result.matchedCount());
        assertEquals(9L, result.materialTotals().get("minecraft:white_concrete"));

        var missing = RegionBlockVerifier.verifyBagMaterial(bagsYml, "00000000-0000-0000-0000-000000000000", "minecraft:white_concrete");
        assertFalse(missing.ok());

        // mtime gate: created after the file's mtime -> not ok.
        long future = Files.getLastModifiedTime(bagsYml).toMillis() + 60_000L;
        var stale = RegionBlockVerifier.verifyBagMaterial(bagsYml, bagUuid, "minecraft:white_concrete", future);
        assertFalse(stale.ok());
    }

    @Test
    void longArrayPackingCoversOffsetsBeyond32AndFiveBitEntries() throws Exception {
        // 17-entry palette => 5 bits/entry, 12 entries per long (non-cross-boundary).
        List<PureJavaNbt.Tag> palette = new ArrayList<>();
        for (int i = 0; i < 17; i++) {
            palette.add(NbtFixtures.paletteEntry("test:block" + i));
        }
        int[] indices = new int[4096];
        indices[15] = 16; // localX=15 -> offset 60 (bits=5: (15%12)*5=15 in long 1, still >=32-bit territory covered below)
        indices[4095] = 1; // last entry of the section
        indices[12] = 2; // first entry of long #1 (offset 0)
        indices[19] = 3; // long #1 offset 35 (>= 32)
        indices[7] = 4; // long #0 offset 35 (>= 32)
        indices[13] = 5; // long #1 offset 5
        long[] packed = NbtFixtures.packIndices(indices, 5);
        PureJavaNbt.Tag blockStates =
                NbtFixtures.compound(
                        "block_states",
                        PureJavaNbt.Tag.ofList("palette", PureJavaNbt.TAG_COMPOUND, palette),
                        PureJavaNbt.Tag.ofLongArray("data", packed));
        PureJavaNbt.Tag section =
                NbtFixtures.compound("", PureJavaNbt.Tag.ofByte("Y", (byte) 4), blockStates);
        PureJavaNbt.Tag root = regionChunkRoot(0, 0, List.of(section), false, "minecraft:full", false);
        Path file = writeStandardWithType(1, gzip(PureJavaNbt.toBytes(root)));
        var chunk = RegionBlockVerifier.loadRegionChunk(file, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, chunk.verdict(), chunk.reason());
        assertEquals("test:block16", chunk.blockAt(15, 64, 0, 0, 128).blockData());
        assertEquals("test:block1", chunk.blockAt(15, 79, 15, 0, 128).blockData());
        assertEquals("test:block2", chunk.blockAt(12, 64, 0, 0, 128).blockData());
        assertEquals("test:block3", chunk.blockAt(3, 64, 1, 0, 128).blockData());
        assertEquals("test:block4", chunk.blockAt(7, 64, 0, 0, 128).blockData());
        assertEquals("test:block5", chunk.blockAt(13, 64, 0, 0, 128).blockData());

        // Four-bit packing at the far edge: localX=15 is offset 60 in the first long.
        int[] indices4 = new int[4096];
        indices4[15] = 2;
        indices4[4095] = 1;
        long[] packed4 = NbtFixtures.packIndices(indices4, 4);
        PureJavaNbt.Tag blockStates4 =
                NbtFixtures.compound(
                        "block_states",
                        PureJavaNbt.Tag.ofList(
                                "palette",
                                PureJavaNbt.TAG_COMPOUND,
                                List.of(
                                        NbtFixtures.paletteEntry("minecraft:air"),
                                        NbtFixtures.paletteEntry("minecraft:stone"),
                                        NbtFixtures.paletteEntry("minecraft:lodestone"))),
                        PureJavaNbt.Tag.ofLongArray("data", packed4));
        PureJavaNbt.Tag section4 =
                NbtFixtures.compound("", PureJavaNbt.Tag.ofByte("Y", (byte) 4), blockStates4);
        PureJavaNbt.Tag root4 = regionChunkRoot(0, 0, List.of(section4), false, "minecraft:full", false);
        Path file4 = writeStandardWithType(1, gzip(PureJavaNbt.toBytes(root4)));
        var chunk4 = RegionBlockVerifier.loadRegionChunk(file4, 0, 0);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, chunk4.verdict(), chunk4.reason());
        assertEquals("minecraft:lodestone", chunk4.blockAt(15, 64, 0, 0, 128).blockData());
        assertEquals("minecraft:stone", chunk4.blockAt(15, 79, 15, 0, 128).blockData());
    }

    @Test
    void intArrayBlockStatesDataIsCorrupt() throws Exception {
        long[] packed = NbtFixtures.packIndices(new int[4096], 4);
        int[] packedInts = new int[packed.length];
        PureJavaNbt.Tag blockStates =
                NbtFixtures.compound(
                        "block_states",
                        PureJavaNbt.Tag.ofList(
                                "palette",
                                PureJavaNbt.TAG_COMPOUND,
                                List.of(
                                        NbtFixtures.paletteEntry("minecraft:air"),
                                        NbtFixtures.paletteEntry("minecraft:stone"))),
                        PureJavaNbt.Tag.ofIntArray("data", packedInts));
        PureJavaNbt.Tag section =
                NbtFixtures.compound("", PureJavaNbt.Tag.ofByte("Y", (byte) 4), blockStates);
        PureJavaNbt.Tag root = regionChunkRoot(0, 0, List.of(section), false, "minecraft:full", false);
        Path file = writeStandardWithType(1, gzip(PureJavaNbt.toBytes(root)));
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadRegionChunk(file, 0, 0).verdict());
    }

    @Test
    void trailingNbtBytesAfterRootAreCorrupt() throws Exception {
        byte[] raw = standardRegionNbt();
        byte[] withTrailing = java.util.Arrays.copyOf(raw, raw.length + 1);
        assertThrows(IOException.class, () -> PureJavaNbt.parse(withTrailing));
        Path file = writeStandardWithType(1, gzip(withTrailing));
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadRegionChunk(file, 0, 0).verdict());
    }

    @Test
    void lz4CompressedDataHashMissingTerminatorAndTrailingBytesAreCorrupt() throws Exception {
        byte[] nbt = standardRegionNbt();
        Path compressedHashFile = writeStandardWithType(4, encodeLz4Frame(nbt, true, true, 0));
        assertEquals(
                RegionBlockVerifier.Verdict.CORRUPT,
                RegionBlockVerifier.loadRegionChunk(compressedHashFile, 0, 0).verdict(),
                "hash over compressed (not uncompressed) data must be rejected");
        Path noTerminatorFile = writeStandardWithType(4, encodeLz4Frame(nbt, false, false, 0));
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadRegionChunk(noTerminatorFile, 0, 0).verdict());
        Path trailingFile = writeStandardWithType(4, encodeLz4Frame(nbt, true, false, 3));
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadRegionChunk(trailingFile, 0, 0).verdict());
    }

    @Test
    void palettePropertiesWrongTypeIsCorrupt() throws Exception {
        PureJavaNbt.Tag badPropsType =
                NbtFixtures.compound(
                        "",
                        PureJavaNbt.Tag.ofString("Name", "minecraft:stone"),
                        PureJavaNbt.Tag.ofString("Properties", "facing=north"));
        PureJavaNbt.Tag badValueType =
                NbtFixtures.compound(
                        "",
                        PureJavaNbt.Tag.ofString("Name", "minecraft:stone"),
                        NbtFixtures.compound("Properties", PureJavaNbt.Tag.ofInt("facing", 1)));
        for (PureJavaNbt.Tag entry : List.of(badPropsType, badValueType)) {
            long[] packed = NbtFixtures.packIndices(new int[4096], 4);
            PureJavaNbt.Tag blockStates =
                    NbtFixtures.compound(
                            "block_states",
                            PureJavaNbt.Tag.ofList("palette", PureJavaNbt.TAG_COMPOUND, List.of(entry)),
                            PureJavaNbt.Tag.ofLongArray("data", packed));
            PureJavaNbt.Tag section =
                    NbtFixtures.compound("", PureJavaNbt.Tag.ofByte("Y", (byte) 4), blockStates);
            PureJavaNbt.Tag root = regionChunkRoot(0, 0, List.of(section), false, "minecraft:full", false);
            Path file = writeStandardWithType(1, gzip(PureJavaNbt.toBytes(root)));
            assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadRegionChunk(file, 0, 0).verdict());
        }
    }

    private int entitiesCaseCounter;

    private Path writeEntitiesFile(PureJavaNbt.Tag root) throws Exception {
        Path entitiesDir = tempDir.resolve("entities-cases");
        Files.createDirectories(entitiesDir);
        Path file = entitiesDir.resolve("case" + (entitiesCaseCounter++) + ".mca");
        byte[] payload = gzip(PureJavaNbt.toBytes(root));
        int index = indexOf(0, 0);
        byte[] fileBytes = new byte[16384];
        int sectors = Math.max(1, (5 + payload.length + 4095) / 4096);
        fileBytes[index * 4 + 2] = 2;
        fileBytes[index * 4 + 3] = (byte) sectors;
        int start = 8192;
        int length = payload.length + 1;
        fileBytes[start] = (byte) ((length >> 24) & 0xFF);
        fileBytes[start + 1] = (byte) ((length >> 16) & 0xFF);
        fileBytes[start + 2] = (byte) ((length >> 8) & 0xFF);
        fileBytes[start + 3] = (byte) (length & 0xFF);
        fileBytes[start + 4] = 1;
        System.arraycopy(payload, 0, fileBytes, start + 5, payload.length);
        Files.write(file, fileBytes);
        return file;
    }

    private PureJavaNbt.Tag entitiesRoot(PureJavaNbt.Tag entitiesTag) {
        List<PureJavaNbt.Tag> children = new ArrayList<>();
        children.add(PureJavaNbt.Tag.ofInt("DataVersion", 4440));
        children.add(PureJavaNbt.Tag.ofIntArray("Position", new int[] {0, 0}));
        if (entitiesTag != null) {
            children.add(entitiesTag);
        }
        Map<String, PureJavaNbt.Tag> map = new java.util.LinkedHashMap<>();
        for (PureJavaNbt.Tag child : children) {
            map.put(child.name(), child);
        }
        return PureJavaNbt.Tag.ofCompound("", map);
    }

    @Test
    void entitiesWrongTypeOrMissingRequiredTagsAreCorrupt() throws Exception {
        int[] uuidInts = new int[] {1, 2, 3, 4};
        PureJavaNbt.Tag validUuid = PureJavaNbt.Tag.ofIntArray("UUID", uuidInts);
        PureJavaNbt.Tag validId = PureJavaNbt.Tag.ofString("id", "minecraft:item_frame");
        PureJavaNbt.Tag validInvisible = PureJavaNbt.Tag.ofByte("Invisible", (byte) 1);
        PureJavaNbt.Tag validValues =
                NbtFixtures.compound("BukkitValues", PureJavaNbt.Tag.ofByte("fuguqol:hidden_frame", (byte) 1));
        List<List<PureJavaNbt.Tag>> corruptEntities =
                List.of(
                        List.of(PureJavaNbt.Tag.ofString("UUID", "not-an-int-array"), validId, validInvisible, validValues),
                        List.of(validId, validInvisible, validValues), // UUID missing
                        List.of(validUuid, PureJavaNbt.Tag.ofInt("id", 7), validInvisible, validValues),
                        List.of(validUuid, validInvisible, validValues), // id missing
                        List.of(validUuid, validId, PureJavaNbt.Tag.ofString("Invisible", "yes"), validValues),
                        List.of(
                                validUuid,
                                validId,
                                validInvisible,
                                PureJavaNbt.Tag.ofList("BukkitValues", PureJavaNbt.TAG_STRING, List.of())));
        for (List<PureJavaNbt.Tag> children : corruptEntities) {
            PureJavaNbt.Tag entity = NbtFixtures.compound("", children.toArray(new PureJavaNbt.Tag[0]));
            PureJavaNbt.Tag root =
                    entitiesRoot(PureJavaNbt.Tag.ofList("Entities", PureJavaNbt.TAG_COMPOUND, List.of(entity)));
            Path file = writeEntitiesFile(root);
            assertEquals(
                    RegionBlockVerifier.Verdict.CORRUPT,
                    RegionBlockVerifier.loadEntitiesChunk(file, 0, 0).verdict(),
                    "entity children=" + children.stream().map(PureJavaNbt.Tag::name).toList());
        }
        // Entities itself: wrong type and missing are both CORRUPT.
        PureJavaNbt.Tag validEntity =
                NbtFixtures.compound("", validUuid, validId, validInvisible, validValues);
        Path wrongTypeFile =
                writeEntitiesFile(entitiesRoot(NbtFixtures.compound("Entities", validEntity)));
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadEntitiesChunk(wrongTypeFile, 0, 0).verdict());
        Path missingFile = writeEntitiesFile(entitiesRoot(null));
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadEntitiesChunk(missingFile, 0, 0).verdict());
        // Sanity: the fully valid entity verifies through the same helper.
        Path validFile =
                writeEntitiesFile(
                        entitiesRoot(PureJavaNbt.Tag.ofList("Entities", PureJavaNbt.TAG_COMPOUND, List.of(validEntity))));
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, RegionBlockVerifier.loadEntitiesChunk(validFile, 0, 0).verdict());
    }

    @Test
    void negativeChunkCoordinatesAndMissingExternalFile() throws Exception {
        // Chunk (-1,-1) lives in r.-1.-1.mca at sector-table index 1023.
        PureJavaNbt.Tag root =
                regionChunkRoot(-1, -1, List.of(sectionWithStoneLodestone(), omittedSection()), false, "minecraft:full", false);
        Path dir = tempDir.resolve("negative");
        Files.createDirectories(dir);
        Path file = dir.resolve("r.-1.-1.mca");
        byte[] payload = gzip(PureJavaNbt.toBytes(root));
        byte[] fileBytes = new byte[16384];
        int index = indexOf(-1, -1);
        int sectors = Math.max(1, (5 + payload.length + 4095) / 4096);
        fileBytes[index * 4 + 2] = 2;
        fileBytes[index * 4 + 3] = (byte) sectors;
        int start = 8192;
        int length = payload.length + 1;
        fileBytes[start] = (byte) ((length >> 24) & 0xFF);
        fileBytes[start + 1] = (byte) ((length >> 16) & 0xFF);
        fileBytes[start + 2] = (byte) ((length >> 8) & 0xFF);
        fileBytes[start + 3] = (byte) (length & 0xFF);
        fileBytes[start + 4] = 1;
        System.arraycopy(payload, 0, fileBytes, start + 5, payload.length);
        Files.write(file, fileBytes);
        var chunk = RegionBlockVerifier.loadRegionChunk(file, -1, -1);
        assertEquals(RegionBlockVerifier.Verdict.VERIFIED, chunk.verdict(), chunk.reason());
        assertEquals("minecraft:stone", chunk.blockAt(-16, 64, -16, 0, 128).blockData());
        assertEquals("minecraft:lodestone", chunk.blockAt(-15, 64, -14, 0, 128).blockData());

        // External (.mcc) bit set but the sibling file is absent -> CORRUPT (not NOT_GENERATED).
        Map<Integer, byte[]> byIndex = Map.of(indexOf(0, 0), new byte[] {0});
        Map<Integer, Integer> types = Map.of(indexOf(0, 0), 0x81);
        Path missingExternal = writeRegion("r.0.0.mca", byIndex, types, Map.of());
        assertEquals(RegionBlockVerifier.Verdict.CORRUPT, RegionBlockVerifier.loadRegionChunk(missingExternal, 0, 0).verdict());
    }
}
