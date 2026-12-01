package dev.fugu.jukebox.ingest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded RFC 8259 JSON parser for external tool/API outputs (yt-dlp --dump-json,
 * iTunes Search API, MusicBrainz v2) whose payloads may legitimately contain >128 array
 * elements (e.g., yt-dlp formats/captions) or >4096-char descriptions while still
 * enforcing strict memory and nesting caps.
 */
public final class ExternalJsonParser {
    private static final int MAX_DEPTH = 32;
    private static final int MAX_STRING_LENGTH = 65_536;
    private static final int MAX_ARRAY_SIZE = 4_096;
    private static final int MAX_OBJECT_KEYS = 1_024;
    private static final int MAX_INPUT_CHARS = 4 * 1024 * 1024;

    private final String src;
    private final int len;
    private int pos;

    private ExternalJsonParser(String src) {
        this.src = src;
        this.len = src.length();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        Object parsed = parse(json);
        if (!(parsed instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        return (Map<String, Object>) m;
    }

    public static Object parse(String json) {
        if (json == null || json.length() > MAX_INPUT_CHARS) {
            throw new IllegalArgumentException("JSON input null or exceeds max size");
        }
        ExternalJsonParser p = new ExternalJsonParser(json);
        Object v = p.parseValue(0);
        p.skipWs();
        if (p.pos != p.len) {
            throw new IllegalArgumentException("Trailing data at " + p.pos);
        }
        return v;
    }

    public static String optString(Map<String, Object> m, String key, String def) {
        if (m == null) return def;
        Object v = m.get(key);
        return v instanceof String s ? s : def;
    }

    public static double optDouble(Map<String, Object> m, String key, double def) {
        if (m == null) return def;
        Object v = m.get(key);
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : def;
        }
        return def;
    }

    public static int optInt(Map<String, Object> m, String key, int def) {
        if (m == null) return def;
        Object v = m.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        return def;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> optList(Map<String, Object> m, String key) {
        if (m == null) return List.of();
        Object v = m.get(key);
        return v instanceof List<?> l ? (List<Object>) l : List.of();
    }

    private Object parseValue(int depth) {
        skipWs();
        if (pos >= len) {
            throw new IllegalArgumentException("Unexpected EOF");
        }
        char c = src.charAt(pos);
        return switch (c) {
            case '{' -> parseObjectInternal(depth + 1);
            case '[' -> parseArrayInternal(depth + 1);
            case '"' -> parseString();
            case 't' -> parseLiteral("true", Boolean.TRUE);
            case 'f' -> parseLiteral("false", Boolean.FALSE);
            case 'n' -> parseLiteral("null", null);
            default -> {
                if (c == '-' || (c >= '0' && c <= '9')) {
                    yield parseNumber();
                }
                throw new IllegalArgumentException("Unexpected char '" + c + "' at " + pos);
            }
        };
    }

    private Map<String, Object> parseObjectInternal(int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("JSON depth exceeded");
        }
        pos++;
        skipWs();
        Map<String, Object> map = new LinkedHashMap<>();
        if (pos < len && src.charAt(pos) == '}') {
            pos++;
            return map;
        }
        while (true) {
            skipWs();
            if (pos >= len || src.charAt(pos) != '"') {
                throw new IllegalArgumentException("Expected key at " + pos);
            }
            String key = parseString();
            skipWs();
            if (pos >= len || src.charAt(pos) != ':') {
                throw new IllegalArgumentException("Expected ':' at " + pos);
            }
            pos++;
            Object val = parseValue(depth);
            if (map.size() < MAX_OBJECT_KEYS) {
                map.put(key, val);
            }
            skipWs();
            if (pos >= len) {
                throw new IllegalArgumentException("Unterminated object");
            }
            char next = src.charAt(pos);
            if (next == '}') {
                pos++;
                return map;
            }
            if (next != ',') {
                throw new IllegalArgumentException("Expected ',' or '}' at " + pos);
            }
            pos++;
        }
    }

    private List<Object> parseArrayInternal(int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("JSON depth exceeded");
        }
        pos++;
        skipWs();
        List<Object> list = new ArrayList<>();
        if (pos < len && src.charAt(pos) == ']') {
            pos++;
            return list;
        }
        while (true) {
            Object val = parseValue(depth);
            if (list.size() < MAX_ARRAY_SIZE) {
                list.add(val);
            }
            skipWs();
            if (pos >= len) {
                throw new IllegalArgumentException("Unterminated array");
            }
            char next = src.charAt(pos);
            if (next == ']') {
                pos++;
                return list;
            }
            if (next != ',') {
                throw new IllegalArgumentException("Expected ',' or ']' at " + pos);
            }
            pos++;
        }
    }

    private String parseString() {
        pos++;
        StringBuilder sb = new StringBuilder();
        while (pos < len) {
            char c = src.charAt(pos++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\') {
                if (pos >= len) throw new IllegalArgumentException("Unterminated escape");
                char esc = src.charAt(pos++);
                char out = switch (esc) {
                    case '"' -> '"';
                    case '\\' -> '\\';
                    case '/' -> '/';
                    case 'b' -> '\b';
                    case 'f' -> '\f';
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case 'u' -> parseHex4();
                    default -> throw new IllegalArgumentException("Bad escape");
                };
                if (sb.length() < MAX_STRING_LENGTH) {
                    sb.append(out);
                }
            } else if (sb.length() < MAX_STRING_LENGTH) {
                sb.append(c);
            }
        }
        throw new IllegalArgumentException("Unterminated string");
    }

    private char parseHex4() {
        if (pos + 4 > len) throw new IllegalArgumentException("Incomplete unicode escape");
        int v = Integer.parseInt(src.substring(pos, pos + 4), 16);
        pos += 4;
        return (char) v;
    }

    private Object parseLiteral(String expected, Object value) {
        if (pos + expected.length() > len || !src.startsWith(expected, pos)) {
            throw new IllegalArgumentException("Invalid literal at " + pos);
        }
        pos += expected.length();
        return value;
    }

    private Number parseNumber() {
        int start = pos;
        if (src.charAt(pos) == '-') pos++;
        while (pos < len && isDigit(src.charAt(pos))) pos++;
        boolean flt = false;
        if (pos < len && src.charAt(pos) == '.') {
            flt = true;
            pos++;
            while (pos < len && isDigit(src.charAt(pos))) pos++;
        }
        if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
            flt = true;
            pos++;
            if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
            while (pos < len && isDigit(src.charAt(pos))) pos++;
        }
        String raw = src.substring(start, pos);
        if (!flt) {
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException ignored) {
            }
        }
        double d = Double.parseDouble(raw);
        if (!Double.isFinite(d)) throw new IllegalArgumentException("Non-finite number");
        return d;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private void skipWs() {
        while (pos < len) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                pos++;
            } else {
                break;
            }
        }
    }
}
