package dev.fugu.gacha;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import dev.fugu.gacha.SlotFingerprintSpec.CompoundVal;
import dev.fugu.gacha.SlotFingerprintSpec.ListVal;
import dev.fugu.gacha.SlotFingerprintSpec.NbtValue;
import dev.fugu.gacha.SlotFingerprintSpec.StringVal;

/**
 * Bounded off-main-thread {@code .dat} readback (design contract 1.2): compressed input &le; 1
 * MiB, expanded input &le; 4 MiB, NBT nesting depth &le; 32. Verifies player UUID, the
 * {@code fugugacha:last_ledger_op_id} correlation marker, and the {@code beforeMem ->
 * afterDat} slot fingerprint diff. Any failure is fail-closed ({@link VerificationException}).
 */
public final class PlayerdataNbtVerifier {
    public static final int MAX_COMPRESSED_BYTES = 1_048_576;
    public static final int MAX_EXPANDED_BYTES = 4_194_304;
    public static final int MAX_DEPTH = 32;
    public static final String MARKER_PDC_KEY = "fugugacha:last_ledger_op_id";
    public static final String MARKER_BUKKIT_VALUES_KEY = "BukkitValues";

    private PlayerdataNbtVerifier() {}

    public static final class VerificationException extends IllegalStateException {
        public VerificationException(String message) {
            super(message);
        }

        public VerificationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Successful bounded readback. {@code slotFingerprints} always has 36 entries. */
    public record VerifiedPlayerdata(
            UUID playerUuid,
            String marker,
            List<String> slotFingerprints,
            String inventoryFingerprint,
            String playerdataSha256,
            Path path) {
        public VerifiedPlayerdata {
            slotFingerprints =
                    slotFingerprints == null ? List.of() : List.copyOf(slotFingerprints);
            marker = marker == null ? "" : marker;
        }
    }

    /** Per-slot / aggregate diff between before-memory and after-.dat fingerprints. */
    public record SlotDiff(int[] perSlotDelta, int verifiedConsumed, boolean nonTargetDecreased) {
        public SlotDiff {
            perSlotDelta = perSlotDelta == null ? new int[0] : perSlotDelta.clone();
        }

        @Override
        public int[] perSlotDelta() {
            return perSlotDelta.clone();
        }
    }

    /**
     * Reads and verifies one {@code .dat}. {@code expectedUuid}/{@code expectedMarker} may be
     * {@code null} to skip that check (marker/UUID are still extracted when present).
     */
    public static VerifiedPlayerdata verify(Path datPath, UUID expectedUuid, String expectedMarker) {
        Objects.requireNonNull(datPath, "datPath");
        byte[] compressed;
        try {
            if (!Files.isRegularFile(datPath)) {
                throw new VerificationException("playerdata file missing: " + datPath);
            }
            long size = Files.size(datPath);
            if (size > MAX_COMPRESSED_BYTES) {
                throw new VerificationException(
                        "playerdata compressed size exceeds limit: " + size + " > " + MAX_COMPRESSED_BYTES);
            }
            compressed = Files.readAllBytes(datPath);
        } catch (IOException ex) {
            throw new VerificationException("playerdata read failed: " + datPath, ex);
        }
        String fileSha = SlotFingerprintSpec.sha256Hex(compressed);
        byte[] expanded = expandBounded(compressed);
        CompoundVal root = parseRootCompound(expanded);
        UUID uuid = extractUuid(root);
        if (expectedUuid != null && !expectedUuid.equals(uuid)) {
            throw new VerificationException("playerdata UUID mismatch: expected "
                    + expectedUuid + " actual " + uuid);
        }
        String marker = extractMarker(root);
        if (expectedMarker != null && !expectedMarker.equals(marker)) {
            throw new VerificationException("playerdata ledger marker mismatch");
        }
        List<String> slots = slotFingerprintsFromDat(root);
        return new VerifiedPlayerdata(
                uuid, marker, slots, SlotFingerprintSpec.inventoryFingerprint(slots), fileSha,
                datPath);
    }

    /** Full consumption verification: marker + UUID + beforeMem->afterDat diff quantity. */
    public static VerifiedPlayerdata verifyConsumption(
            Path datPath,
            UUID expectedUuid,
            String expectedMarker,
            List<String> beforeSlotFingerprints,
            String targetRarity,
            int expectedConsumed) {
        VerifiedPlayerdata verified = verify(datPath, expectedUuid, expectedMarker);
        SlotDiff diff = diff(beforeSlotFingerprints, verified.slotFingerprints(), targetRarity);
        if (diff.verifiedConsumed() != expectedConsumed) {
            throw new VerificationException("verified consumed mismatch: expected "
                    + expectedConsumed + " actual " + diff.verifiedConsumed());
        }
        if (diff.nonTargetDecreased()) {
            throw new VerificationException("non-target slot decreased in playerdata diff");
        }
        return verified;
    }

