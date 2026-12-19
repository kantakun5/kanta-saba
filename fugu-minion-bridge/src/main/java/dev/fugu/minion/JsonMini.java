package dev.fugu.minion;

import java.util.LinkedHashMap;
import java.util.Map;

/** Minimal flat-JSON helpers for B-302 durable ledgers (no external JSON library on the bridge classpath). */
final class JsonMini {
    private JsonMini() {}

    static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    static String quote(String value) {
        return "\"" + escape(value) + "\"";
    }

    /** Small ordered JSON object builder for flat payloads. */
    static final class Obj {
        private final Map<String, String> fields = new LinkedHashMap<>();

        Obj put(String key, String value) {
            fields.put(key, value == null ? "null" : quote(value));
            return this;
        }

        Obj putLong(String key, long value) {
            fields.put(key, Long.toString(value));
            return this;
        }

        Obj putBool(String key, boolean value) {
            fields.put(key, value ? "true" : "false");
            return this;
        }

        Obj putNull(String key) {
            fields.put(key, "null");
            return this;
        }

        Obj putRaw(String key, String rawJson) {
            fields.put(key, rawJson);
            return this;
        }

        String build() {
            StringBuilder out = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, String> e : fields.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(quote(e.getKey())).append(':').append(e.getValue());
            }
            return out.append('}').toString();
        }
    }

    private static int findFieldColon(String json, String field) {
        if (json == null || field == null) {
            return -1;
        }
        String needle = "\"" + field + "\"";
        int from = 0;
        while (from < json.length()) {
            int idx = json.indexOf(needle, from);
            if (idx < 0) {
                return -1;
            }
            int cursor = idx + needle.length();
            while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
                cursor++;
            }
            if (cursor < json.length() && json.charAt(cursor) == ':') {
                return cursor;
            }
            from = idx + needle.length();
        }
        return -1;
    }

    static String extractString(String json, String field) {
        int colon = findFieldColon(json, field);
        if (colon < 0) {
            return null;
        }
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = q1 + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') {
                return out.toString();
            }
            if (c == '\\' && i + 1 < json.length()) {
                char nxt = json.charAt(++i);
                switch (nxt) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'u' -> {
                        if (i + 4 < json.length()) {
                            try {
                                out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                            } catch (NumberFormatException ex) {
                                return null;
                            }
                            i += 4;
                        }
                    }
                    default -> out.append(nxt);
                }
            } else {
                out.append(c);
            }
        }
        return null;
    }

    static Long extractLong(String json, String field) {
        String raw = extractRawScalar(json, field);
        if (raw == null) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static Integer extractInt(String json, String field) {
        Long v = extractLong(json, field);
        if (v == null || v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            return null;
        }
        return v.intValue();
    }

    static Boolean extractBool(String json, String field) {
        String raw = extractRawScalar(json, field);
        if (raw == null) {
            return null;
        }
        raw = raw.trim();
        if ("true".equals(raw)) {
            return Boolean.TRUE;
        }
        if ("false".equals(raw)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static String extractRawScalar(String json, String field) {
        int colon = findFieldColon(json, field);
        if (colon < 0) {
            return null;
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        int end = start;
        while (end < json.length() && ",}] \t\r\n".indexOf(json.charAt(end)) < 0) {
            end++;
        }
        return end > start ? json.substring(start, end) : null;
    }

    /** Extracts the raw JSON value (object/array/scalar) bound to {@code field}, respecting strings and nesting. */
    static String extractRawValue(String json, String field) {
        int colon = findFieldColon(json, field);
        if (colon < 0) {
            return null;
        }
        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        if (start >= json.length()) {
            return null;
        }
        char first = json.charAt(start);
        if (first == '"') {
            for (int i = start + 1; i < json.length(); i++) {
                char c = json.charAt(i);
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    return json.substring(start, i + 1);
                }
            }
            return null;
        }
        if (first == '{' || first == '[') {
            int depth = 0;
            boolean inString = false;
            for (int i = start; i < json.length(); i++) {
                char c = json.charAt(i);
                if (inString) {
                    if (c == '\\') {
                        i++;
                    } else if (c == '"') {
                        inString = false;
                    }
                } else if (c == '"') {
                    inString = true;
                } else if (c == '{' || c == '[') {
                    depth++;
                } else if (c == '}' || c == ']') {
                    depth--;
                    if (depth == 0) {
                        return json.substring(start, i + 1);
                    }
                }
            }
            return null;
        }
        return extractRawScalar(json, field);
    }
}
