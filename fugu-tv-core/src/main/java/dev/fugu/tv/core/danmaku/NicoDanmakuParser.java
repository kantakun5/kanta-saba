package dev.fugu.tv.core.danmaku;

import dev.fugu.tv.core.protocol.TvStrictJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Offline parser for Nico-style {@code nvComment} fixtures. Enforces the Wave 1
 * bounds (2 MiB input, 5,000 comments, 120 code points per comment), sanitizes
 * comment text to harmless plain text, sorts by {@code (vposMs, no)} and extracts
 * time windows by binary search in O(log N + K).
 */
public final class NicoDanmakuParser {
    public static final int MAX_INPUT_BYTES = 2 * 1024 * 1024;
    public static final int MAX_COMMENTS = 5_000;
    public static final int MAX_TEXT_CODE_POINTS = 120;

    private final List<DanmakuComment> comments;

    public NicoDanmakuParser(List<DanmakuComment> comments) {
        if (comments == null) {
            throw new IllegalArgumentException("comments must not be null");
        }
        if (comments.size() > MAX_COMMENTS) {
            throw new IllegalArgumentException("comment count exceeds " + MAX_COMMENTS);
        }
        List<DanmakuComment> sorted = new ArrayList<>(comments);
        for (DanmakuComment comment : sorted) {
            if (comment == null) {
                throw new IllegalArgumentException("comment must not be null");
            }
            if (comment.textCodePointCount() > MAX_TEXT_CODE_POINTS) {
                throw new IllegalArgumentException(
                        "comment text exceeds " + MAX_TEXT_CODE_POINTS + " code points");
            }
        }
        sorted.sort(Comparator.comparingLong(DanmakuComment::vposMs).thenComparingLong(DanmakuComment::no));
        this.comments = List.copyOf(sorted);
    }

    public static NicoDanmakuParser parse(byte[] jsonBytes) {
        if (jsonBytes == null) {
            throw new IllegalArgumentException("jsonBytes must not be null");
        }
        if (jsonBytes.length > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("danmaku input exceeds 2 MiB");
        }
        return parse(TvStrictJson.decodeStrictUtf8(jsonBytes));
    }

    public static NicoDanmakuParser parse(String json) {
        if (json == null) {
            throw new IllegalArgumentException("json must not be null");
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("danmaku input exceeds 2 MiB");
        }
        Object root = MiniJson.parse(json);
        List<?> rawComments = extractCommentArray(root);
        if (rawComments.size() > MAX_COMMENTS) {
            throw new IllegalArgumentException("comment count exceeds " + MAX_COMMENTS);
        }
        List<DanmakuComment> parsed = new ArrayList<>(rawComments.size());
        for (Object raw : rawComments) {
            parsed.add(parseComment(raw));
        }
        return new NicoDanmakuParser(parsed);
    }

    public static NicoDanmakuParser fromJson(String json) {
        return parse(json);
    }

    public static NicoDanmakuParser parseJson(byte[] jsonBytes) {
        return parse(jsonBytes);
    }

