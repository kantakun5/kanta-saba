package dev.fugu.blocks.world;

import dev.fugu.blocks.codec.ChunkPdcCodec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Builds real single-chunk {@code .mca} region files for reader/pulse tests: Anvil sector
 * header, zlib (or gzip) chunk payload, structurally valid chunk NBT with one
 * {@code block_states} section (palette + 4-bit packed data, signed BYTE {@code Y}) and the
 * chunk-PDC mirror ({@code chunk_gen} LONG + {@code chunk_palette_v1} STRING index, optionally
 * part payload) inside a {@code PublicBukkitValues} compound — exactly what
 * {@link RegionMcaFileReader} structurally reads back.
 */
public final class McaTestFixtures {
    private McaTestFixtures() {}

    public static final String WORLD_KEY = "minecraft:overworld";

    /** Writes a one-chunk region file holding {@code blockData} at {@code cell} (zlib chunk). */
    public static Path writeRegionChunk(
            Path worldFolder, WorldCell cell, String blockData, long mirrorGen, String intentId)
            throws IOException {
        return writeRegionChunk(worldFolder, cell, blockData, mirrorGen, intentId, null, false);
    }

    /**
     * @param pdcPayload null/empty for the empty-canonical chunk PDC; otherwise a non-empty
     *                   payload encoded as a one-cell chunk PDC with split parts
     * @param gzip       true for compression type 1 (gzip), false for type 2 (zlib)
     */
    public static Path writeRegionChunk(
            Path worldFolder, WorldCell cell, String blockData, long mirrorGen, String intentId,
            byte[] pdcPayload, boolean gzip) throws IOException {
        byte[] nbt = chunkNbt(cell, blockData, mirrorGen, intentId, pdcPayload);
        byte[] compressed = compress(nbt, gzip);
        int compressionType = gzip ? 1 : 2;
        int sectorBytes = 5 + compressed.length;
        int sectorCount = (sectorBytes + 4095) / 4096;
        byte[] region = new byte[8192 + sectorCount * 4096];
        int index = Math.floorMod(cell.chunkX(), 32) + 32 * Math.floorMod(cell.chunkZ(), 32);
        int headerOffset = index * 4;
        region[headerOffset] = (byte) ((2 >>> 16) & 0xFF);
        region[headerOffset + 1] = (byte) ((2 >>> 8) & 0xFF);
        region[headerOffset + 2] = (byte) (2 & 0xFF);
        region[headerOffset + 3] = (byte) sectorCount;
        int pos = 8192;
        int length = 1 + compressed.length;
        region[pos++] = (byte) ((length >>> 24) & 0xFF);
        region[pos++] = (byte) ((length >>> 16) & 0xFF);
        region[pos++] = (byte) ((length >>> 8) & 0xFF);
        region[pos++] = (byte) (length & 0xFF);
        region[pos++] = (byte) compressionType;
        System.arraycopy(compressed, 0, region, pos, compressed.length);

        Path regionDir = worldFolder.resolve("region");
        Files.createDirectories(regionDir);
        Path file = RegionMcaFileReader.regionFile(worldFolder, cell.chunkX(), cell.chunkZ());
        Files.write(file, region);
        return file;
    }

