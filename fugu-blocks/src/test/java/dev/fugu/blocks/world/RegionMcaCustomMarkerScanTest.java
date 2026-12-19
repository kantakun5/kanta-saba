package dev.fugu.blocks.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.db.BlocksDbTestSupport;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RegionMcaFileReader#scanCustomMarkers} (B-233b BASELINE-INIT-EMPTY):
 * fixture chunks carrying {@code fugu_blocks:} PDC keys are counted, a clean
 * vanilla-style chunk scans at zero markers, and missing/corrupt region data
 * follows the readable/corrupt contract without throwing.
 */
class RegionMcaCustomMarkerScanTest {

    @TempDir
    Path tempDir;

    private static final String WORLD = BlocksDbTestSupport.WORLD1;

    private WorldCell cell(int x, int y, int z) {
        return new WorldCell(WORLD, x, y, z);
    }

    @Test
    void missingRegionDirectoryIsReadableEmptyScan() throws Exception {
        Path world = tempDir.resolve("w-missing");
        var scan = RegionMcaFileReader.scanCustomMarkers(world);
        assertTrue(scan.readable());
        assertEquals(0, scan.chunkCount());
        assertEquals(0, scan.markerCount());
        assertTrue(scan.violations().isEmpty());
        assertNull(scan.error());

        Path emptyWorld = tempDir.resolve("w-empty-region");
        Files.createDirectories(emptyWorld.resolve("region"));
        var emptyScan = RegionMcaFileReader.scanCustomMarkers(emptyWorld);
        assertTrue(emptyScan.readable());
        assertEquals(0, emptyScan.chunkCount());
        assertEquals(0, emptyScan.markerCount());
    }

    @Test
    void fixtureChunkWithPdcMarkersIsDetected() throws Exception {
        Path world = tempDir.resolve("w-marked");
        McaTestFixtures.writeRegionChunk(world, cell(3, 64, 5), "minecraft:stone", 9L, "intent-1");

        var scan = RegionMcaFileReader.scanCustomMarkers(world);
        assertTrue(scan.readable(), scan.violations().toString());
        assertEquals(1, scan.chunkCount());
        // PublicBukkitValues carries fugu_blocks:chunk_gen + fugu_blocks:chunk_palette_v1.
        assertEquals(2, scan.markerCount());
        assertTrue(scan.violations().stream().anyMatch(v -> v.contains("fugu_blocks:chunk_gen")));
        assertTrue(scan.violations().stream().anyMatch(v -> v.contains("fugu_blocks:chunk_palette_v1")));
    }

    @Test
    void multipleRegionFilesAreAllScanned() throws Exception {
        Path world = tempDir.resolve("w-multi");
        McaTestFixtures.writeRegionChunk(world, cell(0, 64, 0), "minecraft:stone", 1L, "intent-a");
        // Block (600,600) is chunk (37,37) in region r.1.1: a second region file.
        McaTestFixtures.writeRegionChunk(world, cell(600, 64, 600), "minecraft:dirt", 2L, "intent-b");

        var scan = RegionMcaFileReader.scanCustomMarkers(world);
        assertTrue(scan.readable(), scan.violations().toString());
        assertEquals(2, scan.chunkCount());
        assertEquals(4, scan.markerCount());
    }

    @Test
    void cleanVanillaStyleChunkHasZeroMarkers() throws Exception {
        Path world = tempDir.resolve("w-clean");
        writeCleanRegionChunk(world, cell(1, 64, 2));

        var scan = RegionMcaFileReader.scanCustomMarkers(world);
        assertTrue(scan.readable(), scan.violations().toString());
        assertEquals(1, scan.chunkCount());
        assertEquals(0, scan.markerCount());
        assertTrue(scan.violations().isEmpty(), scan.violations().toString());
        assertNull(scan.error());
    }

    @Test
    void corruptRegionFileIsUnreadableNotThrown() throws Exception {
        Path world = tempDir.resolve("w-garbage");
        Path regionDir = Files.createDirectories(world.resolve("region"));
        Files.write(regionDir.resolve("r.0.0.mca"),
                "definitely not an mca file".getBytes(StandardCharsets.UTF_8));

        var scan = RegionMcaFileReader.scanCustomMarkers(world);
        assertFalse(scan.readable());
        assertEquals(0, scan.chunkCount());
        assertFalse(scan.violations().isEmpty());
        assertTrue(scan.error() != null && !scan.error().isBlank());
    }

