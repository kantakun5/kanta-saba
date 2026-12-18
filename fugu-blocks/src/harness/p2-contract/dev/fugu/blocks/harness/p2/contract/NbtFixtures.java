package dev.fugu.blocks.harness.p2.contract;

import dev.fugu.blocks.codec.ChunkPdcCodec;
import dev.fugu.blocks.plugin.PlayerDatFileProbe;
import dev.fugu.blocks.world.RegionMcaFileReader;
import dev.fugu.blocks.world.WorldCell;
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
 * Real-file fixtures built inside the verifier (never touching live worlds):
 * GZIP/NBT {@code .dat} shapes for {@link PlayerDatFileProbe} and Anvil
 * {@code .mca} region chunks for {@link RegionMcaFileReader}. Generation logic
 * mirrors the existing test fixtures (PlayerDatFileProbeTest / McaTestFixtures).
 */
final class NbtFixtures {
    private NbtFixtures() {}

    // ------------------------------------------------------------ .dat builder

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

    static byte[] tagString(String name, String value) throws IOException {
        return nbt(out -> {
            out.writeByte(8);
            out.writeUTF(name);
            out.writeUTF(value);
        });
    }

    static byte[] tagCompound(String name, byte[]... entries) throws IOException {
        return nbt(out -> {
            out.writeByte(10);
            out.writeUTF(name);
            for (byte[] entry : entries) {
                out.write(entry);
            }
            out.writeByte(0);
        });
    }

    static byte[] rootCompound(byte[]... entries) throws IOException {
        return tagCompound("", entries);
    }

    /** Writes one GZIP-compressed .dat at the modern players/data layout under levelRoot. */
    static Path writeDat(Path levelRoot, String uuid, byte[] decompressed) throws IOException {
        Path file = levelRoot.resolve("players").resolve("data").resolve(uuid + ".dat");
        Files.createDirectories(file.getParent());
        try (OutputStream gz = new GZIPOutputStream(Files.newOutputStream(file))) {
            gz.write(decompressed);
        }
        return file;
    }

    /**
     * Builds a .dat after-image. Owner UUID root tag, PDC marker compound
     * (asset_gen_v1 / save_barrier_nonce / settled_place_receipts) and an
     * inventory-after token, exactly the structural shape PlayerDatFileProbe reads.
     */
    static byte[] datAfterImage(
            String ownerUuid, String assetGenMarker, String saveNonceValue,
            String placeReceiptKey, String inventoryAfterToken, String joinedReceiptsOrNull)
            throws IOException {
        String receipts = joinedReceiptsOrNull != null ? joinedReceiptsOrNull : placeReceiptKey;
        return rootCompound(
                tagString("UUID", ownerUuid),
                tagString("VanillaText", "vanilla-save-bytes"),
                tagCompound("PublicBukkitValues",
                        tagString("fugu_blocks:asset_gen_v1", assetGenMarker),
                        tagString("fugu_blocks:save_barrier_nonce", saveNonceValue),
                        tagString("fugu_blocks:settled_place_receipts", receipts)),
                tagString("InventoryAfter", inventoryAfterToken));
    }

    /** Same after-image with a caller-chosen vanilla text (whole-file SHA changes on vanilla saves). */
    static byte[] datAfterImageV2(
            String ownerUuid, String assetGenMarker, String saveNonceValue,
            String placeReceiptKey, String inventoryAfterToken, String joinedReceiptsOrNull,
            String vanillaText) throws IOException {
        String receipts = joinedReceiptsOrNull != null ? joinedReceiptsOrNull : placeReceiptKey;
        return rootCompound(
                tagString("UUID", ownerUuid),
                tagString("VanillaText", vanillaText),
                tagCompound("PublicBukkitValues",
                        tagString("fugu_blocks:asset_gen_v1", assetGenMarker),
                        tagString("fugu_blocks:save_barrier_nonce", saveNonceValue),
                        tagString("fugu_blocks:settled_place_receipts", receipts)),
                tagString("InventoryAfter", inventoryAfterToken));
    }

    /** Clean .dat (owner matched, no custom markers). */
    static byte[] datClean(String ownerUuid) throws IOException {
        return rootCompound(
                tagString("UUID", ownerUuid),
                tagString("VanillaText", "vanilla-only-save"));
    }

