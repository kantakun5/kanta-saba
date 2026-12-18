package dev.fugu.paper.claim;

import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Canonical slot fingerprint shared by the live inventory and the authoritative {@code .dat}
 * image (B-238 design §3.4.4).
 *
 * <p>One tuple {@code (slotIndex, materialKey, amount, fuguClaimAttemptId, traderEquipmentKey,
 * boardSize, boardInstrument, dummyOriginId, customPdcFingerprintSha256)} is hashed with
 * {@link CanonicalJson} so the live {@link ItemStack} side ({@link #fromItemStack}) and the NBT
 * side ({@code PlayerdataNbtInspector}) produce byte-identical fingerprints for the same slot
 * image. Empty slots use a fixed empty tuple (material {@code ""}, amount {@code 0}).
 *
 * <p>{@code expectedSlotDeltas} are the changed slots only, encoded as canonical JSON
 * {@code [{"after":"<fp>","before":"<fp>","slot":3}, ...]} sorted by slot;
 * {@code expectedSlotDeltasSha256} ({@code sdh} in the receipt tuple) is the SHA-256 of that JSON
 * and is decided <em>before</em> {@code saveData()}, so it never references the saved-image hash.
 */
public final class CanonicalSlotFingerprint {
    private CanonicalSlotFingerprint() {}

    /** One slot's canonical identity tuple. Missing string fields are normalized to {@code ""}. */
    public record SlotTuple(
            int slotIndex,
            String materialKey,
            int amount,
            String fuguClaimAttemptId,
            String traderEquipmentKey,
            String boardSize,
            String boardInstrument,
            String dummyOriginId,
            String customPdcFingerprintSha256) {
        public SlotTuple {
            materialKey = materialKey == null ? "" : materialKey;
            fuguClaimAttemptId = fuguClaimAttemptId == null ? "" : fuguClaimAttemptId;
            traderEquipmentKey = traderEquipmentKey == null ? "" : traderEquipmentKey;
            boardSize = boardSize == null ? "" : boardSize;
            boardInstrument = boardInstrument == null ? "" : boardInstrument;
            dummyOriginId = dummyOriginId == null ? "" : dummyOriginId;
            customPdcFingerprintSha256 =
                    customPdcFingerprintSha256 == null ? "" : customPdcFingerprintSha256;
            if (amount < 0) {
                throw new IllegalArgumentException("amount must be >= 0");
            }
        }

        public static SlotTuple empty(int slotIndex) {
            return new SlotTuple(
                    slotIndex, "", 0, "", "", "", "", "", Sha256.hexOfUtf8(""));
        }

        public boolean isEmpty() {
            return amount <= 0 || materialKey.isEmpty();
        }

        Map<String, Object> toCanonicalMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("slot", (long) slotIndex);
            map.put("material", materialKey);
            map.put("amount", (long) amount);
            map.put("claim_attempt_id", fuguClaimAttemptId);
            map.put("trader_equipment", traderEquipmentKey);
            map.put("board_size", boardSize);
            map.put("board_instrument", boardInstrument);
            map.put("dummy_origin_id", dummyOriginId);
            map.put("custom_pdc_sha256", customPdcFingerprintSha256);
            return map;
        }
    }

    /** SHA-256 hex of the tuple's canonical JSON encoding. */
    public static String fingerprintHex(SlotTuple tuple) {
        Objects.requireNonNull(tuple, "tuple");
        return Sha256.hexOfUtf8(CanonicalJson.encode(tuple.toCanonicalMap()));
    }

    public static String emptyFingerprint(int slotIndex) {
        return fingerprintHex(SlotTuple.empty(slotIndex));
    }

    /**
     * Fingerprint of one live stack. A {@code null}/AIR stack is the empty tuple. PDC string
     * fields are read with their Bukkit types; a wrong-typed entry reads as {@code ""} here but is
     * still covered by {@code customPdcFingerprintSha256}, so corrupt identity cannot collide with
     * a clean empty field.
     */
    public static SlotTuple fromItemStack(int slotIndex, ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return SlotTuple.empty(slotIndex);
        }
        Map<String, String> pdcStrings = Map.of();
        String customPdcSha = Sha256.hexOfUtf8("");
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdcStrings = snapshotStrings(pdc);
            customPdcSha = customPdcFingerprintSha256(snapshotScalars(pdc));
        }
        String materialKey = stack.getType().getKey().toString();
        return new SlotTuple(
                slotIndex,
                materialKey,
                stack.getAmount(),
                pdcStrings.getOrDefault("fugu:claim_attempt_id", ""),
                pdcStrings.getOrDefault("fugu:trader_equipment", ""),
                pdcStrings.getOrDefault("fugumarket:board_item_size", ""),
                pdcStrings.getOrDefault("fugumarket:board_item_instrument", ""),
                pdcStrings.getOrDefault("fugucombat:dummy_origin_id", ""),
                customPdcSha);
    }

    public static String fingerprintOfStack(int slotIndex, ItemStack stack) {
        return fingerprintHex(fromItemStack(slotIndex, stack));
    }

    /** Fingerprints for every slot of a storage array (index = slot). */
    public static Map<Integer, String> fingerprintsOfStorage(ItemStack[] storage) {
        Map<Integer, String> out = new LinkedHashMap<>();
        if (storage == null) {
            return out;
        }
        for (int i = 0; i < storage.length; i++) {
            out.put(i, fingerprintOfStack(i, storage[i]));
        }
        return out;
    }

    /**
     * Canonical JSON of the changed slots between two fingerprint maps, sorted by slot. Slots
     * present on only one side compare against that side's empty fingerprint.
     */
    public static String deltasJson(Map<Integer, String> before, Map<Integer, String> after) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        TreeMap<Integer, String> slots = new TreeMap<>();
        slots.putAll(before);
        slots.putAll(after);
        List<Object> deltas = new ArrayList<>();
        for (Map.Entry<Integer, String> e : slots.entrySet()) {
            int slot = e.getKey();
            String b = before.getOrDefault(slot, emptyFingerprint(slot));
            String a = after.getOrDefault(slot, emptyFingerprint(slot));
            if (!b.equals(a)) {
                Map<String, Object> delta = new LinkedHashMap<>();
                delta.put("slot", (long) slot);
                delta.put("before", b);
                delta.put("after", a);
                deltas.add(delta);
            }
        }
        return CanonicalJson.encode(deltas);
    }

    /** {@code expectedSlotDeltasSha256} ({@code sdh}): SHA-256 of {@link #deltasJson}. */
    public static String deltasSha256(String deltasJson) {
        Objects.requireNonNull(deltasJson, "deltasJson");
        return Sha256.hexOfUtf8(deltasJson);
    }

    /** After-image fingerprints keyed by slot, parsed back from {@link #deltasJson} output. */
    public static Map<Integer, String> parseDeltasAfter(String deltasJson) {
        Map<Integer, String> out = new LinkedHashMap<>();
        if (deltasJson == null || deltasJson.isBlank() || "[]".equals(deltasJson.trim())) {
            return out;
        }
        int cursor = 0;
        while (true) {
            int open = deltasJson.indexOf('{', cursor);
            if (open < 0) {
                break;
            }
            int close = matchingBrace(deltasJson, open);
            if (close < 0) {
                break;
            }
            String object = deltasJson.substring(open, close + 1);
            Long slot = longField(object, "slot");
            String after = stringField(object, "after");
            if (slot != null && after != null) {
                out.put(slot.intValue(), after);
            }
            cursor = close + 1;
        }
        return out;
    }

    /**
     * Canonical {@code slot=fp;slot=fp} string (slots ascending) used as the
     * {@code afterSlotFingerprints} input of the world-chunk save proof (design §7.3).
     */
    public static String canonicalSlotFingerprintsString(Map<Integer, String> fingerprints) {
        Objects.requireNonNull(fingerprints, "fingerprints");
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, String> e : new TreeMap<>(fingerprints).entrySet()) {
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /**
     * SHA-256 over every PDC entry as {@code key=scalar} lines sorted by key. The same scalar
     * rendering is used on the NBT side (byte {@code 1} → {@code "1"}, long → decimal), which is
     * what makes live and {@code .dat} fingerprints comparable.
     */
    public static String customPdcFingerprintSha256(Map<String, String> scalarByNamespacedKey) {
        if (scalarByNamespacedKey == null || scalarByNamespacedKey.isEmpty()) {
            return Sha256.hexOfUtf8("");
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(scalarByNamespacedKey).entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue() == null ? "" : e.getValue()).append('\n');
        }
        return Sha256.hexOfUtf8(sb.toString());
    }

    static Map<String, String> snapshotStrings(PersistentDataContainer pdc) {
        Map<String, String> out = new LinkedHashMap<>();
        if (pdc == null) {
            return out;
        }
        pdc.getKeys().forEach(key -> {
            if (pdc.has(key, PersistentDataType.STRING)) {
                String value = pdc.get(key, PersistentDataType.STRING);
                if (value != null) {
                    out.put(key.toString(), value);
                }
            }
        });
        return out;
    }

    static Map<String, String> snapshotScalars(PersistentDataContainer pdc) {
        Map<String, String> out = new LinkedHashMap<>();
        if (pdc == null) {
            return out;
        }
        pdc.getKeys().forEach(key -> {
            String value = readScalar(pdc, key);
            if (value != null) {
                out.put(key.toString(), value);
            }
        });
        return out;
    }

    private static String readScalar(PersistentDataContainer pdc, org.bukkit.NamespacedKey key) {
        if (pdc.has(key, PersistentDataType.STRING)) {
            String s = pdc.get(key, PersistentDataType.STRING);
            if (s != null) {
                return s;
            }
        }
        if (pdc.has(key, PersistentDataType.BYTE)) {
            Byte b = pdc.get(key, PersistentDataType.BYTE);
            if (b != null) {
                return Byte.toString(b);
            }
        }
        if (pdc.has(key, PersistentDataType.SHORT)) {
            Short sh = pdc.get(key, PersistentDataType.SHORT);
            if (sh != null) {
                return Short.toString(sh);
            }
        }
        if (pdc.has(key, PersistentDataType.INTEGER)) {
            Integer i = pdc.get(key, PersistentDataType.INTEGER);
            if (i != null) {
                return Integer.toString(i);
            }
        }
        if (pdc.has(key, PersistentDataType.LONG)) {
            Long l = pdc.get(key, PersistentDataType.LONG);
            if (l != null) {
                return Long.toString(l);
            }
        }
        if (pdc.has(key, PersistentDataType.FLOAT)) {
            Float f = pdc.get(key, PersistentDataType.FLOAT);
            if (f != null) {
                return Float.toString(f);
            }
        }
        if (pdc.has(key, PersistentDataType.DOUBLE)) {
            Double d = pdc.get(key, PersistentDataType.DOUBLE);
            if (d != null) {
                return Double.toString(d);
            }
        }
        return key.getKey().toLowerCase(Locale.ROOT);
    }

    private static int matchingBrace(String text, int open) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String stringField(String json, String field) {
        int colon = fieldColon(json, field);
        if (colon < 0) {
            return null;
        }
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) {
            return null;
        }
        int q2 = json.indexOf('"', q1 + 1);
        return q2 < 0 ? null : json.substring(q1 + 1, q2);
    }

    private static Long longField(String json, String field) {
        int colon = fieldColon(json, field);
        if (colon < 0) {
            return null;
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        int end = start;
        if (end < json.length() && json.charAt(end) == '-') {
            end++;
        }
        int digits = end;
        while (end < json.length() && Character.isDigit(json.charAt(end))) {
            end++;
        }
        if (end == digits) {
            return null;
        }
        try {
            return Long.parseLong(json.substring(start, end));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int fieldColon(String json, String field) {
        String needle = "\"" + field + "\"";
        int from = 0;
        while (from < json.length()) {
            int i = json.indexOf(needle, from);
            if (i < 0) {
                return -1;
            }
            int cursor = i + needle.length();
            while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
                cursor++;
            }
            if (cursor < json.length() && json.charAt(cursor) == ':') {
                return cursor;
            }
            from = i + needle.length();
        }
        return -1;
    }

    private static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    /** Material key helper: {@code minecraft:air} for null/AIR stacks. */
    static String materialKeyOf(Material material) {
        return material == null ? "minecraft:air" : material.getKey().toString();
    }
}
