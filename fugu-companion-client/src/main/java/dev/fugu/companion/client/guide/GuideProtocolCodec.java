package dev.fugu.companion.client.guide;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Binary codec for {@code fugu:guide_s2c} ({@code FGS1} v1, S2C only — no C2S channel, B-287
 * design §4.2).
 *
 * <p>Frame: {@code [4B magic BE 0x46475331 "FGS1"][1B version=1][4B bodyLen BE][body UTF-8 JSON]}.
 * The limit applies to the <em>whole frame</em>: at most {@value #MAX_FRAME_BYTES} bytes in
 * total, i.e. the JSON body at most {@value #MAX_BODY_BYTES} bytes ({@code 16384 - 9} header
 * bytes). This matches the server-side {@code GuideWireCodec} limit after B-287 Fix-1 (whole
 * frame &le; 16,384B, body &le; 16,375B); a frame of exactly 16,384 bytes is accepted and any
 * larger frame is rejected before the body is parsed. The JSON body is strict: every key of the fixed
 * schema is required, unknown or duplicate keys are rejected, and all model constraints (7
 * chapters in order, 3 steps each, id/icon/command shapes, string length caps, unique ids,
 * {@code completedSteps}/{@code nextStepId} consistency) are enforced by the record models.
 * Decoding any invalid payload yields {@link Optional#empty()} (the caller logs and opens no
 * screen); encoding an invalid snapshot throws {@link IllegalArgumentException}.
 *
 * <p>The JSON reader is dependency-free hand-written strict parsing in the style of the existing
 * companion-client parsers (integers only, no floats, bounded depth, no trailing bytes).
 */
public final class GuideProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:guide_s2c";

    public static final int MAGIC = 0x46475331; // FGS1
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 9;
    /** Whole-frame cap (header + body), identical to the server-side frame cap. */
    public static final int MAX_FRAME_BYTES = 16384;
    /** Body cap implied by the whole-frame cap: {@code 16384 - 9 = 16375} bytes. */
    public static final int MAX_BODY_BYTES = MAX_FRAME_BYTES - HEADER_BYTES;

    private static final Set<String> SNAPSHOT_KEYS =
            Set.of("completedSteps", "totalSteps", "nextStepId", "chapters");
    private static final Set<String> CHAPTER_KEYS =
            Set.of("id", "title", "subtitle", "icon", "goalDone", "steps");
    private static final Set<String> STEP_KEYS = Set.of("id", "title", "hint", "command", "done");

    private GuideProtocolCodec() {}

    // ------------------------------------------------------------------ encode

    public static byte[] encodeSnapshot(GuideSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        StringBuilder json = new StringBuilder(512);
        json.append("{\"completedSteps\":").append(snapshot.completedSteps());
        json.append(",\"totalSteps\":").append(snapshot.totalSteps());
        json.append(",\"nextStepId\":");
        appendJsonString(json, snapshot.nextStepId());
        json.append(",\"chapters\":[");
        for (int i = 0; i < snapshot.chapters().size(); i++) {
            GuideChapter chapter = snapshot.chapters().get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"id\":");
            appendJsonString(json, chapter.id());
            json.append(",\"title\":");
            appendJsonString(json, chapter.title());
            json.append(",\"subtitle\":");
            appendJsonString(json, chapter.subtitle());
            json.append(",\"icon\":");
            appendJsonString(json, chapter.icon());
            json.append(",\"goalDone\":").append(chapter.goalDone());
            json.append(",\"steps\":[");
            for (int j = 0; j < chapter.steps().size(); j++) {
                GuideStep step = chapter.steps().get(j);
                if (j > 0) {
                    json.append(',');
                }
                json.append("{\"id\":");
                appendJsonString(json, step.id());
                json.append(",\"title\":");
                appendJsonString(json, step.title());
                json.append(",\"hint\":");
                appendJsonString(json, step.hint());
                json.append(",\"command\":");
                appendJsonString(json, step.command());
                json.append(",\"done\":").append(step.done());
                json.append('}');
            }
            json.append("]}");
        }
        json.append("]}");
        byte[] body = json.toString().getBytes(StandardCharsets.UTF_8);
        int total = HEADER_BYTES + body.length;
        if (total > MAX_FRAME_BYTES) {
            throw new IllegalArgumentException(
                    "guide_s2c payload exceeds " + MAX_FRAME_BYTES + " bytes: " + total);
        }
        ByteBuffer buf = ByteBuffer.allocate(total);
        buf.putInt(MAGIC);
        buf.put((byte) VERSION);
        buf.putInt(body.length);
        buf.put(body);
        return buf.array();
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    // ------------------------------------------------------------------ decode

    public static Optional<GuideSnapshot> decodeSnapshot(byte[] bytes) {
        byte[] body = unframe(bytes);
        if (body == null) {
            return Optional.empty();
        }
        String text = decodeUtf8Strict(body);
        if (text == null) {
            return Optional.empty();
        }
        try {
            Object root = JsonParser.parse(text);
            return Optional.of(toSnapshot(root));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    /** Returns the body, or {@code null} when the frame is invalid in any way. */
    private static byte[] unframe(byte[] bytes) {
        if (bytes == null || bytes.length < HEADER_BYTES + 1 || bytes.length > MAX_FRAME_BYTES) {
            return null;
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        if (buf.getInt() != MAGIC) {
            return null;
        }
        if (Byte.toUnsignedInt(buf.get()) != VERSION) {
            return null;
        }
        int bodyLen = buf.getInt();
        if (bodyLen <= 0 || bodyLen != bytes.length - HEADER_BYTES) {
            return null;
        }
        byte[] body = new byte[bodyLen];
        System.arraycopy(bytes, HEADER_BYTES, body, 0, bodyLen);
        return body;
    }

    private static String decodeUtf8Strict(byte[] bytes) {
        try {
            CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ schema

    private static GuideSnapshot toSnapshot(Object root) {
        Map<String, Object> map = requireObject(root, SNAPSHOT_KEYS, "snapshot");
        int completedSteps = requireInt(map.get("completedSteps"), "completedSteps");
        int totalSteps = requireInt(map.get("totalSteps"), "totalSteps");
        String nextStepId = requireString(map.get("nextStepId"), "nextStepId");
        List<Object> chapterValues = requireArray(map.get("chapters"), "chapters");
        List<GuideChapter> chapters = new ArrayList<>(chapterValues.size());
        for (Object chapterValue : chapterValues) {
            chapters.add(toChapter(chapterValue));
        }
        // Count/order/consistency rules live in the record constructors.
        return new GuideSnapshot(completedSteps, totalSteps, nextStepId, chapters);
    }

    private static GuideChapter toChapter(Object value) {
        Map<String, Object> map = requireObject(value, CHAPTER_KEYS, "chapter");
        String id = requireString(map.get("id"), "chapter.id");
        String title = requireString(map.get("title"), "chapter.title");
        String subtitle = requireString(map.get("subtitle"), "chapter.subtitle");
        String icon = requireString(map.get("icon"), "chapter.icon");
        boolean goalDone = requireBool(map.get("goalDone"), "chapter.goalDone");
        List<Object> stepValues = requireArray(map.get("steps"), "chapter.steps");
        List<GuideStep> steps = new ArrayList<>(stepValues.size());
        for (Object stepValue : stepValues) {
            steps.add(toStep(stepValue));
        }
        return new GuideChapter(id, title, subtitle, icon, goalDone, steps);
    }

    private static GuideStep toStep(Object value) {
        Map<String, Object> map = requireObject(value, STEP_KEYS, "step");
        String id = requireString(map.get("id"), "step.id");
        String title = requireString(map.get("title"), "step.title");
        String hint = requireString(map.get("hint"), "step.hint");
        String command = requireString(map.get("command"), "step.command");
        boolean done = requireBool(map.get("done"), "step.done");
        return new GuideStep(id, title, hint, command, done);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireObject(Object value, Set<String> keys, String field) {
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException(field + " must be an object");
        }
        Map<String, Object> map = (Map<String, Object>) value;
        if (!map.keySet().equals(keys)) {
            throw new IllegalArgumentException(field + " keys must be exactly " + keys + ": " + map.keySet());
        }
        return map;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> requireArray(Object value, String field) {
        if (!(value instanceof List)) {
            throw new IllegalArgumentException(field + " must be an array");
        }
        return (List<Object>) value;
    }

    private static String requireString(Object value, String field) {
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return text;
    }

    private static boolean requireBool(Object value, String field) {
        if (!(value instanceof Boolean flag)) {
            throw new IllegalArgumentException(field + " must be a boolean");
        }
        return flag;
    }

    private static int requireInt(Object value, String field) {
        if (!(value instanceof Long number)) {
            throw new IllegalArgumentException(field + " must be an integer");
        }
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " out of int range: " + number);
        }
        return number.intValue();
    }

    // ------------------------------------------------------------------ JSON reader

    /**
     * Small strict JSON reader in the style of the existing companion-client parsers: duplicate
     * keys, floats/exponents, trailing bytes, unknown escapes and excessive depth are rejected.
     * Numbers are returned as {@link Long}; objects preserve insertion order.
     */
    private static final class JsonParser {
        private static final int MAX_DEPTH = 8;

        private final String text;
        private int at;

        private JsonParser(String text) {
            this.text = text;
        }

        static Object parse(String text) {
            JsonParser reader = new JsonParser(text);
            Object value = reader.value(0);
            reader.skipSpace();
            if (reader.at != text.length()) {
                throw new IllegalArgumentException("trailing bytes");
            }
            return value;
        }

        private Object value(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("depth exceeded");
            }
            skipSpace();
            if (at >= text.length()) {
                throw new IllegalArgumentException("unexpected eof");
            }
            char c = text.charAt(at);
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
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipSpace();
            if (peek() == '}') {
                at++;
                return map;
            }
            while (true) {
                skipSpace();
                String key = string();
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("duplicate key: " + key);
                }
                skipSpace();
                expect(':');
                map.put(key, value(depth));
                skipSpace();
                char c = next();
                if (c == '}') {
                    return map;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected ',' or '}' in object");
                }
            }
        }

        private List<Object> array(int depth) {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipSpace();
            if (peek() == ']') {
                at++;
                return list;
            }
            while (true) {
                list.add(value(depth));
                skipSpace();
                char c = next();
                if (c == ']') {
                    return list;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("expected ',' or ']' in array");
                }
            }
        }

        private String string() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') {
                    return out.toString();
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("control character in string");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char esc = next();
                switch (esc) {
                    case '"', '\\', '/' -> out.append(esc);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (at + 4 > text.length()) {
                            throw new IllegalArgumentException("truncated unicode escape");
                        }
                        int code = 0;
                        for (int i = 0; i < 4; i++) {
                            int digit = Character.digit(text.charAt(at++), 16);
                            if (digit < 0) {
                                throw new IllegalArgumentException("bad unicode escape");
                            }
                            code = (code << 4) | digit;
                        }
                        out.append((char) code);
                    }
                    default -> throw new IllegalArgumentException("unknown escape: \\" + esc);
                }
            }
        }

        private Long number() {
            int start = at;
            if (peek() == '-') {
                at++;
            }
            int digits = at;
            while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') {
                at++;
            }
            int count = at - digits;
            if (count == 0 || (count > 1 && text.charAt(digits) == '0')) {
                throw new IllegalArgumentException("bad number");
            }
            if (at < text.length()) {
                char c = text.charAt(at);
                if (c == '.' || c == 'e' || c == 'E') {
                    throw new IllegalArgumentException("non-integer number");
                }
            }
            try {
                return Long.parseLong(text.substring(start, at));
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("number out of range");
            }
        }

        private Object literal(String word, Object value) {
            if (!text.startsWith(word, at)) {
                throw new IllegalArgumentException("bad literal");
            }
            at += word.length();
            return value;
        }

        private char peek() {
            if (at >= text.length()) {
                throw new IllegalArgumentException("unexpected eof");
            }
            return text.charAt(at);
        }

        private char next() {
            char c = peek();
            at++;
            return c;
        }

        private void expect(char c) {
            if (next() != c) {
                throw new IllegalArgumentException("expected '" + c + "'");
            }
        }

        private void skipSpace() {
            while (at < text.length()) {
                char c = text.charAt(at);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    at++;
                } else {
                    return;
                }
            }
        }
    }
}
