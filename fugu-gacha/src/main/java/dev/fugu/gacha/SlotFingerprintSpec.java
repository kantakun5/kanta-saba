package dev.fugu.gacha;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Canonical slot fingerprint grammar (design contract 1.2, Wave-0 fixed): memory {@link
 * ItemStack} fingerprints and raw {@code .dat} NBT fingerprints must produce identical strings.
 *
 * <p>Closed canonical grammar: Compound {@code {<keyByteLen>:<key>=<tagId>:<value>;...}} with
 * keys in UTF-8 byte order; List {@code [<elemTagId>:<count>:v,v,...]} (empty {@code [0:0:]});
 * String {@code <utf8ByteLen>:<utf8>}; integers in decimal; Float/Double as IEEE-754 normalized
 * lowercase fixed-width hex ({@code -0.0 -> +0.0}, {@code NaN} -> canonical quiet NaN); arrays as
 * {@code <elemCount>:<bigEndianLowerHex>}.
 *
 * <p>Slot string: {@code <slot>|<itemId>|<count>|<ticketRarity>|<ticketId>|<pdcSha256>} where the
 * PDC hash is SHA-256 over the concatenated {@code <keyByteLen>:<key>=<tagId>:<canonical>;}
 * entries (no braces) of {@code PublicBukkitValues}.
 */
public final class SlotFingerprintSpec {
    public static final int STORAGE_SLOT_COUNT = 36;
    public static final String TICKET_RARITY_KEY = "fugu:gacha_ticket_rarity";
    public static final String TICKET_ID_KEY = "fugu:gacha_ticket_id";
    public static final String MALFORMED = "__MALFORMED__";
    public static final String EMPTY_PDC_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private SlotFingerprintSpec() {}

    /** Closed NBT value model shared by the memory API and the raw-.dat parser. */
    public sealed interface NbtValue
            permits ByteVal, ShortVal, IntVal, LongVal, FloatVal, DoubleVal, ByteArrayVal,
                    StringVal, ListVal, CompoundVal, IntArrayVal, LongArrayVal {
        int tagId();

        String canonical();
    }

    public record ByteVal(byte value) implements NbtValue {
        @Override public int tagId() { return 1; }
        @Override public String canonical() { return Byte.toString(value); }
    }

    public record ShortVal(short value) implements NbtValue {
        @Override public int tagId() { return 2; }
        @Override public String canonical() { return Short.toString(value); }
    }

    public record IntVal(int value) implements NbtValue {
        @Override public int tagId() { return 3; }
        @Override public String canonical() { return Integer.toString(value); }
    }

    public record LongVal(long value) implements NbtValue {
        @Override public int tagId() { return 4; }
        @Override public String canonical() { return Long.toString(value); }
    }

    public record FloatVal(float value) implements NbtValue {
        @Override public int tagId() { return 5; }
        @Override public String canonical() { return canonicalFloat(value); }
    }

    public record DoubleVal(double value) implements NbtValue {
        @Override public int tagId() { return 6; }
        @Override public String canonical() { return canonicalDouble(value); }
    }

    public record ByteArrayVal(byte[] value) implements NbtValue {
        public ByteArrayVal {
            value = value == null ? new byte[0] : value.clone();
        }
        @Override public int tagId() { return 7; }
        @Override public String canonical() { return canonicalByteArray(value); }
        @Override public boolean equals(Object other) {
            return other instanceof ByteArrayVal that && java.util.Arrays.equals(value, that.value);
        }
        @Override public int hashCode() { return java.util.Arrays.hashCode(value); }
        @Override public String toString() { return "ByteArrayVal" + java.util.Arrays.toString(value); }
    }

    public record StringVal(String value) implements NbtValue {
        public StringVal {
            value = value == null ? "" : value;
        }
        @Override public int tagId() { return 8; }
        @Override public String canonical() { return canonicalString(value); }
    }

    public record ListVal(int elemTagId, List<NbtValue> values) implements NbtValue {
        public ListVal {
            values = values == null ? List.of() : List.copyOf(values);
            if (values.isEmpty()) {
                if (elemTagId < 0 || elemTagId > 12) {
                    throw new IllegalArgumentException("invalid empty list element tag: " + elemTagId);
                }
            } else {
                for (NbtValue v : values) {
                    if (v.tagId() != elemTagId) {
                        throw new IllegalArgumentException("heterogeneous NBT list");
                    }
                }
            }
        }
        @Override public int tagId() { return 9; }
        @Override public String canonical() { return canonicalList(elemTagId, values); }
    }

