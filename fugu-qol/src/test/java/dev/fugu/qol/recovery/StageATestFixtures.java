package dev.fugu.qol.recovery;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

/**
 * Minimal raw-NBT / region / player-dat writers for Stage A tests. These deliberately avoid the
 * package-private production {@code PureJavaNbt} (a different package cannot see it) and write
 * plain NBT bytes that {@code RegionBlockVerifier} / {@code PlayerDatVerifier} then decode.
 */
final class StageATestFixtures {

    static final int TAG_BYTE = 1;
    static final int TAG_INT = 3;
    static final int TAG_LONG = 4;
    static final int TAG_FLOAT = 5;
    static final int TAG_STRING = 8;
    static final int TAG_LIST = 9;
    static final int TAG_COMPOUND = 10;
    static final int TAG_INT_ARRAY = 11;
    static final int TAG_LONG_ARRAY = 12;

    record Palette(String name, Map<String, String> properties) {
        Palette(String name) {
            this(name, Map.of());
        }
    }

    record EntitySpec(UUID uuid, String id, boolean invisible, Map<String, Object> bukkitValues) {}

    record ItemSpec(int slot, String id, int count) {}

    private StageATestFixtures() {}

    // ---- payload builders ----

    static byte[] payloadByte(byte value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(value);
        return out.toByteArray();
    }

