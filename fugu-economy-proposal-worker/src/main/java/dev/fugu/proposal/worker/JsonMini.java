package dev.fugu.proposal.worker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON reader for Jev request checks and responses. No third-party parser. */
final class JsonMini {
    static final int MAX_DEPTH = 32;

    private final String text;
    private int i;

    private JsonMini(String text) {
        this.text = text == null ? "" : text;
    }

    static JsonValue parse(String text) {
        JsonMini p = new JsonMini(text);
        p.skip();
        JsonValue value = p.readValue(0);
        p.skip();
        if (p.i != p.text.length()) {
            throw new IllegalArgumentException("trailing json");
        }
        return value;
    }

    private JsonValue readValue(int depth) {
        skip();
        if (i >= text.length()) {
            throw new IllegalArgumentException("truncated json");
        }
        char ch = text.charAt(i);
        if (ch == '{') {
            return readObject(depth + 1);
        }
        if (ch == '[') {
            return readArray(depth + 1);
        }
        if (ch == '"') {
            return JsonValue.string(readString());
        }
        if (ch == 't' || ch == 'f') {
            return JsonValue.bool(readLiteral());
        }
        if (ch == 'n') {
            readNull();
            return JsonValue.nul();
        }
        if (ch == '-' || (ch >= '0' && ch <= '9')) {
            return JsonValue.number(readNumber());
        }
        throw new IllegalArgumentException("bad json at " + i);
    }

    private JsonValue readObject(int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("json nesting too deep");
        }
        expect('{');
        Map<String, JsonValue> map = new LinkedHashMap<>();
        skip();
        if (peek('}')) {
            i++;
            return JsonValue.object(map);
        }
        while (true) {
            skip();
            if (i >= text.length() || text.charAt(i) != '"') {
                throw new IllegalArgumentException("object key");
            }
            String key = readString();
            skip();
            expect(':');
            JsonValue value = readValue(depth);
            map.put(key, value);
            skip();
            if (peek('}')) {
                i++;
                return JsonValue.object(map);
            }
            expect(',');
        }
    }

    private JsonValue readArray(int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("json nesting too deep");
        }
        expect('[');
        List<JsonValue> list = new ArrayList<>();
        skip();
        if (peek(']')) {
            i++;
            return JsonValue.array(list);
        }
        while (true) {
            list.add(readValue(depth));
            skip();
            if (peek(']')) {
                i++;
                return JsonValue.array(list);
            }
            expect(',');
        }
    }

    private String readString() {
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (i < text.length()) {
            char ch = text.charAt(i++);
            if (ch == '"') {
                return sb.toString();
            }
            if (ch == '\\') {
                if (i >= text.length()) {
                    throw new IllegalArgumentException("bad escape");
                }
                char n = text.charAt(i++);
                switch (n) {
                    case '"', '\\', '/' -> sb.append(n);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 4 > text.length()) {
                            throw new IllegalArgumentException("bad unicode");
                        }
                        int cp = Integer.parseInt(text.substring(i, i + 4), 16);
                        sb.append((char) cp);
                        i += 4;
                    }
                    default -> throw new IllegalArgumentException("bad escape");
                }
            } else {
                sb.append(ch);
            }
        }
        throw new IllegalArgumentException("unterminated string");
    }

    private boolean readLiteral() {
        if (text.startsWith("true", i)) {
            i += 4;
            return true;
        }
        if (text.startsWith("false", i)) {
            i += 5;
            return false;
        }
        throw new IllegalArgumentException("bad literal");
    }

    private void readNull() {
        if (!text.startsWith("null", i)) {
            throw new IllegalArgumentException("bad null");
        }
        i += 4;
    }

    private double readNumber() {
        int start = i;
        if (peek('-')) {
            i++;
        }
        if (i >= text.length() || text.charAt(i) < '0' || text.charAt(i) > '9') {
            throw new IllegalArgumentException("bad number");
        }
        while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
            i++;
        }
        if (peek('.')) {
            i++;
            if (i >= text.length() || text.charAt(i) < '0' || text.charAt(i) > '9') {
                throw new IllegalArgumentException("bad number");
            }
            while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
                i++;
            }
        }
        if (peek('e') || peek('E')) {
            i++;
            if (peek('+') || peek('-')) {
                i++;
            }
            if (i >= text.length() || text.charAt(i) < '0' || text.charAt(i) > '9') {
                throw new IllegalArgumentException("bad number");
            }
            while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
                i++;
            }
        }
        return Double.parseDouble(text.substring(start, i));
    }

    private void skip() {
        while (i < text.length()) {
            char ch = text.charAt(i);
            if (ch != ' ' && ch != '\n' && ch != '\r' && ch != '\t') {
                return;
            }
            i++;
        }
    }

    private boolean peek(char ch) {
        return i < text.length() && text.charAt(i) == ch;
    }

    private void expect(char ch) {
        skip();
        if (!peek(ch)) {
            throw new IllegalArgumentException("expected " + ch);
        }
        i++;
    }

    static final class JsonValue {
        enum Kind {
            OBJECT,
            ARRAY,
            STRING,
            NUMBER,
            BOOL,
            NULL
        }

        private final Kind kind;
        private final Map<String, JsonValue> object;
        private final List<JsonValue> array;
        private final String string;
        private final double number;
        private final boolean bool;

        private JsonValue(
                Kind kind,
                Map<String, JsonValue> object,
                List<JsonValue> array,
                String string,
                double number,
                boolean bool) {
            this.kind = kind;
            this.object = object;
            this.array = array;
            this.string = string;
            this.number = number;
            this.bool = bool;
        }

        static JsonValue object(Map<String, JsonValue> map) {
            return new JsonValue(Kind.OBJECT, map, null, null, 0, false);
        }

        static JsonValue array(List<JsonValue> list) {
            return new JsonValue(Kind.ARRAY, null, list, null, 0, false);
        }

        static JsonValue string(String s) {
            return new JsonValue(Kind.STRING, null, null, s, 0, false);
        }

        static JsonValue number(double n) {
            return new JsonValue(Kind.NUMBER, null, null, null, n, false);
        }

        static JsonValue bool(boolean b) {
            return new JsonValue(Kind.BOOL, null, null, null, 0, b);
        }

        static JsonValue nul() {
            return new JsonValue(Kind.NULL, null, null, null, 0, false);
        }

        Kind kind() {
            return kind;
        }

        Map<String, JsonValue> object() {
            if (kind != Kind.OBJECT) {
                throw new IllegalArgumentException("not object");
            }
            return object;
        }

        List<JsonValue> array() {
            if (kind != Kind.ARRAY) {
                throw new IllegalArgumentException("not array");
            }
            return array;
        }

        String string() {
            if (kind != Kind.STRING) {
                throw new IllegalArgumentException("not string");
            }
            return string;
        }

        double number() {
            if (kind != Kind.NUMBER) {
                throw new IllegalArgumentException("not number");
            }
            return number;
        }

        JsonValue get(String key) {
            return object().get(key);
        }
    }
}