    public record CompoundVal(Map<String, NbtValue> entries) implements NbtValue {
        public CompoundVal {
            entries =
                    entries == null
                            ? Map.of()
                            : Map.copyOf(new LinkedHashMap<>(entries));
        }
        @Override public int tagId() { return 10; }
        @Override public String canonical() { return canonicalCompound(entries); }
    }

    public record IntArrayVal(int[] value) implements NbtValue {
        public IntArrayVal {
            value = value == null ? new int[0] : value.clone();
        }
        @Override public int tagId() { return 11; }
        @Override public String canonical() { return canonicalIntArray(value); }
        @Override public boolean equals(Object other) {
            return other instanceof IntArrayVal that && java.util.Arrays.equals(value, that.value);
        }
        @Override public int hashCode() { return java.util.Arrays.hashCode(value); }
        @Override public String toString() { return "IntArrayVal" + java.util.Arrays.toString(value); }
    }

    public record LongArrayVal(long[] value) implements NbtValue {
        public LongArrayVal {
            value = value == null ? new long[0] : value.clone();
        }
        @Override public int tagId() { return 12; }
        @Override public String canonical() { return canonicalLongArray(value); }
        @Override public boolean equals(Object other) {
            return other instanceof LongArrayVal that && java.util.Arrays.equals(value, that.value);
        }
        @Override public int hashCode() { return java.util.Arrays.hashCode(value); }
        @Override public String toString() { return "LongArrayVal" + java.util.Arrays.toString(value); }
    }

    // ---- canonical grammar ----

    public static String canonicalOf(NbtValue value) {
        Objects.requireNonNull(value, "value");
        return value.canonical();
    }

