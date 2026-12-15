package dev.fugu.contracts.blocks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict map extraction helpers shared by the V2 wire codecs in this package.
 * Mirrors the private helpers of {@link BlockWireMessages} so both generations reject
 * unknown keys, wrong types and out-of-range integers identically (fail-closed).
 */
final class BlockWireJsonSupport {
    private BlockWireJsonSupport() {}

    static void requireExactKeys(Map<String, Object> map, Set<String> required, Set<String> allowed) {
        for (String key : map.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("unknown wire key: " + key);
            }
        }
        for (String key : required) {
            if (!map.containsKey(key) || map.get(key) == null) {
                throw new IllegalArgumentException("missing required wire key: " + key);
            }
        }
    }

    static void requireNoKeys(Map<String, Object> map, Set<String> forbidden) {
        for (String key : forbidden) {
            if (map.containsKey(key)) {
                throw new IllegalArgumentException("forbidden wire key for this schema: " + key);
            }
        }
    }

    static String reqString(Map<String, Object> map, String key, int maxBytes) {
        Object v = map.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("missing/invalid string field: " + key);
        }
        BlockWireProtocol.validateUtf8ByteLength(s, maxBytes, key);
        return s;
    }

    static String optString(Map<String, Object> map, String key, int maxBytes) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return reqString(map, key, maxBytes);
    }

    static long reqLong(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Long l)) {
            throw new IllegalArgumentException("missing/invalid integer field: " + key);
        }
        return l;
    }

    static Long optLongBoxed(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return reqLong(map, key);
    }

    static int reqInt(Map<String, Object> map, String key) {
        long v = reqLong(map, key);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("integer field out of int range: " + key);
        }
        return (int) v;
    }

    static Integer optInt(Map<String, Object> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) {
            return null;
        }
        return reqInt(map, key);
    }

    static boolean reqBool(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (!(v instanceof Boolean b)) {
            throw new IllegalArgumentException("missing/invalid boolean field: " + key);
        }
        return b;
    }

    static List<Object> reqList(Map<String, Object> map, String key, int maxCount) {
        Object v = map.get(key);
        if (!(v instanceof List<?> list)) {
            throw new IllegalArgumentException("missing/invalid array field: " + key);
        }
        if (list.size() > maxCount) {
            throw new IllegalArgumentException(key + " exceeds count cap " + maxCount + ": " + list.size());
        }
        @SuppressWarnings("unchecked")
        List<Object> out = (List<Object>) list;
        return out;
    }

    static Map<String, Object> reqObject(Object raw, Set<String> allowedKeys) {
        if (!(raw instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("expected JSON object entry");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) m;
        for (String key : map.keySet()) {
            if (!allowedKeys.contains(key)) {
                throw new IllegalArgumentException("unknown wire key: " + key);
            }
        }
        return map;
    }

    static void putIfNonNull(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    static Map<String, Object> newMap() {
        return new LinkedHashMap<>();
    }

    static List<Object> stringsToObjects(List<String> values) {
        return new ArrayList<>(values);
    }

    // ----- Field validators (same rules as BlockWireMessages, package-private reuse) -----

    static void requireToken(String value, int maxBytes, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must be non-blank");
        }
        BlockWireProtocol.validateUtf8ByteLength(value, maxBytes, field);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(field + " must not contain whitespace/control chars");
            }
        }
    }

    static void requireNoPipe(String value, String field) {
        if (value != null && value.contains("|")) {
            throw new IllegalArgumentException(field + " must not contain '|'");
        }
    }

    static void requireSha(String value) {
        if (!CustomBlockContract.isValidSha256(value)) {
            throw new IllegalArgumentException("invalid sha256: " + value);
        }
    }

    static void requireBlockDefId(String value) {
        if (!CustomBlockContract.isValidBlockDefId(value)) {
            throw new IllegalArgumentException("invalid blockDefId: " + value);
        }
    }

    static void requireWorldKey(String value) {
        if (value == null || value.isBlank()
                || BlockWireProtocol.utf8Length(value) > BlockWireProtocol.MAX_WORLD_KEY_BYTES
                || !value.contains(":")) {
            throw new IllegalArgumentException("invalid worldKey: " + value);
        }
    }

    static void requireInChunk(int x, int z, int chunkX, int chunkZ) {
        if (Math.floorDiv(x, 16) != chunkX || Math.floorDiv(z, 16) != chunkZ) {
            throw new IllegalArgumentException(
                    "block (" + x + "," + z + ") is outside chunk (" + chunkX + "," + chunkZ + ")");
        }
    }
}
