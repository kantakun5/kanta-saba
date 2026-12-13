package dev.fugu.tv.core.protocol;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Zero-dependency strict RFC 8259 JSON parser/serializer for Fugu TV payloads.
 * Enforces strict UTF-8 ({@link CodingErrorAction#REPORT}), depth &lt;= 16, total
 * JSON values &lt;= 1024, string length &lt;= 4096, object keys per object &lt;= 128,
 * array length &lt;= 128, no duplicate keys, finite numbers only, no trailing data.
 */
public final class TvStrictJson {
    public static final int MAX_DEPTH = 16;
    public static final int MAX_TOTAL_ELEMENTS = 1024;
    public static final int MAX_STRING_LENGTH = 4096;
    public static final int MAX_OBJECT_KEYS = 128;
    public static final int MAX_ARRAY_SIZE = 128;
    /**
     * Total-value ceiling for offline document files (shared geometry contract /
     * resourcepack models) parsed through {@link #parseDocument(String)}. Wire
     * payloads always use {@link #parse(String)} with {@link #MAX_TOTAL_ELEMENTS};
     * every other strict rule (UTF-8, depth, string/key/array limits, duplicate
     * keys, finite numbers, trailing data) is identical for documents.
     */
    public static final int MAX_DOCUMENT_TOTAL_ELEMENTS = 16_384;

    private TvStrictJson() {
    }

    public static Object parse(String json) {
        if (json == null) {
            throw new IllegalArgumentException("JSON string must not be null");
        }
        Parser parser = new Parser(json);
        Object value = parser.parseValue(0);
        parser.skipWhitespace();
        if (parser.pos != parser.len) {
            throw new IllegalArgumentException("Trailing garbage at position " + parser.pos);
        }
        return value;
    }

    public static Object parseUtf8(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("JSON bytes must not be null");
        }
        return parse(decodeStrictUtf8(bytes));
    }

    /** Parses an offline JSON document (not a wire payload) with a raised total-value ceiling only. */
    public static Object parseDocument(String json) {
        if (json == null) {
            throw new IllegalArgumentException("JSON string must not be null");
        }
        Parser parser = new Parser(json, MAX_DOCUMENT_TOTAL_ELEMENTS);
        Object value = parser.parseValue(0);
        parser.skipWhitespace();
        if (parser.pos != parser.len) {
            throw new IllegalArgumentException("Trailing garbage at position " + parser.pos);
        }
        return value;
    }

    public static Object parseDocumentUtf8(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("JSON bytes must not be null");
        }
        return parseDocument(decodeStrictUtf8(bytes));
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseDocumentObjectUtf8(byte[] bytes) {
        Object parsed = parseDocumentUtf8(bytes);
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object at root");
        }
        return (Map<String, Object>) map;
    }

    public static Object parseBytes(byte[] bytes) {
        return parseUtf8(bytes);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        Object parsed = parse(json);
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object at root");
        }
        return (Map<String, Object>) map;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObjectUtf8(byte[] bytes) {
        Object parsed = parseUtf8(bytes);
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected JSON object at root");
        }
        return (Map<String, Object>) map;
    }

    public static String decodeStrictUtf8(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("JSON bytes must not be null");
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            CharBuffer chars = decoder.decode(ByteBuffer.wrap(bytes));
            return chars.toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Malformed UTF-8 input", e);
        }
    }

    public static String stringify(Object value) {
        StringBuilder sb = new StringBuilder(256);
        int[] count = {0};
        writeValue(sb, value, 0, count);
        return sb.toString();
    }

    public static String write(Object value) {
        return stringify(value);
    }

    public static String serialize(Object value) {
        return stringify(value);
    }

    public static byte[] stringifyUtf8(Object value) {
        return stringify(value).getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] writeUtf8(Object value) {
        return stringifyUtf8(value);
    }

    private static void writeValue(StringBuilder sb, Object value, int depth, int[] count) {
        if (++count[0] > MAX_TOTAL_ELEMENTS) {
            throw new IllegalArgumentException("JSON total element count exceeds " + MAX_TOTAL_ELEMENTS);
        }
        if (value == null) {
            sb.append("null");
            return;
        }
        if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
            return;
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            sb.append(((Number) value).longValue());
            return;
        }
        if (value instanceof Float f) {
            if (!Float.isFinite(f)) {
                throw new IllegalArgumentException("Cannot serialize non-finite float: " + f);
            }
            sb.append(f);
            return;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Cannot serialize non-finite double: " + d);
            }
            sb.append(d);
            return;
        }
        if (value instanceof String s) {
            if (s.length() > MAX_STRING_LENGTH) {
                throw new IllegalArgumentException("String exceeds max length " + MAX_STRING_LENGTH);
            }
            writeEscapedString(sb, s);
            return;
        }
        if (value instanceof Map<?, ?> map) {
            int nextDepth = depth + 1;
            if (nextDepth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            if (map.size() > MAX_OBJECT_KEYS) {
                throw new IllegalArgumentException("JSON object key count exceeds " + MAX_OBJECT_KEYS);
            }
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("JSON object keys must be strings");
                }
                if (key.length() > MAX_STRING_LENGTH) {
                    throw new IllegalArgumentException("String exceeds max length " + MAX_STRING_LENGTH);
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeEscapedString(sb, key);
                sb.append(':');
                writeValue(sb, entry.getValue(), nextDepth, count);
            }
            sb.append('}');
            return;
        }
        if (value instanceof Collection<?> col) {
            int nextDepth = depth + 1;
            if (nextDepth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            if (col.size() > MAX_ARRAY_SIZE) {
                throw new IllegalArgumentException("JSON array size exceeds " + MAX_ARRAY_SIZE);
            }
            sb.append('[');
            boolean first = true;
            for (Object item : col) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeValue(sb, item, nextDepth, count);
            }
            sb.append(']');
            return;
        }
        throw new IllegalArgumentException("Unsupported JSON value type: " + value.getClass().getName());
    }

    private static void writeEscapedString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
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

    public static String requireString(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException("Expected string for key '" + key + "'");
        }
        return s;
    }

    public static String optString(Map<String, Object> obj, String key, String defaultValue) {
        if (!obj.containsKey(key) || obj.get(key) == null) {
            return defaultValue;
        }
        return requireString(obj, key);
    }

    public static long requireLong(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (v instanceof Long l) {
            return l;
        }
        if (v instanceof Integer i) {
            return i.longValue();
        }
        if (v instanceof Double d && Double.isFinite(d) && d == Math.rint(d)
                && d >= -9223372036854775808.0d && d < 9223372036854775808.0d) {
            long converted = d.longValue();
            if ((double) converted == d) {
                return converted;
            }
        }
        throw new IllegalArgumentException("Expected integer for key '" + key + "'");
    }

    public static int requireInt(Map<String, Object> obj, String key) {
        long l = requireLong(obj, key);
        if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Integer out of 32-bit range for key '" + key + "'");
        }
        return (int) l;
    }

    public static double requireDouble(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Non-finite number for key '" + key + "'");
            }
            return d;
        }
        throw new IllegalArgumentException("Expected number for key '" + key + "'");
    }

    public static boolean requireBoolean(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (!(v instanceof Boolean b)) {
            throw new IllegalArgumentException("Expected boolean for key '" + key + "'");
        }
        return b;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> requireObject(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (!(v instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("Expected object for key '" + key + "'");
        }
        return (Map<String, Object>) m;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> requireArray(Map<String, Object> obj, String key) {
        Object v = obj.get(key);
        if (!(v instanceof List<?> list)) {
            throw new IllegalArgumentException("Expected array for key '" + key + "'");
        }
        return (List<Object>) list;
    }

    /** Rejects any key outside {@code allowedKeys}; used for strict frame schemas (unknown fields are refused). */
    public static void requireExactKeys(Map<String, Object> obj, String... allowedKeys) {
        java.util.Set<String> allowed = new java.util.HashSet<>(java.util.List.of(allowedKeys));
        for (String key : obj.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("Unknown JSON field: " + key);
            }
        }
    }

    private static final class Parser {
        private final String src;
        private final int len;
        private final int maxTotalElements;
        private int pos;
        private int elementCount;

        Parser(String src) {
            this(src, MAX_TOTAL_ELEMENTS);
        }

        Parser(String src, int maxTotalElements) {
            this.src = src;
            this.len = src.length();
            this.maxTotalElements = maxTotalElements;
        }

        Object parseValue(int depth) {
            if (++elementCount > maxTotalElements) {
                throw new IllegalArgumentException(
                        "JSON total element count exceeds " + maxTotalElements);
            }
            skipWhitespace();
            if (pos >= len) {
                throw new IllegalArgumentException("Unexpected end of JSON input");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected character at position " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            pos++;
            skipWhitespace();
            Map<String, Object> map = new LinkedHashMap<>();
            if (pos < len && src.charAt(pos) == '}') {
                pos++;
                return Collections.unmodifiableMap(map);
            }
            while (true) {
                skipWhitespace();
                if (pos >= len || src.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected object key string at position " + pos);
                }
                String key = parseString();
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("Duplicate JSON key: " + key);
                }
                if (map.size() >= MAX_OBJECT_KEYS) {
                    throw new IllegalArgumentException("JSON object key count exceeds " + MAX_OBJECT_KEYS);
                }
                skipWhitespace();
                if (pos >= len || src.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' after object key at position " + pos);
                }
                pos++;
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (pos >= len) {
                    throw new IllegalArgumentException("Unterminated JSON object");
                }
                char next = src.charAt(pos);
                if (next == '}') {
                    pos++;
                    return Collections.unmodifiableMap(map);
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or '}' in object at position " + pos);
                }
                pos++;
            }
        }

        private List<Object> parseArray(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            pos++;
            skipWhitespace();
            List<Object> list = new ArrayList<>();
            if (pos < len && src.charAt(pos) == ']') {
                pos++;
                return Collections.unmodifiableList(list);
            }
            while (true) {
                if (list.size() >= MAX_ARRAY_SIZE) {
                    throw new IllegalArgumentException("JSON array size exceeds " + MAX_ARRAY_SIZE);
                }
                list.add(parseValue(depth));
                skipWhitespace();
                if (pos >= len) {
                    throw new IllegalArgumentException("Unterminated JSON array");
                }
                char next = src.charAt(pos);
                if (next == ']') {
                    pos++;
                    return Collections.unmodifiableList(list);
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or ']' in array at position " + pos);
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
                if (c < 0x20) {
                    throw new IllegalArgumentException(
                            "Unescaped control character in string at position " + (pos - 1));
                }
                if (c == '\\') {
                    if (pos >= len) {
                        throw new IllegalArgumentException("Unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"' -> appendChecked(sb, '"');
                        case '\\' -> appendChecked(sb, '\\');
                        case '/' -> appendChecked(sb, '/');
                        case 'b' -> appendChecked(sb, '\b');
                        case 'f' -> appendChecked(sb, '\f');
                        case 'n' -> appendChecked(sb, '\n');
                        case 'r' -> appendChecked(sb, '\r');
                        case 't' -> appendChecked(sb, '\t');
                        case 'u' -> {
                            char u = parseHex4();
                            if (Character.isHighSurrogate(u)) {
                                if (pos + 6 > len || src.charAt(pos) != '\\' || src.charAt(pos + 1) != 'u') {
                                    throw new IllegalArgumentException("Unpaired high surrogate in JSON string");
                                }
                                pos += 2;
                                char low = parseHex4();
                                if (!Character.isLowSurrogate(low)) {
                                    throw new IllegalArgumentException("Invalid low surrogate in JSON string");
                                }
                                appendChecked(sb, u);
                                appendChecked(sb, low);
                            } else if (Character.isLowSurrogate(u)) {
                                throw new IllegalArgumentException("Unpaired low surrogate in JSON string");
                            } else {
                                appendChecked(sb, u);
                            }
                        }
                        default -> throw new IllegalArgumentException(
                                "Invalid escape at position " + (pos - 1));
                    }
                } else {
                    if (Character.isHighSurrogate(c)) {
                        if (pos >= len || !Character.isLowSurrogate(src.charAt(pos))) {
                            throw new IllegalArgumentException("Unpaired high surrogate in JSON string");
                        }
                        appendChecked(sb, c);
                        appendChecked(sb, src.charAt(pos++));
                    } else if (Character.isLowSurrogate(c)) {
                        throw new IllegalArgumentException("Unpaired low surrogate in JSON string");
                    } else {
                        appendChecked(sb, c);
                    }
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private static void appendChecked(StringBuilder sb, char c) {
            if (sb.length() >= MAX_STRING_LENGTH) {
                throw new IllegalArgumentException("JSON string exceeds max length " + MAX_STRING_LENGTH);
            }
            sb.append(c);
        }

        private char parseHex4() {
            if (pos + 4 > len) {
                throw new IllegalArgumentException("Incomplete unicode escape");
            }
            int code = 0;
            for (int i = 0; i < 4; i++) {
                char h = src.charAt(pos++);
                int digit = Character.digit(h, 16);
                if (digit < 0) {
                    throw new IllegalArgumentException("Invalid hex digit in unicode escape");
                }
                code = (code << 4) | digit;
            }
            return (char) code;
        }

        private Object parseLiteral(String expected, Object result) {
            if (pos + expected.length() > len || !src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("Invalid literal at position " + pos);
            }
            pos += expected.length();
            return result;
        }

        private Number parseNumber() {
            int start = pos;
            if (src.charAt(pos) == '-') {
                pos++;
                if (pos >= len) {
                    throw new IllegalArgumentException("Invalid number at position " + start);
                }
            }
            char first = src.charAt(pos);
            if (first == '0') {
                pos++;
                if (pos < len) {
                    char afterZero = src.charAt(pos);
                    if (afterZero >= '0' && afterZero <= '9') {
                        throw new IllegalArgumentException("Leading zeros not allowed in JSON number");
                    }
                }
            } else if (first >= '1' && first <= '9') {
                while (pos < len && isDigit(src.charAt(pos))) {
                    pos++;
                }
            } else {
                throw new IllegalArgumentException("Invalid number at position " + start);
            }
            boolean isFloat = false;
            if (pos < len && src.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                if (pos >= len || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("Expected digit after decimal point");
                }
                while (pos < len && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= len || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("Expected digit in exponent");
                }
                while (pos < len && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            if (!isFloat) {
                try {
                    return Long.parseLong(raw);
                } catch (NumberFormatException ignored) {
                    // fall through to finite double check
                }
            }
            double d;
            try {
                d = Double.parseDouble(raw);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid JSON number: " + raw, e);
            }
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Non-finite JSON number: " + raw);
            }
            return d;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        void skipWhitespace() {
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
}