    /**
     * Diff of canonical slot strings. {@code verifiedConsumed} sums positive count decreases on
     * slots whose before-rarity equals {@code targetRarity} (all slots when null). A decrease on
     * any other slot sets {@code nonTargetDecreased}.
     */
    public static SlotDiff diff(
            List<String> before, List<String> after, String targetRarity) {
        int[] deltas = new int[SlotFingerprintSpec.STORAGE_SLOT_COUNT];
        int consumed = 0;
        boolean nonTarget = false;
        for (int slot = 0; slot < SlotFingerprintSpec.STORAGE_SLOT_COUNT; slot++) {
            String b = slotString(before, slot);
            String a = slotString(after, slot);
            int bc = countOf(b);
            int ac = countOf(a);
            int delta = bc - ac;
            deltas[slot] = delta;
            if (delta > 0) {
                String rarity = rarityOf(b);
                if (targetRarity == null || targetRarity.equalsIgnoreCase(rarity)) {
                    consumed += delta;
                } else {
                    nonTarget = true;
                }
            }
        }
        return new SlotDiff(deltas, consumed, nonTarget);
    }

    public static boolean matchesExpectedDelta(
            List<String> before, List<String> after, String rarity, int expectedConsumed) {
        SlotDiff d = diff(before, after, rarity);
        return d.verifiedConsumed() == expectedConsumed && !d.nonTargetDecreased();
    }

    static String slotString(List<String> slots, int index) {
        if (slots == null || index < 0 || index >= slots.size() || slots.get(index) == null) {
            return SlotFingerprintSpec.emptySlotString(index);
        }
        return slots.get(index);
    }

