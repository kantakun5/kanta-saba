package dev.fugu.blockgen.worker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict JSON parser/writer for the Worker HTTP + AI bridge boundary.
 * Rejects duplicate keys, non-finite numbers, lone surrogates and trailing data.
 * Numbers without fraction/exponent are {@link Long}; others are {@link Double}.
 */
final class StrictJson {
    private static final int MAX_DEPTH = 48;

    private StrictJson() {}

    static Object parse(String json) {
        if (json == null) {
            throw new IllegalArgumentException("json must not be null");
        }
        Parser p = new Parser(json);
        p.skipWs();
        Object v = p.parseValue(0);
        p.skipWs();
        if (!p.atEnd()) {
            throw new IllegalArgumentException("trailing json data");
        }
        return v;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parseObject(String json) {
        Object v = parse(json);
        if (!(v instanceof Map)) {
            throw new IllegalArgumentException("json object required");
        }
        return (Map<String, Object>) v;
    }

    static String stringify(Object value) {
        StringBuilder sb = new StringBuilder();
        writeValue(sb, value);
        return sb.toString();
    }

    static void writeValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String s) {
            writeString(sb, s);
        } else if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (value instanceof Number n) {
            sb.append(n.toString());
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeString(sb, String.valueOf(e.getKey()));
                sb.append(':');
                writeValue(sb, e.getValue());
            }
            sb.append('}');
        } else if (value instanceof Iterable<?> it) {
            sb.append('[');
            boolean first = true;
            for (Object item : it) {
                if (!first) sb.append(',');
                first = false;
                writeValue(sb, item);
            }
            sb.append(']');
        } else {
            throw new IllegalArgumentException("unsupported json value type");
        }
    }

    static void writeString(StringBuilder sb, String s) {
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
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    static String quote(String s) {
        StringBuilder sb = new StringBuilder();
        writeString(sb, s);
        return sb.toString();
    }

    // ----- typed helpers (fail-closed, values never echoed in messages) -----

    static Map<String, Object> asObject(Object v, String field) {
        if (!(v instanceof Map)) {
            throw new IllegalArgumentException(field + " must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> m = (Map<String, Object>) v;
        return m;
    }

    static List<Object> asArray(Object v, String field) {
        if (!(v instanceof List)) {
            throw new IllegalArgumentException(field + " must be an array");
        }
        @SuppressWarnings("unchecked")
        List<Object> l = (List<Object>) v;
        return l;
    }

    static String asString(Object v, String field) {
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return s;
    }

    static String optString(Map<String, Object> m, String field) {
        Object v = m.get(field);
        if (v == null) return null;
        return asString(v, field);
    }

    static long asLong(Object v, String field) {
        if (v instanceof Long l) return l;
        throw new IllegalArgumentException(field + " must be an integer");
    }

    static int asInt(Object v, String field) {
        long l = asLong(v, field);
        if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " out of range");
        }
        return (int) l;
    }

    static double asDouble(Object v, String field) {
        if (v instanceof Double d) {
            if (d.isNaN() || d.isInfinite()) throw new IllegalArgumentException(field + " must be finite");
            return d;
        }
        if (v instanceof Long l) return l.doubleValue();
        throw new IllegalArgumentException(field + " must be a number");
    }

    static boolean asBool(Object v, String field) {
        if (!(v instanceof Boolean b)) {
            throw new IllegalArgumentException(field + " must be a boolean");
        }
        return b;
    }

    static void rejectUnknownKeys(Map<String, Object> m, java.util.Set<String> allowed) {
        for (String k : m.keySet()) {
            if (!allowed.contains(k)) {
                throw new IllegalArgumentException("unknown key");
            }
        }
    }

    static Object required(Map<String, Object> m, String field) {
        if (!m.containsKey(field) || m.get(field) == null) {
            throw new IllegalArgumentException("missing field");
        }
        return m.get(field);
    }

    private static final class Parser {
        private final String input;
        private int pos;

        Parser(String input) { this.input = input; }
        boolean atEnd() { return pos >= input.length(); }

        void skipWs() {
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++; else break;
            }
        }

        Object parseValue(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalArgumentException("json too deep");
            if (atEnd()) throw new IllegalArgumentException("unexpected end of json");
            char c = input.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth);
                case '[' -> parseArray(depth);
                case '"' -> parseString();
                case 't' -> { expect("true"); yield Boolean.TRUE; }
                case 'f' -> { expect("false"); yield Boolean.FALSE; }
                case 'n' -> { expect("null"); yield null; }
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject(int depth) {
            expectChar('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (!atEnd() && input.charAt(pos) == '}') { pos++; return map; }
            while (true) {
                skipWs();
                String key = parseString();
                if (map.containsKey(key)) throw new IllegalArgumentException("duplicate key");
                skipWs();
                expectChar(':');
                skipWs();
                map.put(key, parseValue(depth + 1));
                skipWs();
                if (atEnd()) throw new IllegalArgumentException("unterminated object");
                char n = input.charAt(pos);
                if (n == '}') { pos++; return map; }
                if (n != ',') throw new IllegalArgumentException("expected ',' or '}'");
                pos++;
            }
        }

        private List<Object> parseArray(int depth) {
            expectChar('[');
            List<Object> list = new ArrayList<>();
            skipWs();
            if (!atEnd() && input.charAt(pos) == ']') { pos++; return list; }
            while (true) {
                skipWs();
                list.add(parseValue(depth + 1));
                skipWs();
                if (atEnd()) throw new IllegalArgumentException("unterminated array");
                char n = input.charAt(pos);
                if (n == ']') { pos++; return list; }
                if (n != ',') throw new IllegalArgumentException("expected ',' or ']'");
                pos++;
            }
        }

        private String parseString() {
            expectChar('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (atEnd()) throw new IllegalArgumentException("unterminated string");
                char c = input.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c < 0x20) throw new IllegalArgumentException("control character in string");
                if (c == '\\') {
                    sb.append(parseEscape());
                } else if (Character.isHighSurrogate(c)) {
                    if (atEnd() || !Character.isLowSurrogate(input.charAt(pos))) {
                        throw new IllegalArgumentException("lone surrogate");
                    }
                    sb.append(c).append(input.charAt(pos++));
                } else if (Character.isLowSurrogate(c)) {
                    throw new IllegalArgumentException("lone surrogate");
                } else {
                    sb.append(c);
                }
            }
        }

        private String parseEscape() {
            if (atEnd()) throw new IllegalArgumentException("unterminated escape");
            char e = input.charAt(pos++);
            return switch (e) {
                case '"' -> "\"";
                case '\\' -> "\\";
                case '/' -> "/";
                case 'b' -> "\b";
                case 'f' -> "\f";
                case 'n' -> "\n";
                case 'r' -> "\r";
                case 't' -> "\t";
                case 'u' -> parseUnicode();
                default -> throw new IllegalArgumentException("invalid escape");
            };
        }

        private String parseUnicode() {
            int first = readHex4();
            if (Character.isHighSurrogate((char) first)) {
                if (pos + 1 >= input.length() || input.charAt(pos) != '\\' || input.charAt(pos + 1) != 'u') {
                    throw new IllegalArgumentException("lone surrogate");
                }
                pos += 2;
                int second = readHex4();
                if (!Character.isLowSurrogate((char) second)) throw new IllegalArgumentException("lone surrogate");
                return new String(new char[] {(char) first, (char) second});
            }
            if (Character.isLowSurrogate((char) first)) throw new IllegalArgumentException("lone surrogate");
            return String.valueOf((char) first);
        }

        private int readHex4() {
            if (pos + 4 > input.length()) throw new IllegalArgumentException("short unicode escape");
            int v = 0;
            for (int i = 0; i < 4; i++) {
                int d = hexDigit(input.charAt(pos++));
                if (d < 0) throw new IllegalArgumentException("invalid hex escape");
                v = (v << 4) | d;
            }
            return v;
        }

        private static int hexDigit(char c) {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        }

        private static boolean isAsciiDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private Object parseNumber() {
            int start = pos;
            if (!atEnd() && input.charAt(pos) == '-') pos++;
            if (atEnd() || !isAsciiDigit(input.charAt(pos))) throw new IllegalArgumentException("invalid number");
            if (input.charAt(pos) == '0') {
                pos++;
            } else {
                while (!atEnd() && isAsciiDigit(input.charAt(pos))) pos++;
            }
            boolean floating = false;
            if (!atEnd() && input.charAt(pos) == '.') {
                floating = true;
                pos++;
                if (atEnd() || !isAsciiDigit(input.charAt(pos))) throw new IllegalArgumentException("invalid number");
                while (!atEnd() && isAsciiDigit(input.charAt(pos))) pos++;
            }
            if (!atEnd() && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
                floating = true;
                pos++;
                if (!atEnd() && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) pos++;
                if (atEnd() || !isAsciiDigit(input.charAt(pos))) throw new IllegalArgumentException("invalid number");
                while (!atEnd() && isAsciiDigit(input.charAt(pos))) pos++;
            }
            String text = input.substring(start, pos);
            try {
                if (floating) {
                    double d = Double.parseDouble(text);
                    if (Double.isNaN(d) || Double.isInfinite(d)) throw new IllegalArgumentException("non-finite number");
                    return d;
                }
                return Long.valueOf(text);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("number out of range");
            }
        }

        private void expect(String literal) {
            if (!input.startsWith(literal, pos)) throw new IllegalArgumentException("invalid literal");
            pos += literal.length();
        }

        private void expectChar(char expected) {
            if (atEnd() || input.charAt(pos) != expected) throw new IllegalArgumentException("unexpected character");
            pos++;
        }
    }
}