    private static byte[] compress(byte[] data, boolean gzip) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        OutputStream compressor = gzip ? new GZIPOutputStream(out) : new DeflaterOutputStream(out);
        compressor.write(data);
        compressor.close();
        return out.toByteArray();
    }

    /**
     * Writes a region chunk at {@code cell} whose chunk-PDC index names a DIFFERENT
     * chunk ({@code pdcChunkX/pdcChunkZ}) than the sector/xPos/zPos cell (S2R3-1 P2-5):
     * the payload otherwise decodes perfectly, so only coordinate verification of the
     * PDC index can (and must) reject it.
     */
    public static Path writeRegionChunkWithPdcChunkCoords(
            Path worldFolder, WorldCell cell, String blockData, long mirrorGen, String intentId,
            int pdcChunkX, int pdcChunkZ) throws IOException {
        byte[] nbt = chunkNbt(cell, blockData, mirrorGen, intentId, null, pdcChunkX, pdcChunkZ);
        byte[] compressed = compress(nbt, false);
        int sectorBytes = 5 + compressed.length;
        int sectorCount = (sectorBytes + 4095) / 4096;
        byte[] region = new byte[8192 + sectorCount * 4096];
        int index = Math.floorMod(cell.chunkX(), 32) + 32 * Math.floorMod(cell.chunkZ(), 32);
        int headerOffset = index * 4;
        region[headerOffset] = (byte) ((2 >>> 16) & 0xFF);
        region[headerOffset + 1] = (byte) ((2 >>> 8) & 0xFF);
        region[headerOffset + 2] = (byte) (2 & 0xFF);
        region[headerOffset + 3] = (byte) sectorCount;
        int pos = 8192;
        int length = 1 + compressed.length;
        region[pos++] = (byte) ((length >>> 24) & 0xFF);
        region[pos++] = (byte) ((length >>> 16) & 0xFF);
        region[pos++] = (byte) ((length >>> 8) & 0xFF);
        region[pos++] = (byte) (length & 0xFF);
        region[pos++] = (byte) 2;
        System.arraycopy(compressed, 0, region, pos, compressed.length);
        Path regionDir = worldFolder.resolve("region");
        Files.createDirectories(regionDir);
        Path file = RegionMcaFileReader.regionFile(worldFolder, cell.chunkX(), cell.chunkZ());
        Files.write(file, region);
        return file;
    }

    /** Chunk NBT: xPos/zPos + one section at the cell's section Y + PublicBukkitValues PDC. */
    public static byte[] chunkNbt(
            WorldCell cell, String blockData, long mirrorGen, String intentId, byte[] pdcPayload)
            throws IOException {
        return chunkNbt(cell, blockData, mirrorGen, intentId, pdcPayload,
                cell.chunkX(), cell.chunkZ());
    }

    private static byte[] chunkNbt(
            WorldCell cell, String blockData, long mirrorGen, String intentId, byte[] pdcPayload,
            int pdcChunkX, int pdcChunkZ)
            throws IOException {
        ParsedBlock parsed = parseBlock(blockData);
        ChunkPdcCodec.EncodedChunkPdc pdc;
        if (pdcPayload == null || pdcPayload.length == 0) {
            pdc = ChunkPdcCodec.encodeEmpty(
                    cell.worldUuid(), WORLD_KEY, pdcChunkX, pdcChunkZ, mirrorGen, 1L, intentId);
        } else {
            pdc = ChunkPdcCodec.encode(
                    cell.worldUuid(), WORLD_KEY, pdcChunkX, pdcChunkZ, mirrorGen, 1L, intentId,
                    null, null, 1, pdcPayload);
        }

        List<byte[]> paletteEntries = new ArrayList<>();
        paletteEntries.add(paletteEntry("minecraft:air", Map.of()));
        int targetPaletteIndex;
        long[] packedData = null;
        if ("minecraft:air".equals(parsed.name()) && parsed.properties().isEmpty()) {
            paletteEntries = List.of(paletteEntry("minecraft:air", Map.of()));
            targetPaletteIndex = 0;
        } else {
            paletteEntries.add(paletteEntry(parsed.name(), parsed.properties()));
            targetPaletteIndex = 1;
            packedData = packSingleCell(cell, targetPaletteIndex);
        }

        byte[] blockStates = tagCompound("block_states",
                tagList("palette", 10, paletteEntries),
                packedData == null ? new byte[0] : tagLongArray("data", packedData));
        byte[] section = compoundPayload(
                tagByte("Y", (byte) McaSectionVerifier.sectionYForBlockY(cell.y())),
                blockStates);

        List<byte[]> pdcEntries = new ArrayList<>();
        pdcEntries.add(tagLong(ChunkPdcCodec.KEY_CHUNK_GEN, mirrorGen));
        pdcEntries.add(tagString(ChunkPdcCodec.KEY_PALETTE_V1, pdc.indexJson()));
        for (int i = 0; i < pdc.parts().size(); i++) {
            pdcEntries.add(tagByteArray(ChunkPdcCodec.partKey(i), pdc.parts().get(i)));
        }

        byte[] root = tagCompound("",
                tagInt("xPos", cell.chunkX()),
                tagInt("zPos", cell.chunkZ()),
                tagList("sections", 10, List.of(section)),
                tagCompound("PublicBukkitValues", pdcEntries.toArray(new byte[0][])));
        return root;
    }

    private static long[] packSingleCell(WorldCell cell, int paletteIndex) {
        int bits = 4;
        int entriesPerLong = 64 / bits;
        long[] data = new long[(4096 + entriesPerLong - 1) / entriesPerLong];
        int localIndex = (cell.localY() << 8) + (cell.localZ() << 4) + cell.localX();
        int longIndex = localIndex / entriesPerLong;
        int shift = (localIndex % entriesPerLong) * bits;
        data[longIndex] = ((long) paletteIndex) << shift;
        return data;
    }

    private record ParsedBlock(String name, Map<String, String> properties) {}

    private static ParsedBlock parseBlock(String blockData) {
        int open = blockData.indexOf('[');
        if (open < 0) {
            return new ParsedBlock(blockData, Map.of());
        }
        String name = blockData.substring(0, open);
        String inside = blockData.substring(open + 1, blockData.length() - 1);
        Map<String, String> props = new LinkedHashMap<>();
        if (!inside.isBlank()) {
            for (String pair : inside.split(",")) {
                int eq = pair.indexOf('=');
                props.put(pair.substring(0, eq), pair.substring(eq + 1));
            }
        }
        return new ParsedBlock(name, props);
    }

    private static byte[] paletteEntry(String name, Map<String, String> properties) throws IOException {
        List<byte[]> entries = new ArrayList<>();
        entries.add(tagString("Name", name));
        if (!properties.isEmpty()) {
            List<byte[]> props = new ArrayList<>();
            for (Map.Entry<String, String> prop : properties.entrySet()) {
                props.add(tagString(prop.getKey(), prop.getValue()));
            }
            entries.add(tagCompound("Properties", props.toArray(new byte[0][])));
        }
        return compoundPayload(entries.toArray(new byte[0][]));
    }

    // ------------------------------------------------------------ NBT writers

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

    private static byte[] tagLong(String name, long value) throws IOException {
        return nbt(out -> {
            out.writeByte(4);
            out.writeUTF(name);
            out.writeLong(value);
        });
    }

    private static byte[] tagString(String name, String value) throws IOException {
        return nbt(out -> {
            out.writeByte(8);
            out.writeUTF(name);
            out.writeUTF(value);
        });
    }

    private static byte[] tagByteArray(String name, byte[] value) throws IOException {
        return nbt(out -> {
            out.writeByte(7);
            out.writeUTF(name);
            out.writeInt(value.length);
            out.write(value);
        });
    }

    private static byte[] tagLongArray(String name, long[] value) throws IOException {
        return nbt(out -> {
            out.writeByte(12);
            out.writeUTF(name);
            out.writeInt(value.length);
            for (long element : value) {
                out.writeLong(element);
            }
        });
    }

    private static byte[] tagList(String name, int elementType, List<byte[]> elements)
            throws IOException {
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

    /** Compound payload bytes (entries + END terminator) without a type/name prefix. */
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
