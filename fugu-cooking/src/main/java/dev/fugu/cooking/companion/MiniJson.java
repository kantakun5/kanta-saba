package dev.fugu.cooking.companion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Minimal dependency-free JSON parser/serializer for the B-240 wire protocol.
 * Parsed values are {@code Map<String,Object>}, {@code List<Object>}, {@code String},
 * {@code Long} (integers), {@code Double} (fractions/exponents), {@code Boolean} or {@code null}.
 */
public final class MiniJson {
    /** Maximum container nesting depth accepted by {@link Parser} (DoS guard). */
    public static final int MAX_DEPTH = 32;

    private MiniJson() {}

    public static Object parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("empty json");
        }
        Parser p = new Parser(text);
        Object v = p.parseValue();
        p.skipWs();
        if (!p.atEnd()) {
            throw new IllegalArgumentException("trailing characters in json");
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        Object v = parse(text);
        if (!(v instanceof Map)) {
            throw new IllegalArgumentException("json root is not an object");
        }
        return (Map<String, Object>) v;
    }

    public static String stringify(Object value) {
        StringBuilder sb = new StringBuilder();
        writeValue(sb, value);
        return sb.toString();
    }

    public static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        writeString(sb, s == null ? "" : s);
        return sb.toString();
    }

    private static void writeValue(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String s) {
            writeString(sb, s);
        } else if (v instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (v instanceof Number n) {
            writeNumber(sb, n);
        } else if (v instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeString(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeValue(sb, e.getValue());
            }
            sb.append('}');
        } else if (v instanceof Iterable<?> it) {
            sb.append('[');
            boolean first = true;
            for (Object item : it) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                writeValue(sb, item);
            }
            sb.append(']');
        } else {
            writeString(sb, String.valueOf(v));
        }
    }

    private static void writeNumber(StringBuilder sb, Number n) {
        if (n instanceof Double || n instanceof Float) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                sb.append("null");
                return;
            }
            if (d == Math.rint(d) && Math.abs(d) < 1.0e15) {
                sb.append(Long.toString((long) d));
            } else {
                sb.append(Double.toString(d));
            }
            return;
        }
        sb.append(n.toString());
    }

    private static void writeString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    // ----- typed accessors over parsed objects -----

    public static String getString(Map<String, Object> map, String key, String fallback) {
        if (map == null) {
            return fallback == null ? "" : fallback;
        }
        Object v = map.get(key);
        if (v instanceof String s) {
            return s;
        }
        // Non-String JSON values (number/boolean/object/array/null) never coerce: use the fallback.
        return fallback == null ? "" : fallback;
    }

    public static long getLong(Map<String, Object> map, String key, long fallback) {
        if (map == null) {
            return fallback;
        }
        Object v = map.get(key);
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (!Double.isFinite(d) || d != Math.rint(d)
                    || d < -9223372036854775808.0 || d >= 9223372036854775808.0) {
                return fallback;
            }
            return (long) d;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    public static int getInt(Map<String, Object> map, String key, int fallback) {
        long v = getLong(map, key, fallback);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            return fallback;
        }
        return (int) v;
    }

    public static boolean getBoolean(Map<String, Object> map, String key, boolean fallback) {
        if (map == null) {
            return fallback;
        }
        Object v = map.get(key);
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof String s) {
            return Boolean.parseBoolean(s.trim());
        }
        return fallback;
    }

    public static double getDouble(Map<String, Object> map, String key, double fallback) {
        if (map == null) {
            return fallback;
        }
        Object v = map.get(key);
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : fallback;
        }
        if (v instanceof String s) {
            try {
                double d = Double.parseDouble(s.trim());
                return Double.isFinite(d) ? d : fallback;
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> getList(Map<String, Object> map, String key) {
        if (map == null) {
            return List.of();
        }
        Object v = map.get(key);
        if (v instanceof List<?> list) {
            return (List<Object>) list;
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> getObject(Map<String, Object> map, String key) {
        if (map == null) {
            return Map.of();
        }
        Object v = map.get(key);
        if (v instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        return Map.of();
    }

    private static final class Parser {
        static final int MAX_DEPTH = MiniJson.MAX_DEPTH;

        private final String s;
        private int i;
        private int depth;

        Parser(String s) {
            this.s = s;
        }

        boolean atEnd() {
            return i >= s.length();
        }

        void skipWs() {
            // RFC 8259 whitespace only: space, tab, CR, LF.
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    i++;
                } else {
                    break;
                }
            }
        }

        Object parseValue() {
            skipWs();
            if (atEnd()) {
                throw new IllegalArgumentException("unexpected end of json");
            }
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> {
                    expect("true");
                    yield Boolean.TRUE;
                }
                case 'f' -> {
                    expect("false");
                    yield Boolean.FALSE;
                }
                case 'n' -> {
                    expect("null");
                    yield null;
                }
                default -> parseNumber();
            };
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, i)) {
                throw new IllegalArgumentException("invalid json literal at " + i);
            }
            i += literal.length();
        }

        private Map<String, Object> parseObject() {
            if (++depth > MAX_DEPTH) {
                throw new IllegalArgumentException("json nesting exceeds max depth " + MAX_DEPTH);
            }
            try {
            Map<String, Object> map = new LinkedHashMap<>();
            i++;
            skipWs();
            if (!atEnd() && s.charAt(i) == '}') {
                i++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                if (atEnd() || s.charAt(i) != ':') {
                    throw new IllegalArgumentException("expected ':' in object");
                }
                i++;
                Object v = parseValue();
                map.put(key, v);
                skipWs();
                if (atEnd()) {
                    throw new IllegalArgumentException("unterminated object");
                }
                char c = s.charAt(i);
                if (c == '}') {
                    i++;
                    return map;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected ',' in object");
                }
                i++;
            }
            } finally {
                depth--;
            }
        }

        private List<Object> parseArray() {
            if (++depth > MAX_DEPTH) {
                throw new IllegalArgumentException("json nesting exceeds max depth " + MAX_DEPTH);
            }
            try {
            List<Object> list = new ArrayList<>();
            i++;
            skipWs();
            if (!atEnd() && s.charAt(i) == ']') {
                i++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (atEnd()) {
                    throw new IllegalArgumentException("unterminated array");
                }
                char c = s.charAt(i);
                if (c == ']') {
                    i++;
                    return list;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected ',' in array");
                }
                i++;
            }
            } finally {
                depth--;
            }
        }

        private String parseString() {
            if (atEnd() || s.charAt(i) != '"') {
                throw new IllegalArgumentException("expected string at " + i);
            }
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (i >= s.length()) {
                        break;
                    }
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (i + 4 > s.length()) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            int code = 0;
                            for (int k = 0; k < 4; k++) {
                                char h = s.charAt(i + k);
                                int digit;
                                if (h >= '0' && h <= '9') {
                                    digit = h - '0';
                                } else if (h >= 'a' && h <= 'f') {
                                    digit = h - 'a' + 10;
                                } else if (h >= 'A' && h <= 'F') {
                                    digit = h - 'A' + 10;
                                } else {
                                    throw new IllegalArgumentException("bad unicode escape");
                                }
                                code = (code << 4) | digit;
                            }
                            i += 4;
                            sb.append((char) code);
                        }
                        default -> throw new IllegalArgumentException("bad escape: \\" + e);
                    }
                } else {
                    if (c < 0x20) {
                        throw new IllegalArgumentException("raw control character in json string");
                    }
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Object parseNumber() {
            // RFC 8259: number = [ minus ] int [ frac ] [ exp ]
            // int = zero / ( digit1-9 *DIGIT ), frac = '.' 1*DIGIT, exp = ('e'/'E') [minus/plus] 1*DIGIT
            int start = i;
            if (!atEnd() && s.charAt(i) == '-') {
                i++;
            }
            if (atEnd()) {
                throw new IllegalArgumentException("invalid json value at " + start);
            }
            char first = s.charAt(i);
            if (first == '0') {
                i++;
                if (!atEnd() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    throw new IllegalArgumentException("invalid number: leading zero");
                }
            } else if (first >= '1' && first <= '9') {
                while (!atEnd() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    i++;
                }
            } else {
                throw new IllegalArgumentException("invalid json value at " + start);
            }
            boolean fractionOrExponent = false;
            if (!atEnd() && s.charAt(i) == '.') {
                fractionOrExponent = true;
                i++;
                if (atEnd() || s.charAt(i) < '0' || s.charAt(i) > '9') {
                    throw new IllegalArgumentException("invalid number: digit required after '.'");
                }
                while (!atEnd() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    i++;
                }
            }
            if (!atEnd() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
                fractionOrExponent = true;
                i++;
                if (!atEnd() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
                    i++;
                }
                if (atEnd() || s.charAt(i) < '0' || s.charAt(i) > '9') {
                    throw new IllegalArgumentException("invalid number: digit required in exponent");
                }
                while (!atEnd() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    i++;
                }
            }
            String text = s.substring(start, i);
            try {
                if (!fractionOrExponent) {
                    return Long.parseLong(text);
                }
                double d = Double.parseDouble(text);
                if (!Double.isFinite(d)) {
                    throw new IllegalArgumentException("invalid number: non-finite value");
                }
                return d;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("invalid number", ex);
            }
        }
    }
}
