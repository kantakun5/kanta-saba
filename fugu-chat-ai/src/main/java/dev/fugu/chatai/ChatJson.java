package dev.fugu.chatai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Minimal hand-written JSON helpers for the chat-completions payload (the module deliberately
 * has no JSON library dependency). Parsers must fail closed on malformed input and must never
 * echo secrets or bodies into logs.
 */
public final class ChatJson {

    private static final int MAX_DEPTH = 64;

    public ChatJson() {}

    /**
     * Builds the non-streaming request body including every message in the token accounting.
     *
     * <p>Always emits {@code "stream":false}. {@code max_completion_tokens} is emitted only
     * when positive; {@code temperature} only when finite; {@code reasoning_effort} only when
     * non-blank after trimming. Null model/messages degrade to {@code ""}/{@code []} rather
     * than producing invalid JSON.
     */
    public String chatCompletionsBody(
            String model,
            List<ChatAiClient.Message> messages,
            int maxCompletionTokens,
            double temperature,
            String reasoningEffort) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"model\":\"").append(escape(model == null ? "" : model)).append("\",");
        sb.append("\"stream\":false,");
        sb.append("\"messages\":[");
        if (messages != null) {
            boolean first = true;
            for (ChatAiClient.Message message : messages) {
                if (message == null) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append("{\"role\":\"")
                        .append(escape(message.role()))
                        .append("\",\"content\":\"")
                        .append(escape(message.content()))
                        .append("\"}");
            }
        }
        sb.append(']');
        if (maxCompletionTokens > 0) {
            sb.append(",\"max_completion_tokens\":").append(maxCompletionTokens);
        }
        if (Double.isFinite(temperature)) {
            sb.append(",\"temperature\":").append(Double.toString(temperature));
        }
        String effort = reasoningEffort == null ? "" : reasoningEffort.strip();
        if (!effort.isEmpty()) {
            sb.append(",\"reasoning_effort\":\"").append(escape(effort)).append('"');
        }
        sb.append('}');
        return sb.toString();
    }

    /** Extracts {@code choices[0].message.content}; empty when absent or malformed. */
    public Optional<String> extractContent(String responseBody) {
        Map<?, ?> root = parseObjectRoot(responseBody);
        if (root == null) {
            return Optional.empty();
        }
        Object choices = root.get("choices");
        if (!(choices instanceof List<?> list) || list.isEmpty()) {
            return Optional.empty();
        }
        if (!(list.get(0) instanceof Map<?, ?> first)) {
            return Optional.empty();
        }
        if (!(first.get("message") instanceof Map<?, ?> message)) {
            return Optional.empty();
        }
        Object content = message.get("content");
        return content instanceof String text ? Optional.of(text) : Optional.empty();
    }

    /**
     * Extracts {@code usage}; empty when absent or malformed (billing then stays UNKNOWN).
     *
     * <p>Accepts {@code prompt_tokens}/{@code completion_tokens}/{@code total_tokens} and the
     * {@code input_tokens}/{@code output_tokens} aliases. A present {@code usage} object whose
     * fields are non-integer, negative or out of {@code int} range is malformed and yields
     * empty; individually absent/null fields stay {@code null} in the returned record, but an
     * object with no usable token field at all (empty object, or every recognised field
     * null/absent) also yields empty so callers keep treating it as billing-unknown.
     */
    public Optional<ChatAiClient.Usage> extractUsage(String responseBody) {
        Map<?, ?> root = parseObjectRoot(responseBody);
        if (root == null) {
            return Optional.empty();
        }
        Object usage = root.get("usage");
        if (!(usage instanceof Map<?, ?> map)) {
            return Optional.empty();
        }
        try {
            Integer prompt = tokenField(map, "prompt_tokens", "input_tokens");
            Integer completion = tokenField(map, "completion_tokens", "output_tokens");
            Integer total = tokenField(map, "total_tokens", null);
            if (prompt == null && completion == null && total == null) {
                // No usable token count (empty object / all fields null or absent):
                // billing then stays UNKNOWN via the empty result.
                return Optional.empty();
            }
            return Optional.of(new ChatAiClient.Usage(prompt, completion, total));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static Integer tokenField(Map<?, ?> map, String primary, String alias) {
        Object value = null;
        boolean present = false;
        if (map.containsKey(primary)) {
            value = map.get(primary);
            present = true;
        } else if (alias != null && map.containsKey(alias)) {
            value = map.get(alias);
            present = true;
        }
        if (!present || value == null) {
            return null;
        }
        long parsed;
        if (value instanceof Long l) {
            parsed = l;
        } else if (value instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d)) {
                throw new IllegalArgumentException("non-integer token count");
            }
            parsed = d.longValue();
            if (d != (double) parsed) {
                throw new IllegalArgumentException("token count out of range");
            }
        } else {
            throw new IllegalArgumentException("non-numeric token count");
        }
        if (parsed < 0L || parsed > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("token count out of range");
        }
        return (int) parsed;
    }

    private static Map<?, ?> parseObjectRoot(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            Object parsed = new Parser(body).parseRoot();
            return parsed instanceof Map<?, ?> map ? map : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Escapes a string for inclusion between JSON double quotes. {@code null} becomes empty. */
    public static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length() + 8);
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
        return sb.toString();
    }

    /** Strict recursive-descent JSON parser producing Map/List/String/Long/Double/Boolean/null. */
    private static final class Parser {
        private final String src;
        private int pos;

        Parser(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object value = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("trailing data");
            }
            return value;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("too deep");
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end");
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
                    throw new IllegalArgumentException("unexpected character");
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected object key");
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                map.put(key, parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected , or }");
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected , or ]");
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("bad escape");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("bad escape");
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("control character in string");
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("bad number");
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            boolean floating = false;
            if (peek('.')) {
                floating = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("bad fraction");
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (peek('e') || peek('E')) {
                floating = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("bad exponent");
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            try {
                return floating ? Double.parseDouble(raw) : Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                // Integers beyond long range are malformed for our purposes.
                throw new IllegalArgumentException("number out of range");
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("bad literal");
            }
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected character");
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