    /** Parses {@code vposMs<TAB>no<TAB>mode<TAB>text} lines (offline fixture convenience). */
    public static NicoDanmakuParser parsePlainLines(List<String> lines) {
        if (lines == null) {
            throw new IllegalArgumentException("lines must not be null");
        }
        if (lines.size() > MAX_COMMENTS) {
            throw new IllegalArgumentException("comment count exceeds " + MAX_COMMENTS);
        }
        List<DanmakuComment> parsed = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            if (parts.length < 2) {
                throw new IllegalArgumentException("Malformed danmaku line (expected TSV)");
            }
            long vpos = Long.parseLong(parts[0].trim());
            long no = Long.parseLong(parts[1].trim());
            DanmakuComment.Mode mode = DanmakuComment.Mode.NAKA;
            String text = parts.length >= 4 ? parts[3] : (parts.length == 3 ? parts[2] : "");
            if (parts.length >= 4) {
                mode = DanmakuComment.Mode.parse(parts[2]);
            }
            parsed.add(new DanmakuComment(vpos, no, text, mode));
        }
        return new NicoDanmakuParser(parsed);
    }

    private static List<?> extractCommentArray(Object root) {
        if (root instanceof List<?> list) {
            return list;
        }
        if (root instanceof Map<?, ?> map) {
            Object comments = map.get("comments");
            if (comments instanceof List<?> list) {
                return list;
            }
            Object data = map.get("data");
            if (data instanceof Map<?, ?> dataMap && dataMap.get("comments") instanceof List<?> list) {
                return list;
            }
            if (data instanceof List<?> list) {
                return list;
            }
        }
        throw new IllegalArgumentException("Unsupported nvComment fixture shape (expected an array or comments[])");
    }

    private static DanmakuComment parseComment(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("danmaku comment must be an object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> obj = (Map<String, Object>) map;
        long vposMs = numberField(obj, "vposMs", "vpos", "timeMs");
        long no = numberField(obj, "no", "id", "number");
        String text = stringField(obj, "body", "text", "comment", "content");
        DanmakuComment.Mode mode = DanmakuComment.Mode.NAKA;
        Object commands = obj.get("commands");
        if (commands instanceof List<?> commandList) {
            for (Object command : commandList) {
                if (command instanceof String commandText) {
                    String normalized = commandText.trim().toLowerCase(java.util.Locale.ROOT);
                    if (normalized.equals("ue")) {
                        mode = DanmakuComment.Mode.UE;
                    } else if (normalized.equals("shita")) {
                        mode = DanmakuComment.Mode.SHITA;
                    } else if (normalized.equals("naka")) {
                        mode = DanmakuComment.Mode.NAKA;
                    }
                }
            }
        } else if (obj.get("mode") instanceof String modeText) {
            mode = DanmakuComment.Mode.parse(modeText);
        }
        DanmakuComment comment = new DanmakuComment(vposMs, no, text, mode);
        if (comment.textCodePointCount() > MAX_TEXT_CODE_POINTS) {
            throw new IllegalArgumentException(
                    "comment text exceeds " + MAX_TEXT_CODE_POINTS + " code points");
        }
        return comment;
    }

    private static long numberField(Map<String, Object> obj, String... keys) {
        for (String key : keys) {
            Object value = obj.get(key);
            if (value instanceof Number number) {
                return number.longValue();
            }
            if (value instanceof String text && !text.isBlank()) {
                try {
                    return Long.parseLong(text.trim());
                } catch (NumberFormatException ignored) {
                    // try next key
                }
            }
        }
        throw new IllegalArgumentException("Missing numeric danmaku field: " + keys[0]);
    }

    private static String stringField(Map<String, Object> obj, String... keys) {
        for (String key : keys) {
            Object value = obj.get(key);
            if (value instanceof String text) {
                return text;
            }
        }
        return "";
    }

    /** Removes control characters and the Minecraft formatting sign, then trims. */
    public static String sanitizeText(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        raw.codePoints().forEach(codePoint -> {
            if (codePoint == 0xA7) {
                return; // section sign
            }
            if (Character.isISOControl(codePoint)) {
                return;
            }
            if (codePoint == 0x7F) {
                return;
            }
            sb.appendCodePoint(codePoint);
        });
        return sb.toString().strip();
    }

    public List<DanmakuComment> comments() {
        return comments;
    }

    public int size() {
        return comments.size();
    }

    public boolean isEmpty() {
        return comments.isEmpty();
    }

    /** Comments with {@code fromMs <= vposMs < toMs}, located by binary search: O(log N + K). */
    public List<DanmakuComment> window(long fromMs, long toMs) {
        if (toMs < fromMs) {
            throw new IllegalArgumentException("toMs must not be before fromMs");
        }
        int start = lowerBound(fromMs);
        int end = lowerBound(toMs);
        return List.copyOf(comments.subList(start, end));
    }

    public List<DanmakuComment> extractWindow(long fromMs, long toMs) {
        return window(fromMs, toMs);
    }

    public List<DanmakuComment> commentsInWindow(long fromMs, long toMs) {
        return window(fromMs, toMs);
    }

    private int lowerBound(long vposMs) {
        int lo = 0;
        int hi = comments.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (comments.get(mid).vposMs() < vposMs) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /**
     * Minimal strict JSON reader scoped to offline danmaku fixtures. Protocol-sized
     * limits in {@link TvStrictJson} (128-element arrays) cannot represent a
     * 5,000-comment fixture, so this reader enforces its own bounds instead:
     * depth &lt;= 32, total values &lt;= 100,000, no duplicate keys, no trailing data.
     */
    private static final class MiniJson {
        private static final int MAX_DEPTH = 32;
        private static final int MAX_VALUES = 100_000;

        private final String src;
        private int pos;
        private int values;

        private MiniJson(String src) {
            this.src = src;
        }

        static Object parse(String src) {
            MiniJson parser = new MiniJson(src);
            Object value = parser.value(0);
            parser.ws();
            if (parser.pos != src.length()) {
                throw new IllegalArgumentException("Trailing data in danmaku JSON");
            }
            return value;
        }

        private Object value(int depth) {
            if (++values > MAX_VALUES) {
                throw new IllegalArgumentException("Danmaku JSON value count exceeds limit");
            }
            ws();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("Unexpected end of danmaku JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> object(depth + 1);
                case '[' -> array(depth + 1);
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> number();
            };
        }

        private Map<String, Object> object(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("Danmaku JSON depth exceeds limit");
            }
            pos++;
            ws();
            Map<String, Object> map = new java.util.LinkedHashMap<>();
            if (pos < src.length() && src.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                ws();
                if (pos >= src.length() || src.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected danmaku object key");
                }
                String key = string();
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("Duplicate danmaku JSON key: " + key);
                }
                ws();
                expect(':');
                map.put(key, value(depth));
                ws();
                if (pos >= src.length()) {
                    throw new IllegalArgumentException("Unterminated danmaku object");
                }
                char next = src.charAt(pos++);
                if (next == '}') {
                    return map;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or '}' in danmaku object");
                }
            }
        }

        private List<Object> array(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("Danmaku JSON depth exceeds limit");
            }
            pos++;
            ws();
            List<Object> list = new ArrayList<>();
            if (pos < src.length() && src.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(value(depth));
                ws();
                if (pos >= src.length()) {
                    throw new IllegalArgumentException("Unterminated danmaku array");
                }
                char next = src.charAt(pos++);
                if (next == ']') {
                    return list;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or ']' in danmaku array");
                }
            }
        }

        private String string() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("Control character in danmaku string");
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("Unterminated danmaku escape");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            char u = hex4();
                            if (Character.isHighSurrogate(u)) {
                                if (pos + 6 > src.length() || src.charAt(pos) != '\\' || src.charAt(pos + 1) != 'u') {
                                    throw new IllegalArgumentException("Unpaired surrogate in danmaku string");
                                }
                                pos += 2;
                                char low = hex4();
                                if (!Character.isLowSurrogate(low)) {
                                    throw new IllegalArgumentException("Unpaired surrogate in danmaku string");
                                }
                                sb.append(u).append(low);
                            } else if (Character.isLowSurrogate(u)) {
                                throw new IllegalArgumentException("Unpaired surrogate in danmaku string");
                            } else {
                                sb.append(u);
                            }
                        }
                        default -> throw new IllegalArgumentException("Invalid danmaku escape");
                    }
                } else if (Character.isHighSurrogate(c)) {
                    if (pos >= src.length() || !Character.isLowSurrogate(src.charAt(pos))) {
                        throw new IllegalArgumentException("Unpaired surrogate in danmaku string");
                    }
                    sb.append(c).append(src.charAt(pos++));
                } else if (Character.isLowSurrogate(c)) {
                    throw new IllegalArgumentException("Unpaired surrogate in danmaku string");
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated danmaku string");
        }

        private char hex4() {
            if (pos + 4 > src.length()) {
                throw new IllegalArgumentException("Incomplete unicode escape in danmaku JSON");
            }
            int code = 0;
            for (int i = 0; i < 4; i++) {
                int digit = Character.digit(src.charAt(pos++), 16);
                if (digit < 0) {
                    throw new IllegalArgumentException("Invalid hex digit in danmaku JSON");
                }
                code = (code << 4) | digit;
            }
            return (char) code;
        }

        private Object literal(String expected, Object result) {
            if (pos + expected.length() > src.length() || !src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("Invalid danmaku literal");
            }
            pos += expected.length();
            return result;
        }

        private Number number() {
            int start = pos;
            if (pos < src.length() && src.charAt(pos) == '-') {
                pos++;
                if (pos >= src.length()) {
                    throw new IllegalArgumentException("Invalid danmaku number at " + start);
                }
            }
            // Integer part: '0' alone, or [1-9][0-9]* with ASCII digits only.
            if (pos >= src.length() || !isAsciiDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("Invalid danmaku number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
                if (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("Leading zero in danmaku number at " + start);
                }
            } else {
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            boolean floating = false;
            if (pos < src.length() && src.charAt(pos) == '.') {
                floating = true;
                pos++;
                if (pos >= src.length() || !isAsciiDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("Invalid danmaku fraction at " + start);
                }
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                floating = true;
                pos++;
                if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= src.length() || !isAsciiDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("Invalid danmaku exponent at " + start);
                }
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            if (!floating) {
                try {
                    return Long.valueOf(raw);
                } catch (NumberFormatException ignored) {
                    // fall through to the finite-double check below
                }
            }
            double value;
            try {
                value = Double.parseDouble(raw);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid danmaku number: " + raw);
            }
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("Non-finite danmaku number: " + raw);
            }
            return value;
        }

        private static boolean isAsciiDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private void expect(char c) {
            if (pos >= src.length() || src.charAt(pos) != c) {
                throw new IllegalArgumentException("Expected '" + c + "' in danmaku JSON");
            }
            pos++;
        }

        private void ws() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }
    }
}