    static PlayerDatFileProbe.Probe probeDat(Path levelRoot, String uuid) {
        return new PlayerDatFileProbe().probe(levelRoot, uuid);
    }

    // ------------------------------------------------------------ .mca builder

    /** Writes a one-chunk region file holding blockData at cell (zlib), empty-canonical PDC. */
    static Path writeRegionChunk(
            Path worldFolder, WorldCell cell, String blockData, long mirrorGen, String intentId)
            throws IOException {
        byte[] nbtBytes = chunkNbt(cell, blockData, mirrorGen, intentId);
        ByteArrayOutputStream compressedOut = new ByteArrayOutputStream();
        try (OutputStream deflater = new DeflaterOutputStream(compressedOut)) {
            deflater.write(nbtBytes);
        }
        byte[] compressed = compressedOut.toByteArray();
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
        region[pos++] = (byte) 2; // zlib
        System.arraycopy(compressed, 0, region, pos, compressed.length);
        Files.createDirectories(worldFolder.resolve("region"));
        Path file = RegionMcaFileReader.regionFile(worldFolder, cell.chunkX(), cell.chunkZ());
        Files.write(file, region);
        return file;
    }

    static byte[] chunkNbt(WorldCell cell, String blockData, long mirrorGen, String intentId)
            throws IOException {
        ChunkPdcCodec.EncodedChunkPdc pdc = ChunkPdcCodec.encodeEmpty(
                cell.worldUuid(), DbFixtures.WORLD_KEY, cell.chunkX(), cell.chunkZ(),
                mirrorGen, 1L, intentId);
        ParsedBlock parsed = parseBlock(blockData);
        List<byte[]> paletteEntries = new ArrayList<>();
        paletteEntries.add(paletteEntry("minecraft:air", Map.of()));
        long[] packedData = null;
        if (!("minecraft:air".equals(parsed.name()) && parsed.properties().isEmpty())) {
            paletteEntries.add(paletteEntry(parsed.name(), parsed.properties()));
            packedData = packSingleCell(cell, 1);
        }
        byte[] blockStates = tagCompound("block_states",
                tagList("palette", 10, paletteEntries),
                packedData == null ? new byte[0] : tagLongArray("data", packedData));
        byte[] section = compoundPayload(
                tagByte("Y", (byte) cell.sectionY()),
                blockStates);
        List<byte[]> pdcEntries = new ArrayList<>();
        pdcEntries.add(tagLong(ChunkPdcCodec.KEY_CHUNK_GEN, mirrorGen));
        pdcEntries.add(tagString(ChunkPdcCodec.KEY_PALETTE_V1, pdc.indexJson()));
        for (int i = 0; i < pdc.parts().size(); i++) {
            pdcEntries.add(tagByteArray(ChunkPdcCodec.partKey(i), pdc.parts().get(i)));
        }
        return tagCompound("",
                tagInt("xPos", cell.chunkX()),
                tagInt("zPos", cell.chunkZ()),
                tagList("sections", 10, List.of(section)),
                tagCompound("PublicBukkitValues", pdcEntries.toArray(new byte[0][])));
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

    static byte[] tagByte(String name, byte value) throws IOException {
        return nbt(out -> {
            out.writeByte(1);
            out.writeUTF(name);
            out.writeByte(value);
        });
    }

    static byte[] tagInt(String name, int value) throws IOException {
        return nbt(out -> {
            out.writeByte(3);
            out.writeUTF(name);
            out.writeInt(value);
        });
    }

    static byte[] tagLong(String name, long value) throws IOException {
        return nbt(out -> {
            out.writeByte(4);
            out.writeUTF(name);
            out.writeLong(value);
        });
    }

    static byte[] tagByteArray(String name, byte[] value) throws IOException {
        return nbt(out -> {
            out.writeByte(7);
            out.writeUTF(name);
            out.writeInt(value.length);
            out.write(value);
        });
    }

    static byte[] tagLongArray(String name, long[] value) throws IOException {
        return nbt(out -> {
            out.writeByte(12);
            out.writeUTF(name);
            out.writeInt(value.length);
            for (long element : value) {
                out.writeLong(element);
            }
        });
    }

    static byte[] tagList(String name, int elementType, List<byte[]> elements) throws IOException {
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

    static byte[] compoundPayload(byte[]... entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        for (byte[] entry : entries) {
            baos.write(entry);
        }
        baos.write(0);
        return baos.toByteArray();
    }
}