    static int countOf(String slotCanonical) {
        String[] parts = slotCanonical.split("\\|", -1);
        if (parts.length < 3) {
            return 0;
        }
        try {
            return Integer.parseInt(parts[2]);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    static String rarityOf(String slotCanonical) {
        String[] parts = slotCanonical.split("\\|", -1);
        return parts.length >= 4 ? parts[3] : "";
    }

    // ---- extraction from parsed root ----

    public static UUID extractUuid(CompoundVal root) {
        if (root == null) {
            return null;
        }
        NbtValue uuidVal = root.entries().get("UUID");
        if (uuidVal instanceof SlotFingerprintSpec.IntArrayVal arr && arr.value().length == 4) {
            int[] v = arr.value();
            long most = ((long) v[0] << 32) | (v[1] & 0xffffffffL);
            long least = ((long) v[2] << 32) | (v[3] & 0xffffffffL);
            return new UUID(most, least);
        }
        if (uuidVal instanceof StringVal s && !s.value().isBlank()) {
            try {
                return UUID.fromString(s.value().trim());
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        NbtValue idVal = root.entries().get("Id");
        if (idVal instanceof StringVal s && !s.value().isBlank()) {
            try {
                return UUID.fromString(s.value().trim());
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return null;
    }

    public static String extractMarker(CompoundVal root) {
        if (root == null) {
            return "";
        }
        // Correlation marker is authoritative only at the top level BukkitValues compound;
        // nested look-alikes inside items/inventory must never satisfy the proof.
        return markerInCompound(root, MARKER_BUKKIT_VALUES_KEY);
    }

    private static String markerInCompound(CompoundVal compound, String containerKey) {
        NbtValue container = compound.entries().get(containerKey);
        if (container instanceof CompoundVal c) {
            NbtValue marker = c.entries().get(MARKER_PDC_KEY);
            if (marker instanceof StringVal s) {
                return s.value();
            }
        }
        return "";
    }

    private static String deepMarkerSearch(NbtValue value, int depth) {
        if (depth > MAX_DEPTH || value == null) {
            return null;
        }
        if (value instanceof CompoundVal c) {
            for (Map.Entry<String, NbtValue> e : c.entries().entrySet()) {
                if (MARKER_PDC_KEY.equals(e.getKey()) && e.getValue() instanceof StringVal s) {
                    return s.value();
                }
            }
            for (NbtValue child : c.entries().values()) {
                String found = deepMarkerSearch(child, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        } else if (value instanceof ListVal list) {
            for (NbtValue child : list.values()) {
                String found = deepMarkerSearch(child, depth + 1);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    public static List<String> slotFingerprintsFromDat(CompoundVal root) {
        List<String> out = new ArrayList<>(SlotFingerprintSpec.STORAGE_SLOT_COUNT);
        for (int i = 0; i < SlotFingerprintSpec.STORAGE_SLOT_COUNT; i++) {
            out.add(SlotFingerprintSpec.emptySlotString(i));
        }
        if (root == null) {
            return List.copyOf(out);
        }
        NbtValue inventory = root.entries().get("Inventory");
        if (!(inventory instanceof ListVal list)) {
            return List.copyOf(out);
        }
        for (NbtValue element : list.values()) {
            if (!(element instanceof CompoundVal item)) {
                continue;
            }
            int slot = intValue(item.entries().get("Slot"), -1);
            if (slot < 0 || slot >= SlotFingerprintSpec.STORAGE_SLOT_COUNT) {
                continue;
            }
            String itemId = stringValue(item.entries().get("id"), "");
            if (itemId.isBlank()) {
                itemId = stringValue(item.entries().get("Id"), "");
            }
            int count = intValue(item.entries().get("count"), intValue(item.entries().get("Count"), 0));
            Map<String, NbtValue> pdc = publicBukkitValuesOfDatItem(item);
            out.set(slot, SlotFingerprintSpec.slotFingerprintFromParts(slot, itemId, count, pdc));
        }
        return List.copyOf(out);
    }

    private static Map<String, NbtValue> publicBukkitValuesOfDatItem(CompoundVal item) {
        NbtValue components = item.entries().get("components");
        if (!(components instanceof CompoundVal comp)) {
            return Map.of();
        }
        NbtValue customData = comp.entries().get("minecraft:custom_data");
        if (!(customData instanceof CompoundVal data)) {
            return Map.of();
        }
        NbtValue pdc = data.entries().get("PublicBukkitValues");
        if (pdc instanceof CompoundVal c) {
            return c.entries();
        }
        return Map.of();
    }

    private static int intValue(NbtValue value, int fallback) {
        if (value == null) {
            return fallback;
        }
        return switch (value) {
            case SlotFingerprintSpec.ByteVal v -> v.value();
            case SlotFingerprintSpec.ShortVal v -> v.value();
            case SlotFingerprintSpec.IntVal v -> v.value();
            case SlotFingerprintSpec.LongVal v -> (int) v.value();
            default -> fallback;
        };
    }

    private static String stringValue(NbtValue value, String fallback) {
        return value instanceof StringVal s ? s.value() : fallback;
    }

    // ---- bounded expansion + parsing ----

    static byte[] expandBounded(byte[] compressed) {
        boolean gzip = compressed.length >= 2
                && (compressed[0] & 0xff) == 0x1f && (compressed[1] & 0xff) == 0x8b;
        try (InputStream raw = new ByteArrayInputStream(compressed);
                InputStream in = gzip ? new GZIPInputStream(raw, 8192) : raw) {
            byte[] out = new byte[MAX_EXPANDED_BYTES + 1];
            int read = 0;
            while (read < out.length) {
                int n = in.read(out, read, out.length - read);
                if (n < 0) {
                    break;
                }
                read += n;
            }
            if (read > MAX_EXPANDED_BYTES) {
                throw new VerificationException("playerdata expanded size exceeds limit: >"
                        + MAX_EXPANDED_BYTES);
            }
            byte[] trimmed = new byte[read];
            System.arraycopy(out, 0, trimmed, 0, read);
            return trimmed;
        } catch (IOException ex) {
            throw new VerificationException("playerdata NBT decompression failed", ex);
        }
    }

    /** Parses expanded (decompressed) NBT bytes; public for fingerprint fixtures/tests. */
    public static CompoundVal parseRootCompound(byte[] expanded) {
        if (expanded == null || expanded.length == 0 || expanded.length > MAX_EXPANDED_BYTES) {
            throw new VerificationException("playerdata expanded NBT size out of bounds");
        }
        Parser parser = new Parser(expanded);
        int tag = parser.readUnsignedByte();
        if (tag != 10) {
            throw new VerificationException("playerdata root NBT tag is not a compound: " + tag);
        }
        parser.readUtf();
        CompoundVal root = parser.readCompound(0);
        return root;
    }

    private static final class Parser {
        private final byte[] data;
        private int pos;

        Parser(byte[] data) {
            this.data = data;
        }

        int remaining() {
            return data.length - pos;
        }

        int readUnsignedByte() {
            require(1);
            return data[pos++] & 0xff;
        }

        byte readByte() {
            require(1);
            return data[pos++];
        }

        short readShort() {
            require(2);
            int v = ((data[pos] & 0xff) << 8) | (data[pos + 1] & 0xff);
            pos += 2;
            return (short) v;
        }

        int readInt() {
            require(4);
            int v = ((data[pos] & 0xff) << 24)
                    | ((data[pos + 1] & 0xff) << 16)
                    | ((data[pos + 2] & 0xff) << 8)
                    | (data[pos + 3] & 0xff);
            pos += 4;
            return v;
        }

        long readLong() {
            require(8);
            long v = 0L;
            for (int i = 0; i < 8; i++) {
                v = (v << 8) | (data[pos++] & 0xffL);
            }
            return v;
        }

        float readFloat() {
            return Float.intBitsToFloat(readInt());
        }

        double readDouble() {
            return Double.longBitsToDouble(readLong());
        }

        String readUtf() {
            int len = readUnsignedShort();
            require(len);
            String s = new String(data, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }

        int readUnsignedShort() {
            require(2);
            int v = ((data[pos] & 0xff) << 8) | (data[pos + 1] & 0xff);
            pos += 2;
            return v;
        }

        void require(int bytes) {
            if (bytes < 0 || remaining() < bytes) {
                throw new VerificationException("playerdata NBT truncated");
            }
        }

        CompoundVal readCompound(int depth) {
            checkDepth(depth);
            Map<String, NbtValue> entries = new LinkedHashMap<>();
            while (true) {
                int tag = readUnsignedByte();
                if (tag == 0) {
                    break;
                }
                String name = readUtf();
                entries.put(name, readValue(tag, depth + 1));
            }
            return new CompoundVal(entries);
        }

        ListVal readList(int depth) {
            checkDepth(depth);
            int elemTag = readUnsignedByte();
            int count = readInt();
            if (count < 0) {
                throw new VerificationException("playerdata NBT negative list size");
            }
            if (elemTag == 0 && count > 0) {
                throw new VerificationException("playerdata NBT list element tag 0 with elements");
            }
            if (count > remaining() + 1 && elemTag != 10) {
                // Cheap sanity bound; exact truncation is caught element-wise below.
                // Compounds may be as small as 1 byte (empty), so only apply to scalars.
                if (elemTag >= 1 && elemTag <= 8 && elemTag != 7) {
                    throw new VerificationException("playerdata NBT list size exceeds input");
                }
            }
            List<NbtValue> values = new ArrayList<>(Math.min(count, 4096));
            for (int i = 0; i < count; i++) {
                values.add(readValue(elemTag, depth + 1));
            }
            return values.isEmpty() ? new ListVal(0, List.of()) : new ListVal(elemTag, values);
        }

        NbtValue readValue(int tag, int depth) {
            checkDepth(depth);
            return switch (tag) {
                case 1 -> new SlotFingerprintSpec.ByteVal(readByte());
                case 2 -> new SlotFingerprintSpec.ShortVal(readShort());
                case 3 -> new SlotFingerprintSpec.IntVal(readInt());
                case 4 -> new SlotFingerprintSpec.LongVal(readLong());
                case 5 -> new SlotFingerprintSpec.FloatVal(readFloat());
                case 6 -> new SlotFingerprintSpec.DoubleVal(readDouble());
                case 7 -> {
                    int len = readInt();
                    if (len < 0) {
                        throw new VerificationException("playerdata NBT negative byte array");
                    }
                    require(len);
                    byte[] bytes = new byte[len];
                    System.arraycopy(data, pos, bytes, 0, len);
                    pos += len;
                    yield new SlotFingerprintSpec.ByteArrayVal(bytes);
                }
                case 8 -> new StringVal(readUtf());
                case 9 -> readList(depth);
                case 10 -> readCompound(depth);
                case 11 -> {
                    int len = readInt();
                    if (len < 0) {
                        throw new VerificationException("playerdata NBT negative int array");
                    }
                    require(len * 4L <= remaining() ? len * 4 : Integer.MAX_VALUE);
                    int[] arr = new int[len];
                    for (int i = 0; i < len; i++) {
                        arr[i] = readInt();
                    }
                    yield new SlotFingerprintSpec.IntArrayVal(arr);
                }
                case 12 -> {
                    int len = readInt();
                    if (len < 0) {
                        throw new VerificationException("playerdata NBT negative long array");
                    }
                    if (len > remaining() / 8) {
                        throw new VerificationException("playerdata NBT long array exceeds input");
                    }
                    long[] arr = new long[len];
                    for (int i = 0; i < len; i++) {
                        arr[i] = readLong();
                    }
                    yield new SlotFingerprintSpec.LongArrayVal(arr);
                }
                default -> throw new VerificationException("playerdata NBT unknown tag: " + tag);
            };
        }

        void checkDepth(int depth) {
            if (depth > MAX_DEPTH) {
                throw new VerificationException("playerdata NBT nesting exceeds depth limit");
            }
        }
    }
}
