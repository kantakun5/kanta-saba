package dev.fugu.qol;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Stage A static (fully stopped-disk) region/entity reader — pure Java, never called while the
 * server is running (plan §4.1 (2.4)). {@code region/*.mca} chunks are verified by
 * {@code xPos}/{@code zPos} + {@code Status=minecraft:full} + omitted-section-vs-corrupt rules and
 * {@code ChunkBukkitValues}; {@code entities/*.mca} chunks by {@code DataVersion} +
 * {@code Position(TAG_Int_Array[2])} + {@code Entities}. Compression types 1=GZIP, 2=ZLIB,
 * 3=UNCOMPRESSED, 4=LZ4 (Mojang {@code LZ4Block} framing) and bit7 external {@code .mcc} are
 * supported. Anything unreadable is reported as {@link Verdict#CORRUPT}, never guessed.
 */
public final class RegionBlockVerifier {

    public enum Verdict {
        VERIFIED,
        OMITTED_ALL_AIR,
        NOT_GENERATED,
        CORRUPT
    }

    public record PaletteEntry(String name, String blockData) {}

    public record Section(int sectionY, boolean omittedAllAir, List<PaletteEntry> palette, long[] data, int bitsPerEntry) {}

    public record RegionChunk(
            Verdict verdict,
            String reason,
            int chunkX,
            int chunkZ,
            String status,
            Map<String, String> chunkBukkitValues,
            Set<String> chunkBukkitValueKeys,
            boolean chunkBukkitValuesPresent,
            List<Section> sections) {
        public RegionChunk {
            chunkBukkitValues = chunkBukkitValues == null ? Map.of() : Map.copyOf(chunkBukkitValues);
            chunkBukkitValueKeys = chunkBukkitValueKeys == null ? Set.of() : Set.copyOf(chunkBukkitValueKeys);
            sections = sections == null ? List.of() : List.copyOf(sections);
        }

        public static RegionChunk failed(Verdict verdict, String reason, int cx, int cz) {
            return new RegionChunk(verdict, reason, cx, cz, null, Map.of(), Set.of(), false, List.of());
        }

        /** True when neither ownership trace is readable-present in {@code ChunkBukkitValues}. */
        public boolean hasLoaderTraces() {
            return chunkBukkitValueKeys.contains("fuguqol:loader_id") || chunkBukkitValueKeys.contains("fuguqol:loader_pos");
        }

        public BlockQuery blockAt(int x, int y, int z, Integer worldMinY, Integer worldMaxY) {
            if (verdict != Verdict.VERIFIED) {
                return new BlockQuery(verdict, reason, null);
            }
            if (Math.floorDiv(x, 16) != chunkX || Math.floorDiv(z, 16) != chunkZ) {
                return new BlockQuery(Verdict.CORRUPT, "block coordinates do not belong to this chunk", null);
            }
            if (worldMinY == null || worldMaxY == null || worldMaxY <= worldMinY) {
                return new BlockQuery(Verdict.CORRUPT, "world Y range missing or invalid", null);
            }
            if (y < worldMinY || y > worldMaxY - 1) {
                return new BlockQuery(Verdict.CORRUPT, "block Y outside recorded world range", null);
            }
            int sectionY = Math.floorDiv(y, 16);
            for (Section section : sections) {
                if (section.sectionY() == sectionY) {
                    if (section.omittedAllAir()) {
                        return new BlockQuery(Verdict.OMITTED_ALL_AIR, "section omitted (all air)", "minecraft:air");
                    }
                    int localY = Math.floorMod(y, 16);
                    int localZ = Math.floorMod(z, 16);
                    int localX = Math.floorMod(x, 16);
                    int index = (localY * 16 + localZ) * 16 + localX;
                    int paletteIndex = decodeIndex(section, index);
                    if (paletteIndex < 0 || paletteIndex >= section.palette().size()) {
                        return new BlockQuery(Verdict.CORRUPT, "palette index out of range", null);
                    }
                    PaletteEntry entry = section.palette().get(paletteIndex);
                    boolean allAir = "minecraft:air".equals(entry.name());
                    return new BlockQuery(allAir ? Verdict.OMITTED_ALL_AIR : Verdict.VERIFIED, allAir ? "all air" : "ok", entry.blockData());
                }
            }
            return new BlockQuery(Verdict.OMITTED_ALL_AIR, "section absent (all air)", "minecraft:air");
        }

        private static int decodeIndex(Section section, int index) {
            if (section.data() == null || section.data().length == 0) {
                return section.palette().size() == 1 ? 0 : -1;
            }
            int bits = section.bitsPerEntry();
            if (bits <= 0 || bits >= 64) {
                return -1;
            }
            // 64-bit non-cross-boundary packing: entries never straddle two longs.
            int perLong = 64 / bits;
            if (perLong <= 0) {
                return -1;
            }
            int longIndex = index / perLong;
            int offset = (index % perLong) * bits;
            if (longIndex < 0 || longIndex >= section.data().length || offset < 0 || offset >= 64) {
                return -1;
            }
            long mask = (1L << bits) - 1L;
            long value = (section.data()[longIndex] >>> offset) & mask;
            return value > Integer.MAX_VALUE ? -1 : (int) value;
        }
    }

    public record BlockQuery(Verdict verdict, String reason, String blockData) {}

    public record EntityEntry(String uuid, String id, boolean invisible, boolean hasItem, Map<String, String> bukkitValues,
            Set<String> bukkitValueKeys) {
        public EntityEntry {
            bukkitValues = bukkitValues == null ? Map.of() : Map.copyOf(bukkitValues);
            bukkitValueKeys = bukkitValueKeys == null ? Set.of() : Set.copyOf(bukkitValueKeys);
        }
    }

    public record EntityChunk(Verdict verdict, String reason, int chunkX, int chunkZ, int dataVersion, List<EntityEntry> entities) {
        public EntityChunk {
            entities = entities == null ? List.of() : List.copyOf(entities);
        }

        public static EntityChunk failed(Verdict verdict, String reason, int cx, int cz) {
            return new EntityChunk(verdict, reason, cx, cz, -1, List.of());
        }
    }

    public record BagsVerification(
            boolean ok, String reason, String bagInstanceUuid, Map<String, Long> materialTotals, long matchedCount) {
        public BagsVerification {
            materialTotals = materialTotals == null ? Map.of() : Map.copyOf(materialTotals);
        }

        static BagsVerification failed(String reason, String bagUuid) {
            return new BagsVerification(false, reason, bagUuid, Map.of(), 0L);
        }
    }

    private RegionBlockVerifier() {}

    // ---- region chunk ----

    public static RegionChunk loadRegionChunk(Path mcaFile, int chunkX, int chunkZ) {
        PureJavaNbt.Tag root;
        try {
            root = readChunkRoot(mcaFile, chunkX, chunkZ);
        } catch (NotGeneratedException ex) {
            return RegionChunk.failed(Verdict.NOT_GENERATED, ex.getMessage(), chunkX, chunkZ);
        } catch (IOException | RuntimeException ex) {
            return RegionChunk.failed(Verdict.CORRUPT, "region decode failed: " + ex.getMessage(), chunkX, chunkZ);
        }
        if (root == null) {
            return RegionChunk.failed(Verdict.NOT_GENERATED, "chunk location is zero", chunkX, chunkZ);
        }
        PureJavaNbt.Tag xPos = root.child("xPos");
        PureJavaNbt.Tag zPos = root.child("zPos");
        if (xPos == null || xPos.type() != PureJavaNbt.TAG_INT || zPos == null || zPos.type() != PureJavaNbt.TAG_INT) {
            return RegionChunk.failed(Verdict.CORRUPT, "xPos/zPos missing or not TAG_Int", chunkX, chunkZ);
        }
        if (xPos.intValue(0) != chunkX || zPos.intValue(0) != chunkZ) {
            return RegionChunk.failed(
                    Verdict.CORRUPT,
                    "chunk coordinate mismatch expected [" + chunkX + "," + chunkZ + "] got [" + xPos.intValue(0) + "," + zPos.intValue(0) + "]",
                    chunkX,
                    chunkZ);
        }
        PureJavaNbt.Tag statusTag = root.child("Status");
        if (statusTag == null || statusTag.type() != PureJavaNbt.TAG_STRING) {
            return RegionChunk.failed(Verdict.CORRUPT, "Status missing or not TAG_String", chunkX, chunkZ);
        }
        String status = statusTag.stringValue("");
        if (!"minecraft:full".equals(status) && !"full".equals(status)) {
            return RegionChunk.failed(Verdict.CORRUPT, "Status is not full: " + status, chunkX, chunkZ);
        }
        PureJavaNbt.Tag sectionsTag = root.child("sections");
        if (sectionsTag == null || sectionsTag.type() != PureJavaNbt.TAG_LIST) {
            return RegionChunk.failed(Verdict.CORRUPT, "sections missing or not TAG_List", chunkX, chunkZ);
        }
        List<Section> sections = new ArrayList<>();
        for (PureJavaNbt.Tag sectionTag : sectionsTag.list().elements()) {
            if (!sectionTag.isCompound()) {
                return RegionChunk.failed(Verdict.CORRUPT, "section element is not a compound", chunkX, chunkZ);
            }
            PureJavaNbt.Tag yTag = sectionTag.child("Y");
            if (yTag == null || (yTag.type() != PureJavaNbt.TAG_BYTE && yTag.type() != PureJavaNbt.TAG_INT)) {
                return RegionChunk.failed(Verdict.CORRUPT, "section Y missing or not TAG_Byte/TAG_Int", chunkX, chunkZ);
            }
            int sectionY = yTag.intValue(0);
            PureJavaNbt.Tag blockStates = sectionTag.child("block_states");
            if (blockStates == null) {
                sections.add(new Section(sectionY, true, List.of(), new long[0], 0));
                continue;
            }
            if (!blockStates.isCompound()) {
                return RegionChunk.failed(Verdict.CORRUPT, "block_states is not a compound", chunkX, chunkZ);
            }
            PureJavaNbt.Tag paletteTag = blockStates.child("palette");
            if (paletteTag == null || paletteTag.type() != PureJavaNbt.TAG_LIST || paletteTag.list().elements().isEmpty()) {
                return RegionChunk.failed(Verdict.CORRUPT, "palette missing/empty", chunkX, chunkZ);
            }
            List<PaletteEntry> palette = new ArrayList<>();
            for (PureJavaNbt.Tag paletteElement : paletteTag.list().elements()) {
                if (!paletteElement.isCompound()) {
                    return RegionChunk.failed(Verdict.CORRUPT, "palette element is not a compound", chunkX, chunkZ);
                }
                PureJavaNbt.Tag name = paletteElement.child("Name");
                if (name == null || name.type() != PureJavaNbt.TAG_STRING) {
                    return RegionChunk.failed(Verdict.CORRUPT, "palette Name missing or not TAG_String", chunkX, chunkZ);
                }
                String blockData = name.stringValue("");
                PureJavaNbt.Tag properties = paletteElement.child("Properties");
                if (properties != null) {
                    if (!properties.isCompound()) {
                        return RegionChunk.failed(Verdict.CORRUPT, "palette Properties is not a compound", chunkX, chunkZ);
                    }
                    Map<String, String> sorted = new TreeMap<>();
                    for (PureJavaNbt.Tag prop : properties.compound().values()) {
                        if (prop.type() != PureJavaNbt.TAG_STRING) {
                            return RegionChunk.failed(Verdict.CORRUPT, "palette Properties value is not TAG_String", chunkX, chunkZ);
                        }
                        sorted.put(prop.name(), prop.stringValue(""));
                    }
                    if (!sorted.isEmpty()) {
                        StringBuilder sb = new StringBuilder(blockData).append('[');
                        boolean first = true;
                        for (Map.Entry<String, String> e : sorted.entrySet()) {
                            if (!first) {
                                sb.append(',');
                            }
                            sb.append(e.getKey()).append('=').append(e.getValue());
                            first = false;
                        }
                        blockData = sb.append(']').toString();
                    }
                }
                palette.add(new PaletteEntry(name.stringValue(""), blockData));
            }
            PureJavaNbt.Tag dataTag = blockStates.child("data");
            long[] data;
            int bits = bitsPerEntry(palette.size());
            if (dataTag == null) {
                // Vanilla omission form: only a single-entry palette may omit data entirely.
                if (palette.size() != 1) {
                    return RegionChunk.failed(Verdict.CORRUPT, "block_states data absent with multi-entry palette", chunkX, chunkZ);
                }
                data = new long[0];
            } else {
                if (dataTag.type() != PureJavaNbt.TAG_LONG_ARRAY) {
                    return RegionChunk.failed(Verdict.CORRUPT, "block_states data is not TAG_Long_Array", chunkX, chunkZ);
                }
                data = dataTag.longArray();
                int expected = expectedDataLongs(bits);
                if (data.length != expected) {
                    return RegionChunk.failed(
                            Verdict.CORRUPT, "block_states data length mismatch expected=" + expected + " actual=" + data.length, chunkX, chunkZ);
                }
                // Validate every index is inside the palette (64-bit non-cross-boundary packing).
                int perLong = 64 / bits;
                long mask = (1L << bits) - 1L;
                for (int i = 0; i < 4096; i++) {
                    int idx = (int) ((data[i / perLong] >>> ((i % perLong) * bits)) & mask);
                    if (idx < 0 || idx >= palette.size()) {
                        return RegionChunk.failed(Verdict.CORRUPT, "palette index out of range at section index " + i, chunkX, chunkZ);
                    }
                }
            }
            sections.add(new Section(sectionY, false, palette, data, bits));
        }

        Map<String, String> chunkValues = new LinkedHashMap<>();
        java.util.Set<String> chunkKeys = new java.util.LinkedHashSet<>();
        boolean present = false;
        PureJavaNbt.Tag chunkBukkitValues = root.child("ChunkBukkitValues");
        if (chunkBukkitValues != null) {
            if (!chunkBukkitValues.isCompound()) {
                return RegionChunk.failed(Verdict.CORRUPT, "ChunkBukkitValues is not a compound", chunkX, chunkZ);
            }
            present = true;
            for (PureJavaNbt.Tag child : chunkBukkitValues.compound().values()) {
                chunkKeys.add(child.name());
                if (child.type() == PureJavaNbt.TAG_STRING) {
                    chunkValues.put(child.name(), child.stringValue(""));
                }
            }
        }
        return new RegionChunk(Verdict.VERIFIED, "ok", chunkX, chunkZ, status, chunkValues, chunkKeys, present, sections);
    }

    static int bitsPerEntry(int paletteSize) {
        int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(Math.max(1, paletteSize - 1)));
        return bits;
    }

    static int expectedDataLongs(int bits) {
        int perLong = 64 / bits;
        return (4096 + perLong - 1) / perLong;
    }

    // ---- entities chunk ----

    public static EntityChunk loadEntitiesChunk(Path mcaFile, int chunkX, int chunkZ) {
        PureJavaNbt.Tag root;
        try {
            root = readChunkRoot(mcaFile, chunkX, chunkZ);
        } catch (NotGeneratedException ex) {
            return EntityChunk.failed(Verdict.NOT_GENERATED, ex.getMessage(), chunkX, chunkZ);
        } catch (IOException | RuntimeException ex) {
            return EntityChunk.failed(Verdict.CORRUPT, "entities decode failed: " + ex.getMessage(), chunkX, chunkZ);
        }
        if (root == null) {
            return EntityChunk.failed(Verdict.NOT_GENERATED, "chunk location is zero", chunkX, chunkZ);
        }
        PureJavaNbt.Tag dataVersion = root.child("DataVersion");
        if (dataVersion == null || dataVersion.type() != PureJavaNbt.TAG_INT) {
            return EntityChunk.failed(Verdict.CORRUPT, "DataVersion missing or not TAG_Int", chunkX, chunkZ);
        }
        PureJavaNbt.Tag position = root.child("Position");
        if (position == null || position.type() != PureJavaNbt.TAG_INT_ARRAY || position.intArray().length != 2) {
            return EntityChunk.failed(Verdict.CORRUPT, "Position missing or not TAG_Int_Array[2]", chunkX, chunkZ);
        }
        int[] pos = position.intArray();
        if (pos[0] != chunkX || pos[1] != chunkZ) {
            return EntityChunk.failed(
                    Verdict.CORRUPT, "Position mismatch expected [" + chunkX + "," + chunkZ + "] got [" + pos[0] + "," + pos[1] + "]", chunkX, chunkZ);
        }
        List<EntityEntry> entities = new ArrayList<>();
        PureJavaNbt.Tag entitiesTag = root.child("Entities");
        if (entitiesTag == null) {
            return EntityChunk.failed(Verdict.CORRUPT, "Entities missing", chunkX, chunkZ);
        }
        if (entitiesTag.type() != PureJavaNbt.TAG_LIST) {
            return EntityChunk.failed(Verdict.CORRUPT, "Entities is not TAG_List", chunkX, chunkZ);
        }
        for (PureJavaNbt.Tag entityTag : entitiesTag.list().elements()) {
            if (!entityTag.isCompound()) {
                return EntityChunk.failed(Verdict.CORRUPT, "Entities element is not a compound", chunkX, chunkZ);
            }
            // Required tags: present-but-wrong-type and required-but-missing are both CORRUPT
            // (never silently defaulted). UUID must be TAG_Int_Array[4], id a TAG_String.
            PureJavaNbt.Tag uuidTag = entityTag.child("UUID");
            if (uuidTag == null || uuidTag.type() != PureJavaNbt.TAG_INT_ARRAY || uuidTag.intArray().length != 4) {
                return EntityChunk.failed(Verdict.CORRUPT, "entity UUID missing or not TAG_Int_Array[4]", chunkX, chunkZ);
            }
            int[] u = uuidTag.intArray();
            long msb = ((long) u[0] << 32) | (u[1] & 0xFFFF_FFFFL);
            long lsb = ((long) u[2] << 32) | (u[3] & 0xFFFF_FFFFL);
            String uuid = new UUID(msb, lsb).toString();
            PureJavaNbt.Tag idTag = entityTag.child("id");
            if (idTag == null || idTag.type() != PureJavaNbt.TAG_STRING || idTag.stringValue("").isBlank()) {
                return EntityChunk.failed(Verdict.CORRUPT, "entity id missing or not TAG_String", chunkX, chunkZ);
            }
            String id = idTag.stringValue("");
            PureJavaNbt.Tag invisibleTag = entityTag.child("Invisible");
            boolean invisible;
            if (invisibleTag == null) {
                invisible = false; // vanilla omits Invisible when false; absence is the optional form
            } else if (invisibleTag.type() != PureJavaNbt.TAG_BYTE) {
                return EntityChunk.failed(Verdict.CORRUPT, "entity Invisible is not TAG_Byte", chunkX, chunkZ);
            } else {
                invisible = invisibleTag.byteValue((byte) 0) != 0;
            }
            Map<String, String> values = new LinkedHashMap<>();
            java.util.Set<String> valueKeys = new java.util.LinkedHashSet<>();
            PureJavaNbt.Tag bukkitValues = entityTag.child("BukkitValues");
            if (bukkitValues != null) {
                if (!bukkitValues.isCompound()) {
                    return EntityChunk.failed(Verdict.CORRUPT, "entity BukkitValues is not a compound", chunkX, chunkZ);
                }
                for (PureJavaNbt.Tag child : bukkitValues.compound().values()) {
                    valueKeys.add(child.name());
                    if (child.type() == PureJavaNbt.TAG_STRING) {
                        values.put(child.name(), child.stringValue(""));
                    }
                }
            }
            entities.add(new EntityEntry(uuid, id, invisible, entityTag.hasChild("Item"), values, valueKeys));
        }
        return new EntityChunk(Verdict.VERIFIED, "ok", chunkX, chunkZ, dataVersion.intValue(-1), entities);
    }

    // ---- bags.yml static verification (§3.1 Q-10: pure-Java GZIP NBT decode of item-bytes) ----

    public static BagsVerification verifyBagMaterial(Path bagsYml, String bagInstanceUuid, String materialId) {
        return verifyBagMaterial(bagsYml, bagInstanceUuid, materialId, 0L);
    }

    public static BagsVerification verifyBagMaterial(Path bagsYml, String bagInstanceUuid, String materialId, long createdMs) {
        if (bagsYml == null || bagInstanceUuid == null || materialId == null) {
            return BagsVerification.failed("null argument", bagInstanceUuid);
        }
        try {
            if (Files.notExists(bagsYml)) {
                return BagsVerification.failed("bags.yml not found", bagInstanceUuid);
            }
            if (createdMs > 0 && Files.getLastModifiedTime(bagsYml).toMillis() < createdMs) {
                return BagsVerification.failed("bags.yml mtime predates the recorded event", bagInstanceUuid);
            }
            String text = Files.readString(bagsYml, java.nio.charset.StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(text);
            ConfigurationSection bags = yaml.getConfigurationSection("bags");
            if (bags == null) {
                return BagsVerification.failed("bags.yml has no 'bags' section", bagInstanceUuid);
            }
            if (!bags.isConfigurationSection(bagInstanceUuid)) {
                return BagsVerification.failed("bag instance not present in bags.yml", bagInstanceUuid);
            }
            ConfigurationSection bag = bags.getConfigurationSection(bagInstanceUuid);
            ConfigurationSection slots = bag.getConfigurationSection("slots");
            Map<String, Long> totals = new LinkedHashMap<>();
            long matched = 0L;
            if (slots != null) {
                for (String slotKey : slots.getKeys(false)) {
                    ConfigurationSection row = slots.getConfigurationSection(slotKey);
                    if (row == null) {
                        return BagsVerification.failed("bag slot row is not a section: " + slotKey, bagInstanceUuid);
                    }
                    if (!row.isLong("count") && !row.isInt("count")) {
                        return BagsVerification.failed("bag slot count missing or non-integral: " + slotKey, bagInstanceUuid);
                    }
                    long count = row.getLong("count");
                    String itemBytes = row.getString("item-bytes");
                    if (itemBytes == null || itemBytes.isBlank()) {
                        return BagsVerification.failed("bag slot item-bytes missing: " + slotKey, bagInstanceUuid);
                    }
                    byte[] decoded;
                    try {
                        decoded = Base64.getDecoder().decode(itemBytes.trim());
                    } catch (IllegalArgumentException ex) {
                        return BagsVerification.failed("bag slot item-bytes is not valid Base64: " + slotKey, bagInstanceUuid);
                    }
                    PureJavaNbt.Tag itemRoot;
                    try {
                        itemRoot = PureJavaNbt.parseGzip(decoded);
                    } catch (IOException | RuntimeException ex) {
                        return BagsVerification.failed("bag slot item-bytes is not GZIP NBT: " + slotKey, bagInstanceUuid);
                    }
                    PureJavaNbt.Tag idTag = itemRoot.child("id");
                    if (idTag == null || idTag.type() != PureJavaNbt.TAG_STRING) {
                        return BagsVerification.failed("bag slot item NBT lacks TAG_String id: " + slotKey, bagInstanceUuid);
                    }
                    String id = idTag.stringValue("");
                    totals.merge(id, count, Long::sum);
                    if (materialId.equals(id)) {
                        matched += count;
                    }
                }
            }
            return new BagsVerification(true, "ok", bagInstanceUuid, totals, matched);
        } catch (Exception ex) {
            return BagsVerification.failed("bags.yml parse failed: " + ex.getMessage(), bagInstanceUuid);
        }
    }

    // ---- low-level .mca reading ----

    private static final class NotGeneratedException extends IOException {
        NotGeneratedException(String message) {
            super(message);
        }
    }

    private static PureJavaNbt.Tag readChunkRoot(Path mcaFile, int chunkX, int chunkZ) throws IOException {
        if (mcaFile == null || Files.notExists(mcaFile)) {
            throw new NotGeneratedException("region file not found: " + mcaFile);
        }
        int regionX = Math.floorDiv(chunkX, 32);
        int regionZ = Math.floorDiv(chunkZ, 32);
        // Validate the r.<rx>.<rz>.mca file name when it follows the vanilla pattern.
        String fileName = mcaFile.getFileName() == null ? "" : mcaFile.getFileName().toString();
        var matcher = java.util.regex.Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca").matcher(fileName);
        if (matcher.matches()) {
            int fileRx = Integer.parseInt(matcher.group(1));
            int fileRz = Integer.parseInt(matcher.group(2));
            if (fileRx != regionX || fileRz != regionZ) {
                throw new IOException("region file name does not contain chunk [" + chunkX + "," + chunkZ + "]: " + fileName);
            }
        }
        // FileChannel: read only the 8 KiB header plus this chunk's own sectors.
        try (FileChannel channel = FileChannel.open(mcaFile, StandardOpenOption.READ)) {
            long fileSize = channel.size();
            if (fileSize < 8192) {
                throw new IOException("region file shorter than 8KiB header: " + mcaFile);
            }
            byte[] header = new byte[8192];
            readFullyAt(channel, ByteBuffer.wrap(header), 0L);
            int index = (chunkX & 31) + (chunkZ & 31) * 32;
            int locOffset = index * 4;
            int sectorOffset = ((header[locOffset] & 0xFF) << 16) | ((header[locOffset + 1] & 0xFF) << 8) | (header[locOffset + 2] & 0xFF);
            int sectorCount = header[locOffset + 3] & 0xFF;
            if (sectorOffset == 0 || sectorCount == 0) {
                throw new NotGeneratedException("chunk location is zero (not generated)");
            }
            long sectorStart = sectorOffset * 4096L;
            if (sectorStart + 5L > fileSize) {
                throw new IOException("chunk sector outside region file");
            }
            byte[] sectorHead = new byte[5];
            readFullyAt(channel, ByteBuffer.wrap(sectorHead), sectorStart);
            int length = readIntBE(sectorHead, 0);
            if (length <= 0 || sectorStart + 4L + length > fileSize) {
                throw new IOException("chunk payload length out of bounds: " + length);
            }
            int compressionByte = sectorHead[4] & 0xFF;
            boolean external = (compressionByte & 0x80) != 0;
            int compressionType = compressionByte & 0x7F;
            byte[] payload;
            if (external) {
                Path externalFile = mcaFile.resolveSibling("c." + chunkX + "." + chunkZ + ".mcc");
                if (Files.notExists(externalFile)) {
                    throw new IOException("external chunk file missing: " + externalFile);
                }
                payload = readAllBytesViaChannel(externalFile);
            } else {
                payload = new byte[length - 1];
                if (payload.length > 0) {
                    readFullyAt(channel, ByteBuffer.wrap(payload), sectorStart + 5L);
                }
            }
            byte[] nbtBytes = decompress(compressionType, payload);
            return PureJavaNbt.parse(nbtBytes);
        }
    }

    private static void readFullyAt(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        long pos = position;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, pos);
            if (read < 0) {
                throw new IOException("unexpected EOF at region offset " + pos);
            }
            pos += read;
        }
    }

    private static byte[] readAllBytesViaChannel(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = channel.size();
            if (size > Integer.MAX_VALUE) {
                throw new IOException("external chunk file too large: " + size);
            }
            byte[] bytes = new byte[(int) size];
            if (bytes.length > 0) {
                readFullyAt(channel, ByteBuffer.wrap(bytes), 0L);
            }
            return bytes;
        }
    }

    private static int readIntBE(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16) | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }

    static byte[] decompress(int compressionType, byte[] payload) throws IOException {
        return switch (compressionType) {
            case 1 -> {
                try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(payload))) {
                    yield in.readAllBytes();
                }
            }
            case 2 -> {
                try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(payload))) {
                    yield in.readAllBytes();
                }
            }
            case 3 -> payload.clone();
            case 4 -> decodeLz4Frame(payload);
            default -> throw new IOException("unknown chunk compression type: " + compressionType);
        };
    }

    // ---- LZ4Block framing (Mojang / jpountz style, §4.1 (2.4)) ----

    private static final byte[] LZ4_MAGIC = {'L', 'Z', '4', 'B', 'l', 'o', 'c', 'k'};
    static final int LZ4_HASH_SEED = 0x9747B28C;

    static byte[] decodeLz4Frame(byte[] payload) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int pos = 0;
        boolean sawTerminator = false;
        while (pos < payload.length) {
            if (pos + 21 > payload.length) {
                throw new IOException("truncated LZ4 block header");
            }
            for (int i = 0; i < 8; i++) {
                if (payload[pos + i] != LZ4_MAGIC[i]) {
                    throw new IOException("LZ4 block magic mismatch");
                }
            }
            int token = payload[pos + 8] & 0xFF;
            int compressedLen = readIntLE(payload, pos + 9);
            int decompressedLen = readIntLE(payload, pos + 13);
            int expectedHash = readIntLE(payload, pos + 17) & 0x0FFF_FFFF;
            pos += 21;
            if (token == 0 && compressedLen == 0 && decompressedLen == 0) {
                sawTerminator = true;
                break;
            }
            int method = (token & 0xF0) >> 4;
            int maxBlockSize = 1 << (10 + (token & 0x0F));
            if (decompressedLen < 0 || decompressedLen > maxBlockSize) {
                throw new IOException("LZ4 decompressed length exceeds token block capacity");
            }
            if (compressedLen < 0 || pos + compressedLen > payload.length) {
                throw new IOException("LZ4 compressed length out of bounds");
            }
            byte[] blockPayload = Arrays.copyOfRange(payload, pos, pos + compressedLen);
            byte[] block;
            if (method == 1) { // RAW
                if (compressedLen != decompressedLen) {
                    throw new IOException("LZ4 RAW block length mismatch");
                }
                block = blockPayload;
            } else if (method == 2) { // LZ4 raw block
                block = decodeLz4Block(blockPayload, decompressedLen);
            } else {
                throw new IOException("unknown LZ4 block method nibble: " + method);
            }
            if (block.length != decompressedLen) {
                throw new IOException("LZ4 decompressed length mismatch");
            }
            // The header hash covers the UNCOMPRESSED block only (xxHash32(seed=0x9747b28c) & 0x0FFFFFFF).
            int hashDecompressed = xxHash32(block, 0, block.length, LZ4_HASH_SEED) & 0x0FFF_FFFF;
            if (expectedHash != hashDecompressed) {
                throw new IOException("LZ4 xxHash32 mismatch (uncompressed-data hash required)");
            }
            out.writeBytes(block);
            pos += compressedLen;
        }
        if (!sawTerminator) {
            throw new IOException("LZ4 frame missing terminator block (compressedLen==0 && uncompressedLen==0)");
        }
        if (pos != payload.length) {
            throw new IOException("LZ4 trailing bytes after terminator block");
        }
        return out.toByteArray();
    }

    private static int readIntLE(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8) | ((data[offset + 2] & 0xFF) << 16) | ((data[offset + 3] & 0xFF) << 24);
    }

    static byte[] decodeLz4Block(byte[] compressed, int decompressedLen) throws IOException {
        byte[] out = new byte[decompressedLen];
        int inPos = 0;
        int outPos = 0;
        while (inPos < compressed.length) {
            int token = compressed[inPos++] & 0xFF;
            int literalLen = (token & 0xF0) >> 4;
            if (literalLen == 15) {
                int b;
                do {
                    if (inPos >= compressed.length) {
                        throw new IOException("truncated LZ4 literal length");
                    }
                    b = compressed[inPos++] & 0xFF;
                    literalLen += b;
                } while (b == 255);
            }
            if (outPos + literalLen > out.length || inPos + literalLen > compressed.length) {
                throw new IOException("LZ4 literal run out of bounds");
            }
            System.arraycopy(compressed, inPos, out, outPos, literalLen);
            inPos += literalLen;
            outPos += literalLen;
            if (inPos >= compressed.length) {
                break; // final literals-only sequence
            }
            if (inPos + 2 > compressed.length) {
                throw new IOException("truncated LZ4 offset");
            }
            int offset = (compressed[inPos] & 0xFF) | ((compressed[inPos + 1] & 0xFF) << 8);
            inPos += 2;
            if (offset == 0 || offset > outPos) {
                throw new IOException("LZ4 match offset out of range");
            }
            int matchLen = token & 0x0F;
            if (matchLen == 15) {
                int b;
                do {
                    if (inPos >= compressed.length) {
                        throw new IOException("truncated LZ4 match length");
                    }
                    b = compressed[inPos++] & 0xFF;
                    matchLen += b;
                } while (b == 255);
            }
            matchLen += 4;
            if (outPos + matchLen > out.length) {
                throw new IOException("LZ4 match run out of bounds");
            }
            int matchStart = outPos - offset;
            for (int i = 0; i < matchLen; i++) {
                out[outPos++] = out[matchStart + i];
            }
        }
        if (outPos != decompressedLen) {
            throw new IOException("LZ4 block produced " + outPos + " bytes, expected " + decompressedLen);
        }
        return out;
    }

    /** xxHash32 (standard algorithm; seed used by the {@code LZ4Block} framing). */
    static int xxHash32(byte[] data, int offset, int length, int seed) {
        final int PRIME32_1 = 0x9E3779B1;
        final int PRIME32_2 = 0x85EBCA77;
        final int PRIME32_3 = 0xC2B2AE3D;
        final int PRIME32_4 = 0x27D4EB2F;
        final int PRIME32_5 = 0x165667B1;
        int end = offset + length;
        int idx = offset;
        int hash;
        if (length >= 16) {
            int v1 = seed + PRIME32_1 + PRIME32_2;
            int v2 = seed + PRIME32_2;
            int v3 = seed;
            int v4 = seed - PRIME32_1;
            int limit = end - 16;
            do {
                v1 += readIntLE(data, idx) * PRIME32_2;
                v1 = Integer.rotateLeft(v1, 13) * PRIME32_1;
                idx += 4;
                v2 += readIntLE(data, idx) * PRIME32_2;
                v2 = Integer.rotateLeft(v2, 13) * PRIME32_1;
                idx += 4;
                v3 += readIntLE(data, idx) * PRIME32_2;
                v3 = Integer.rotateLeft(v3, 13) * PRIME32_1;
                idx += 4;
                v4 += readIntLE(data, idx) * PRIME32_2;
                v4 = Integer.rotateLeft(v4, 13) * PRIME32_1;
                idx += 4;
            } while (idx <= limit);
            hash = Integer.rotateLeft(v1, 1) + Integer.rotateLeft(v2, 7) + Integer.rotateLeft(v3, 12) + Integer.rotateLeft(v4, 18);
        } else {
            hash = seed + PRIME32_5;
        }
        hash += length;
        while (idx + 4 <= end) {
            hash += readIntLE(data, idx) * PRIME32_3;
            hash = Integer.rotateLeft(hash, 17) * PRIME32_4;
            idx += 4;
        }
        while (idx < end) {
            hash += (data[idx] & 0xFF) * PRIME32_5;
            hash = Integer.rotateLeft(hash, 11) * PRIME32_1;
            idx++;
        }
        hash ^= hash >>> 15;
        hash *= PRIME32_2;
        hash ^= hash >>> 13;
        hash *= PRIME32_3;
        hash ^= hash >>> 16;
        return hash;
    }
}