    @Test
    void corruptChunkPayloadIsUnreadableNotThrown() throws Exception {
        Path world = tempDir.resolve("w-corrupt-payload");
        WorldCell cell = cell(3, 64, 5);
        McaTestFixtures.writeRegionChunk(world, cell, "minecraft:stone", 9L, "intent-1");
        Path region = RegionMcaFileReader.regionFile(world, cell.chunkX(), cell.chunkZ());
        byte[] bytes = Files.readAllBytes(region);
        for (int i = 8192 + 5; i < Math.min(bytes.length, 8192 + 64); i++) {
            bytes[i] = (byte) 0xA5;
        }
        Files.write(region, bytes);

        var scan = RegionMcaFileReader.scanCustomMarkers(world);
        assertFalse(scan.readable());
        assertEquals(0, scan.markerCount());
        assertFalse(scan.violations().isEmpty());
    }

    // ------------------------------------------------------------ clean chunk helper

    /**
     * Writes a structurally valid vanilla-style chunk (sections + stone palette, no
     * {@code fugu_blocks:} keys anywhere) into {@code <world>/region/r.<rx>.<rz>.mca}.
     */
    private static void writeCleanRegionChunk(Path worldFolder, WorldCell cell) throws IOException {
        byte[] nbt = cleanChunkNbt(cell);
        ByteArrayOutputStream compressedOut = new ByteArrayOutputStream();
        try (var deflater = new DeflaterOutputStream(compressedOut)) {
            deflater.write(nbt);
        }
        byte[] compressed = compressedOut.toByteArray();
        int sectorBytes = 5 + compressed.length;
        int sectorCount = (sectorBytes + 4095) / 4096;
        byte[] region = new byte[8192 + sectorCount * 4096];
        int index = Math.floorMod(cell.chunkX(), 32) + 32 * Math.floorMod(cell.chunkZ(), 32);
        int header = index * 4;
        region[header] = (byte) ((2 >>> 16) & 0xFF);
        region[header + 1] = (byte) ((2 >>> 8) & 0xFF);
        region[header + 2] = (byte) (2 & 0xFF);
        region[header + 3] = (byte) sectorCount;
        int pos = 8192;
        int length = 1 + compressed.length;
        region[pos++] = (byte) ((length >>> 24) & 0xFF);
        region[pos++] = (byte) ((length >>> 16) & 0xFF);
        region[pos++] = (byte) ((length >>> 8) & 0xFF);
        region[pos++] = (byte) (length & 0xFF);
        region[pos++] = (byte) 2;
        System.arraycopy(compressed, 0, region, pos, compressed.length);
        Files.createDirectories(worldFolder.resolve("region"));
        Files.write(RegionMcaFileReader.regionFile(worldFolder, cell.chunkX(), cell.chunkZ()), region);
    }

    private static byte[] cleanChunkNbt(WorldCell cell) throws IOException {
        byte[] paletteEntry = compoundPayload(tagString("Name", "minecraft:stone"));
        byte[] blockStates = tagCompound("block_states",
                tagList("palette", 10, List.of(paletteEntry)));
        byte[] section = compoundPayload(
                tagByte("Y", (byte) McaSectionVerifier.sectionYForBlockY(cell.y())),
                blockStates);
        return tagCompound("",
                tagInt("xPos", cell.chunkX()),
                tagInt("zPos", cell.chunkZ()),
                tagList("sections", 10, List.of(section)),
                tagString("Status", "minecraft:full"),
                tagCompound("minecraft:custom_data", tagString("example", "vanilla")));
    }

    private interface NbtBytes {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] nbt(NbtBytes writer) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            writer.write(out);
        }
        return baos.toByteArray();
    }

    private static byte[] tagByte(String name, byte value) throws IOException {
        return nbt(out -> {
            out.writeByte(1);
            out.writeUTF(name);
            out.writeByte(value);
        });
    }

    private static byte[] tagInt(String name, int value) throws IOException {
        return nbt(out -> {
            out.writeByte(3);
            out.writeUTF(name);
            out.writeInt(value);
        });
    }

    private static byte[] tagString(String name, String value) throws IOException {
        return nbt(out -> {
            out.writeByte(8);
            out.writeUTF(name);
            out.writeUTF(value);
        });
    }

    private static byte[] tagList(String name, int elementType, List<byte[]> elements) throws IOException {
        return nbt(out -> {
            out.writeByte(9);
            out.writeUTF(name);
            out.writeByte(elementType);
            out.writeInt(elements.size());
            for (byte[] element : elements) {
                out.write(element);
            }
        });
    }

    private static byte[] compoundPayload(byte[]... entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        for (byte[] entry : entries) {
            baos.write(entry);
        }
        baos.write(0);
        return baos.toByteArray();
    }

    private static byte[] tagCompound(String name, byte[]... entries) throws IOException {
        return nbt(out -> {
            out.writeByte(10);
            out.writeUTF(name);
            for (byte[] entry : entries) {
                out.write(entry);
            }
            out.writeByte(0);
        });
    }
}