    public static String canonicalCompound(Map<String, NbtValue> entries) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        sb.append(canonicalPdcEntries(entries));
        sb.append('}');
        return sb.toString();
    }

    /** Entry concatenation without braces; this exact byte string is hashed for {@code pdcSha256}. */
    public static String canonicalPdcEntries(Map<String, NbtValue> entries) {
        if (entries == null || entries.isEmpty()) {
            return "";
        }
        List<String> keys = new ArrayList<>(entries.keySet());
        keys.sort(Comparator.comparing((String k) -> k.getBytes(StandardCharsets.UTF_8),
                SlotFingerprintSpec::compareUtf8Bytes));
        StringBuilder sb = new StringBuilder();
        for (String key : keys) {
            NbtValue value = entries.get(key);
            int keyBytes = key.getBytes(StandardCharsets.UTF_8).length;
            sb.append(keyBytes).append(':').append(key)
                    .append('=').append(value.tagId()).append(':')
                    .append(value.canonical()).append(';');
        }
        return sb.toString();
    }

    static int compareUtf8Bytes(byte[] a, byte[] b) {
        int common = Math.min(a.length, b.length);
        for (int i = 0; i < common; i++) {
            int cmp = Byte.compareUnsigned(a[i], b[i]);
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    public static String canonicalList(int elemTagId, List<NbtValue> values) {
        List<NbtValue> safe = values == null ? List.of() : values;
        if (safe.isEmpty()) {
            // Closed rule: an empty list always renders [0:0:] regardless of declared elem type.
            return "[0:0:]";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(elemTagId).append(':').append(safe.size()).append(':');
        for (int i = 0; i < safe.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(safe.get(i).canonical());
        }
        sb.append(']');
        return sb.toString();
    }

    public static String canonicalString(String value) {
        String safe = value == null ? "" : value;
        return safe.getBytes(StandardCharsets.UTF_8).length + ":" + safe;
    }

    public static String canonicalFloat(float value) {
        int bits;
        if (Float.isNaN(value)) {
            bits = 0x7fc00000;
        } else if (value == 0.0f) {
            bits = 0; // -0.0f normalizes to +0.0f
        } else {
            bits = Float.floatToRawIntBits(value);
        }
        return String.format(Locale.ROOT, "%08x", bits);
    }

    public static String canonicalDouble(double value) {
        long bits;
        if (Double.isNaN(value)) {
            bits = 0x7ff8000000000000L;
        } else if (value == 0.0d) {
            bits = 0L;
        } else {
            bits = Double.doubleToRawLongBits(value);
        }
        return String.format(Locale.ROOT, "%016x", bits);
    }

    public static String canonicalByteArray(byte[] value) {
        byte[] safe = value == null ? new byte[0] : value;
        return safe.length + ":" + HexFormat.of().formatHex(safe, 0, safe.length);
    }

    public static String canonicalIntArray(int[] value) {
        int[] safe = value == null ? new int[0] : value;
        StringBuilder sb = new StringBuilder();
        sb.append(safe.length).append(':');
        HexFormat hex = HexFormat.of();
        for (int v : safe) {
            sb.append(hex.formatHex(new byte[] {
                (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v}));
        }
        return sb.toString();
    }

    public static String canonicalLongArray(long[] value) {
        long[] safe = value == null ? new long[0] : value;
        StringBuilder sb = new StringBuilder();
        sb.append(safe.length).append(':');
        HexFormat hex = HexFormat.of();
        for (long v : safe) {
            byte[] bytes = new byte[8];
            for (int i = 0; i < 8; i++) {
                bytes[i] = (byte) (v >>> (56 - 8 * i));
            }
            sb.append(hex.formatHex(bytes));
        }
        return sb.toString();
    }

    public static String pdcSha256(Map<String, NbtValue> publicBukkitValues) {
        if (publicBukkitValues == null || publicBukkitValues.isEmpty()) {
            return EMPTY_PDC_SHA256;
        }
        return sha256Hex(canonicalPdcEntries(publicBukkitValues));
    }

    // ---- slot strings ----

    public static String slotCanonicalString(
            int slot, String itemId, int count, String ticketRarity, String ticketId,
            String pdcSha256) {
        String id = itemId == null ? "" : itemId.toLowerCase(Locale.ROOT);
        String rarity = ticketRarity == null ? "" : ticketRarity;
        String tid = ticketId == null ? "" : ticketId;
        String sha = pdcSha256 == null || pdcSha256.isBlank() ? EMPTY_PDC_SHA256 : pdcSha256;
        return slot + "|" + id + "|" + Math.max(0, count) + "|" + rarity + "|" + tid + "|" + sha;
    }

    public static String emptySlotString(int slot) {
        return slot + "|EMPTY|0|||" + EMPTY_PDC_SHA256;
    }

    /** Slot string from raw components (used by both memory and .dat paths). */
    public static String slotFingerprintFromParts(
            int slot, String itemId, int count,
            Map<String, NbtValue> publicBukkitValues) {
        if (itemId == null || itemId.isBlank() || count <= 0) {
            return emptySlotString(slot);
        }
        String rarity = ticketField(publicBukkitValues, TICKET_RARITY_KEY);
        String ticketId = ticketField(publicBukkitValues, TICKET_ID_KEY);
        return slotCanonicalString(slot, itemId, count, rarity, ticketId, pdcSha256(publicBukkitValues));
    }

    static String ticketField(Map<String, NbtValue> pdc, String key) {
        if (pdc == null || !pdc.containsKey(key)) {
            return "";
        }
        NbtValue value = pdc.get(key);
        if (value instanceof StringVal s) {
            return s.value();
        }
        return MALFORMED;
    }

    /** Memory-side slot fingerprint for one storage slot. */
    public static String fingerprintSlot(int slot, ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return emptySlotString(slot);
        }
        Map<String, NbtValue> pdc = publicBukkitValuesOf(stack);
        String itemId = stack.getType().getKey() == null
                ? stack.getType().name().toLowerCase(Locale.ROOT)
                : stack.getType().getKey().toString();
        return slotFingerprintFromParts(slot, itemId, stack.getAmount(), pdc);
    }

    /** 36 canonical slot strings; missing trailing slots are EMPTY. */
    public static List<String> slotFingerprints(ItemStack[] storageContents) {
        List<String> out = new ArrayList<>(STORAGE_SLOT_COUNT);
        for (int slot = 0; slot < STORAGE_SLOT_COUNT; slot++) {
            ItemStack stack =
                    storageContents != null && slot < storageContents.length
                            ? storageContents[slot]
                            : null;
            out.add(fingerprintSlot(slot, stack));
        }
        return List.copyOf(out);
    }

    public static List<String> slotFingerprints(List<ItemStack> storageContents) {
        if (storageContents == null) {
            return slotFingerprints((ItemStack[]) null);
        }
        return slotFingerprints(storageContents.toArray(new ItemStack[0]));
    }

    /** Overall inventory fingerprint: SHA-256 of slot strings joined by {@code \n}. */
    public static String inventoryFingerprint(List<String> slotCanonicals) {
        List<String> safe = slotCanonicals == null ? List.of() : slotCanonicals;
        return sha256Hex(String.join("\n", safe));
    }

    public static String inventoryFingerprint(ItemStack[] storageContents) {
        return inventoryFingerprint(slotFingerprints(storageContents));
    }

    /** Converts a memory PDC to canonical NBT values (tag ids mirror PublicBukkitValues). */
    public static Map<String, NbtValue> publicBukkitValuesOf(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Map.of();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Map.of();
        }
        return persistentDataToNbt(meta.getPersistentDataContainer());
    }

    public static Map<String, NbtValue> persistentDataToNbt(PersistentDataContainer pdc) {
        if (pdc == null) {
            return Map.of();
        }
        Map<String, NbtValue> out = new LinkedHashMap<>();
        for (org.bukkit.NamespacedKey key : pdc.getKeys()) {
            NbtValue value = readPdcValue(pdc, key);
            if (value != null) {
                out.put(key.toString(), value);
            }
        }
        return out;
    }

    private static NbtValue readPdcValue(PersistentDataContainer pdc, org.bukkit.NamespacedKey key) {
        try {
            if (pdc.has(key, PersistentDataType.STRING)) {
                String v = pdc.get(key, PersistentDataType.STRING);
                return v == null ? null : new StringVal(v);
            }
            if (pdc.has(key, PersistentDataType.INTEGER)) {
                Integer v = pdc.get(key, PersistentDataType.INTEGER);
                return v == null ? null : new IntVal(v);
            }
            if (pdc.has(key, PersistentDataType.LONG)) {
                Long v = pdc.get(key, PersistentDataType.LONG);
                return v == null ? null : new LongVal(v);
            }
            if (pdc.has(key, PersistentDataType.DOUBLE)) {
                Double v = pdc.get(key, PersistentDataType.DOUBLE);
                return v == null ? null : new DoubleVal(v);
            }
            if (pdc.has(key, PersistentDataType.FLOAT)) {
                Float v = pdc.get(key, PersistentDataType.FLOAT);
                return v == null ? null : new FloatVal(v);
            }
            if (pdc.has(key, PersistentDataType.SHORT)) {
                Short v = pdc.get(key, PersistentDataType.SHORT);
                return v == null ? null : new ShortVal(v);
            }
            if (pdc.has(key, PersistentDataType.BYTE_ARRAY)) {
                byte[] v = pdc.get(key, PersistentDataType.BYTE_ARRAY);
                return v == null ? null : new ByteArrayVal(v);
            }
            if (pdc.has(key, PersistentDataType.INTEGER_ARRAY)) {
                int[] v = pdc.get(key, PersistentDataType.INTEGER_ARRAY);
                return v == null ? null : new IntArrayVal(v);
            }
            if (pdc.has(key, PersistentDataType.LONG_ARRAY)) {
                long[] v = pdc.get(key, PersistentDataType.LONG_ARRAY);
                return v == null ? null : new LongArrayVal(v);
            }
            if (pdc.has(key, PersistentDataType.TAG_CONTAINER)) {
                PersistentDataContainer v = pdc.get(key, PersistentDataType.TAG_CONTAINER);
                return v == null ? null : new CompoundVal(persistentDataToNbt(v));
            }
            if (pdc.has(key, PersistentDataType.TAG_CONTAINER_ARRAY)) {
                PersistentDataContainer[] v = pdc.get(key, PersistentDataType.TAG_CONTAINER_ARRAY);
                if (v == null) {
                    return null;
                }
                List<NbtValue> items = new ArrayList<>(v.length);
                for (PersistentDataContainer c : v) {
                    items.add(new CompoundVal(persistentDataToNbt(c)));
                }
                return items.isEmpty()
                        ? new ListVal(0, List.of())
                        : new ListVal(10, items);
            }
            if (pdc.has(key, PersistentDataType.BOOLEAN)) {
                Boolean v = pdc.get(key, PersistentDataType.BOOLEAN);
                return v == null ? null : new ByteVal((byte) (v ? 1 : 0));
            }
            if (pdc.has(key, PersistentDataType.BYTE)) {
                Byte v = pdc.get(key, PersistentDataType.BYTE);
                return v == null ? null : new ByteVal(v);
            }
        } catch (RuntimeException ignored) {
            // Corrupt/foreign PDC entry types are surfaced by callers as malformed fingerprints;
            // never throw during fingerprinting.
            return new StringVal(MALFORMED);
        }
        return new StringVal(MALFORMED);
    }

    // ---- hashing ----

    public static String sha256Hex(String text) {
        return sha256Hex((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes == null ? new byte[0] : bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