    static byte[] payloadInt(int value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeInt(value);
        }
        return out.toByteArray();
    }

    static byte[] payloadLong(long value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeLong(value);
        }
        return out.toByteArray();
    }

    static byte[] payloadFloat(float value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeFloat(value);
        }
        return out.toByteArray();
    }

    static byte[] payloadString(String value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeUTF(value);
        }
        return out.toByteArray();
    }

    static byte[] payloadIntArray(int[] values) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeInt(values.length);
            for (int value : values) {
                dos.writeInt(value);
            }
        }
        return out.toByteArray();
    }

    static byte[] payloadLongArray(long[] values) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeInt(values.length);
            for (long value : values) {
                dos.writeLong(value);
            }
        }
        return out.toByteArray();
    }

    static byte[] named(int type, String name, byte[] payload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeByte(type);
            dos.writeUTF(name);
            dos.write(payload);
        }
        return out.toByteArray();
    }

    static byte[] namedByte(String name, byte value) throws IOException {
        return named(TAG_BYTE, name, payloadByte(value));
    }

    static byte[] namedInt(String name, int value) throws IOException {
        return named(TAG_INT, name, payloadInt(value));
    }

    static byte[] namedLong(String name, long value) throws IOException {
        return named(TAG_LONG, name, payloadLong(value));
    }

    static byte[] namedFloat(String name, float value) throws IOException {
        return named(TAG_FLOAT, name, payloadFloat(value));
    }

    static byte[] namedString(String name, String value) throws IOException {
        return named(TAG_STRING, name, payloadString(value));
    }

    static byte[] namedIntArray(String name, int[] value) throws IOException {
        return named(TAG_INT_ARRAY, name, payloadIntArray(value));
    }

    static byte[] namedLongArray(String name, long[] value) throws IOException {
        return named(TAG_LONG_ARRAY, name, payloadLongArray(value));
    }

    /** Compound payload from already-named child byte chunks (type+name+payload each). */
    static byte[] compoundPayload(List<byte[]> namedChildren) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] child : namedChildren) {
            out.write(child);
        }
        out.write(0);
        return out.toByteArray();
    }

    static byte[] namedCompound(String name, List<byte[]> namedChildren) throws IOException {
        return named(TAG_COMPOUND, name, compoundPayload(namedChildren));
    }

    static byte[] listPayload(int elementType, List<byte[]> elementPayloads) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream dos = new DataOutputStream(out)) {
            dos.writeByte(elementType);
            dos.writeInt(elementPayloads.size());
            for (byte[] payload : elementPayloads) {
                dos.write(payload);
            }
        }
        return out.toByteArray();
    }

    static byte[] namedList(String name, int elementType, List<byte[]> elementPayloads) throws IOException {
        return named(TAG_LIST, name, listPayload(elementType, elementPayloads));
    }

    static byte[] rootCompound(List<byte[]> namedChildren) throws IOException {
        // Root is a named compound with an empty name.
        return namedCompound("", namedChildren);
    }

    static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(raw);
        }
        return out.toByteArray();
    }

    // ---- region chunk ----

    static long[] packIndices4(int targetIndex, int targetPaletteIndex) {
        int[] indices = new int[4096];
        if (targetIndex >= 0) {
            indices[targetIndex] = targetPaletteIndex;
        }
        int perLong = 16;
        long[] data = new long[256];
        for (int i = 0; i < indices.length; i++) {
            data[i / perLong] |= (long) (indices[i] & 0xF) << ((i % perLong) * 4);
        }
        return data;
    }

    static int blockIndex(int localX, int localY, int localZ) {
        return (localY * 16 + localZ) * 16 + localX;
    }

    static byte[] regionChunkNbt(
            int cx,
            int cz,
            String status,
            int sectionY,
            List<Palette> palette,
            int targetIndex,
            int targetPaletteIndex,
            Map<String, Object> chunkPdcOrNull)
            throws IOException {
        List<byte[]> palettePayloads = new ArrayList<>();
        for (Palette entry : palette) {
            List<byte[]> children = new ArrayList<>();
            children.add(namedString("Name", entry.name()));
            if (!entry.properties().isEmpty()) {
                List<byte[]> props = new ArrayList<>();
                entry.properties().forEach((k, v) -> {
                    try {
                        props.add(namedString(k, v));
                    } catch (IOException ex) {
                        throw new IllegalStateException(ex);
                    }
                });
                children.add(namedCompound("Properties", props));
            }
            palettePayloads.add(compoundPayload(children));
        }
        List<byte[]> blockStatesChildren = new ArrayList<>();
        blockStatesChildren.add(namedList("palette", TAG_COMPOUND, palettePayloads));
        if (palette.size() > 1) {
            blockStatesChildren.add(namedLongArray("data", packIndices4(targetIndex, targetPaletteIndex)));
        }
        byte[] section = compoundPayload(List.of(namedByte("Y", (byte) sectionY), namedCompound("block_states", blockStatesChildren)));
        List<byte[]> root = new ArrayList<>();
        root.add(namedInt("xPos", cx));
        root.add(namedInt("zPos", cz));
        root.add(namedString("Status", status));
        root.add(namedList("sections", TAG_COMPOUND, List.of(section)));
        if (chunkPdcOrNull != null) {
            List<byte[]> values = new ArrayList<>();
            for (Map.Entry<String, Object> entry : chunkPdcOrNull.entrySet()) {
                if (entry.getValue() instanceof String s) {
                    values.add(namedString(entry.getKey(), s));
                } else if (entry.getValue() instanceof Integer i) {
                    values.add(namedInt(entry.getKey(), i));
                }
            }
            root.add(namedCompound("ChunkBukkitValues", values));
        }
        return rootCompound(root);
    }

    static Path writeRegionFile(Path dir, int cx, int cz, byte[] nbtRaw) throws IOException {
        Files.createDirectories(dir);
        int rx = Math.floorDiv(cx, 32);
        int rz = Math.floorDiv(cz, 32);
        Path file = dir.resolve("r." + rx + "." + rz + ".mca");
        byte[] payload = gzip(nbtRaw);
        int sectors = Math.max(1, (5 + payload.length + 4095) / 4096);
        byte[] fileBytes = new byte[(2 + sectors) * 4096];
        int index = (cx & 31) + (cz & 31) * 32;
        fileBytes[index * 4] = (byte) ((2 >> 16) & 0xFF);
        fileBytes[index * 4 + 1] = (byte) ((2 >> 8) & 0xFF);
        fileBytes[index * 4 + 2] = (byte) (2 & 0xFF);
        fileBytes[index * 4 + 3] = (byte) sectors;
        int start = 8192;
        int length = payload.length + 1;
        fileBytes[start] = (byte) ((length >> 24) & 0xFF);
        fileBytes[start + 1] = (byte) ((length >> 16) & 0xFF);
        fileBytes[start + 2] = (byte) ((length >> 8) & 0xFF);
        fileBytes[start + 3] = (byte) (length & 0xFF);
        fileBytes[start + 4] = (byte) 1; // GZIP
        System.arraycopy(payload, 0, fileBytes, start + 5, payload.length);
        Files.write(file, fileBytes);
        return file;
    }

    // ---- entities chunk ----

    static byte[] entitiesChunkNbt(int cx, int cz, List<EntitySpec> entities) throws IOException {
        List<byte[]> entityPayloads = new ArrayList<>();
        for (EntitySpec spec : entities) {
            UUID uuid = spec.uuid();
            int[] uuidInts = new int[] {
                (int) (uuid.getMostSignificantBits() >> 32),
                (int) uuid.getMostSignificantBits(),
                (int) (uuid.getLeastSignificantBits() >> 32),
                (int) uuid.getLeastSignificantBits()
            };
            List<byte[]> children = new ArrayList<>();
            children.add(namedIntArray("UUID", uuidInts));
            children.add(namedString("id", spec.id()));
            if (spec.invisible()) {
                children.add(namedByte("Invisible", (byte) 1));
            }
            if (spec.bukkitValues() != null && !spec.bukkitValues().isEmpty()) {
                List<byte[]> values = new ArrayList<>();
                for (Map.Entry<String, Object> entry : spec.bukkitValues().entrySet()) {
                    if (entry.getValue() instanceof String s) {
                        values.add(namedString(entry.getKey(), s));
                    } else if (entry.getValue() instanceof Byte b) {
                        values.add(namedByte(entry.getKey(), b));
                    } else if (entry.getValue() instanceof Long l) {
                        values.add(namedLong(entry.getKey(), l));
                    }
                }
                children.add(namedCompound("BukkitValues", values));
            }
            entityPayloads.add(compoundPayload(children));
        }
        return rootCompound(List.of(
                namedInt("DataVersion", 4440),
                namedIntArray("Position", new int[] {cx, cz}),
                namedList("Entities", TAG_COMPOUND, entityPayloads)));
    }

    static Path writeEntitiesFile(Path dir, int cx, int cz, byte[] nbtRaw) throws IOException {
        Files.createDirectories(dir);
        int rx = Math.floorDiv(cx, 32);
        int rz = Math.floorDiv(cz, 32);
        Path file = dir.resolve("r." + rx + "." + rz + ".mca");
        byte[] payload = gzip(nbtRaw);
        int sectors = Math.max(1, (5 + payload.length + 4095) / 4096);
        byte[] fileBytes = new byte[(2 + sectors) * 4096];
        int index = (cx & 31) + (cz & 31) * 32;
        fileBytes[index * 4 + 2] = (byte) 2;
        fileBytes[index * 4 + 3] = (byte) sectors;
        int start = 8192;
        int length = payload.length + 1;
        fileBytes[start] = (byte) ((length >> 24) & 0xFF);
        fileBytes[start + 1] = (byte) ((length >> 16) & 0xFF);
        fileBytes[start + 2] = (byte) ((length >> 8) & 0xFF);
        fileBytes[start + 3] = (byte) (length & 0xFF);
        fileBytes[start + 4] = (byte) 1;
        System.arraycopy(payload, 0, fileBytes, start + 5, payload.length);
        Files.write(file, fileBytes);
        return file;
    }

    // ---- player .dat ----

    static byte[] playerDatBytes(List<ItemSpec> items, String stampOpIdOrNull, Long stampGenOrNull) throws IOException {
        List<byte[]> itemPayloads = new ArrayList<>();
        for (ItemSpec item : items) {
            itemPayloads.add(compoundPayload(List.of(
                    namedByte("Slot", (byte) item.slot()),
                    namedString("id", item.id()),
                    namedInt("count", item.count()))));
        }
        List<byte[]> root = new ArrayList<>();
        root.add(namedInt("DataVersion", 4440));
        root.add(namedInt("XpLevel", 3));
        root.add(namedFloat("XpP", 0.5f));
        root.add(namedList("Inventory", TAG_COMPOUND, itemPayloads));
        if (stampOpIdOrNull != null && stampGenOrNull != null) {
            root.add(namedCompound("BukkitValues", List.of(
                    namedString("fuguqol:last_qol_op_id", stampOpIdOrNull),
                    namedLong("fuguqol:last_qol_op_gen", stampGenOrNull.longValue()))));
        }
        return gzip(rootCompound(root));
    }

    static Path writePlayerDat(Path worldFolder, UUID playerUuid, byte[] gzipBytes) throws IOException {
        Path dir = worldFolder.resolve("players").resolve("data");
        Files.createDirectories(dir);
        Path dat = dir.resolve(playerUuid + ".dat");
        Files.write(dat, gzipBytes);
        return dat;
    }
}
