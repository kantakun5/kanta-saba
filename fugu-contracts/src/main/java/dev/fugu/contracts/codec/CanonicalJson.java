package dev.fugu.contracts.codec;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministic JSON encoder: sorted object keys, no insignificant whitespace, UTF-8 safe escapes.
 */
public final class CanonicalJson {
    private CanonicalJson() {}

    public static String encode(Object value) {
        StringBuilder sb = new StringBuilder();
        write(sb, value);
        return sb.toString();
    }

    public static String encodeAndHashHex(Object value) {
        return Sha256.hexOfUtf8(encode(value));
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
            return;
        }
        if (value instanceof String s) {
            writeString(sb, s);
            return;
        }
        if (value instanceof Boolean b) {
            sb.append(b.booleanValue());
            return;
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            sb.append(((Number) value).longValue());
            return;
        }
        if (value instanceof Float || value instanceof Double || value instanceof BigDecimal) {
            throw new IllegalArgumentException("floating values are not allowed in canonical JSON");
        }
        if (value instanceof Enum<?> e) {
            writeString(sb, e.name());
            return;
        }
        if (value instanceof Map<?, ?> map) {
            writeObject(sb, (Map<String, ?>) castStringKeyedMap(map));
            return;
        }
        if (value instanceof Collection<?> collection) {
            writeArray(sb, collection);
            return;
        }
        if (value.getClass().isArray()) {
            throw new IllegalArgumentException("arrays must be Collections for canonical JSON");
        }
        throw new IllegalArgumentException("unsupported canonical JSON type: " + value.getClass().getName());
    }

    private static Map<String, ?> castStringKeyedMap(Map<?, ?> map) {
        TreeMap<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("object keys must be strings");
            }
            sorted.put(key, entry.getValue());
        }
        return sorted;
    }

    private static void writeObject(StringBuilder sb, Map<String, ?> map) {
        sb.append('{');
        boolean first = true;
        for (Map.Entry<String, ?> entry : map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            writeString(sb, entry.getKey());
            sb.append(':');
            write(sb, entry.getValue());
        }
        sb.append('}');
    }

    private static void writeArray(StringBuilder sb, Collection<?> collection) {
        sb.append('[');
        boolean first = true;
        List<?> list = collection instanceof List<?> l ? l : new ArrayList<>(collection);
        for (Object item : list) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            write(sb, item);
        }
        sb.append(']');
    }

    private static void writeString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
