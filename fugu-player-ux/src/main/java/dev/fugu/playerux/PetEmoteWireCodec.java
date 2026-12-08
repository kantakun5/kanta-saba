package dev.fugu.playerux;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Zero-dependency server-side codec for real-time 144 FPS petting / washi-washi emote sync:
 * {@code fugu:pet_emote_s2c} ({@code FPE1} v1) and {@code fugu:pet_emote_c2s} ({@code FPC1} v1).
 *
 * <p>Wire-identical to {@code dev.fugu.companion.client.pet.PetEmoteCodec}.
 */
public final class PetEmoteWireCodec {
    public static final String EMOTE_S2C_CHANNEL = "fugu:pet_emote_s2c";
    public static final String EMOTE_C2S_CHANNEL = "fugu:pet_emote_c2s";

    public static final int MAGIC_S2C = 0x46504531; // FPE1
    public static final int MAGIC_C2S = 0x46504331; // FPC1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 32_768;
    public static final int MAX_C2S_BYTES = 1_024;
    public static final int MAX_ENTRIES = 32;

    public static final String ACTION_START_SOFT = "START_SOFT";
    public static final String ACTION_ESCALATE_WASHI = "ESCALATE_WASHI";
    public static final String ACTION_FINISH_CLIMAX = "FINISH_CLIMAX";
    public static final String ACTION_STOP = "STOP";
    public static final String ACTION_QUICK_PET = "QUICK_PET";

    public static final String PHASE_SOFT = "SOFT";
    public static final String PHASE_WASHIWASHI = "WASHIWASHI";
    public static final String PHASE_CLIMAX = "CLIMAX";

    private static final Set<String> VALID_ACTIONS =
            Set.of(
                    ACTION_START_SOFT,
                    ACTION_ESCALATE_WASHI,
                    ACTION_FINISH_CLIMAX,
                    ACTION_STOP,
                    ACTION_QUICK_PET);

    private static final Set<String> VALID_PHASES =
            Set.of(PHASE_SOFT, PHASE_WASHIWASHI, PHASE_CLIMAX);

    private PetEmoteWireCodec() {}

    public record PetEmoteAction(String action, String petEntityUuid, double progress) {
        public PetEmoteAction {
            action = action == null ? "" : action.trim().toUpperCase(Locale.ROOT);
            petEntityUuid = petEntityUuid == null ? "" : petEntityUuid.trim();
            progress = Double.isFinite(progress) ? Math.max(0.0d, Math.min(1.0d, progress)) : 0.0d;
        }

        public boolean isValid() {
            if (!VALID_ACTIONS.contains(action)) {
                return false;
            }
            if (petEntityUuid.length() > 64) {
                return false;
            }
            if (!ACTION_STOP.equals(action) && petEntityUuid.isEmpty()) {
                return false;
            }
            return true;
        }
    }

    public record PetEmoteEntry(
            String playerUuid,
            String petEntityUuid,
            String species,
            String phase,
            double progress,
            int elapsedMs,
            int durationMs,
            boolean happy) {
        public PetEmoteEntry {
            playerUuid = safe(playerUuid);
            petEntityUuid = safe(petEntityUuid);
            species = safe(species).toUpperCase(Locale.ROOT);
            String normPhase = safe(phase).toUpperCase(Locale.ROOT);
            phase = VALID_PHASES.contains(normPhase) ? normPhase : PHASE_SOFT;
            progress = Double.isFinite(progress) ? Math.max(0.0d, Math.min(1.0d, progress)) : 0.0d;
            elapsedMs = Math.max(0, Math.min(30_000, elapsedMs));
            durationMs = Math.max(200, Math.min(15_000, durationMs));
        }
    }

    public static byte[] encodeActionC2S(PetEmoteAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid pet_emote_c2s action: " + action);
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append('{');
        appendField(sb, "action", action.action(), true);
        appendField(sb, "petEntityUuid", action.petEntityUuid(), false);
        appendField(sb, "progress", action.progress(), false);
        sb.append('}');
        return frame(MAGIC_C2S, sb.toString(), MAX_C2S_BYTES, "pet_emote_c2s");
    }

    public static PetEmoteAction decodeActionC2S(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "pet_emote_c2s");
        PetEmoteAction action =
                new PetEmoteAction(
                        asString(root.get("action")),
                        asString(root.get("petEntityUuid")),
                        asDouble(root.get("progress"), 0.0d));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid pet_emote_c2s action: " + action);
        }
        return action;
    }

    public static byte[] encodeSnapshotS2C(List<PetEmoteEntry> entries) {
        List<PetEmoteEntry> list =
                entries == null || entries.isEmpty()
                        ? List.of()
                        : entries.stream().filter(Objects::nonNull).limit(MAX_ENTRIES).toList();
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"v\":").append(PROTOCOL_VERSION).append(",\"entries\":[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            PetEmoteEntry e = list.get(i);
            sb.append('{');
            appendField(sb, "playerUuid", e.playerUuid(), true);
            appendField(sb, "petEntityUuid", e.petEntityUuid(), false);
            appendField(sb, "species", e.species(), false);
            appendField(sb, "phase", e.phase(), false);
            appendField(sb, "progress", e.progress(), false);
            appendField(sb, "elapsedMs", e.elapsedMs(), false);
            appendField(sb, "durationMs", e.durationMs(), false);
            appendField(sb, "happy", e.happy(), false);
            sb.append('}');
        }
        sb.append("]}");
        return frame(MAGIC_S2C, sb.toString(), MAX_S2C_BYTES, "pet_emote_s2c");
    }

    public static List<PetEmoteEntry> decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "pet_emote_s2c");
        List<PetEmoteEntry> out = new ArrayList<>();
        if (root.get("entries") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    out.add(
                            new PetEmoteEntry(
                                    asString(m.get("playerUuid")),
                                    asString(m.get("petEntityUuid")),
                                    asString(m.get("species")),
                                    asString(m.get("phase")),
                                    asDouble(m.get("progress"), 0.0d),
                                    asInt(m.get("elapsedMs"), 0),
                                    asInt(m.get("durationMs"), 1200),
                                    asBoolean(m.get("happy"), false)));
                    if (out.size() >= MAX_ENTRIES) {
                        break;
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    private static byte[] frame(int magic, String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > maxBytes) {
            throw new IllegalArgumentException(label + " payload exceeds " + maxBytes + " bytes");
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(magic);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    private static Map<?, ?> unframeObject(byte[] payload, int expectedMagic, int maxBytes, String label) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > maxBytes) {
            throw new IllegalArgumentException(label + " payload length out of range");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException("unexpected " + label + " magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new MiniJson(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(label + " root JSON must be an object");
        }
        return rawMap;
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static void appendField(StringBuilder sb, String key, String value, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':');
        appendJsonString(sb, value);
    }

    private static void appendField(StringBuilder sb, String key, int value, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':').append(value);
    }

    private static void appendField(StringBuilder sb, String key, double value, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':').append(Double.isFinite(value) ? value : 0.0d);
    }

    private static void appendField(StringBuilder sb, String key, boolean value, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':').append(value);
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        String s = value == null ? "" : value;
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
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

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, length));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 payload", ex);
        }
    }

    private static String asString(Object v) {
        return v instanceof String s ? s : "";
    }

    private static int asInt(Object v, int fallback) {
        if (v instanceof Number n) {
            return n.intValue();
        }
        return fallback;
    }

    private static double asDouble(Object v, double fallback) {
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : fallback;
        }
        return fallback;
    }

    private static boolean asBoolean(Object v, boolean fallback) {
        return v instanceof Boolean b ? b : fallback;
    }

    private static final class MiniJson {
        private final String src;
        private int pos;

        MiniJson(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skip();
            Object v = parseValue(0);
            skip();
            if (pos != src.length()) {
                throw new IllegalArgumentException("trailing JSON at " + pos);
            }
            return v;
        }

        private Object parseValue(int depth) {
            if (depth > 16) throw new IllegalArgumentException("JSON too deep");
            skip();
            if (pos >= src.length()) throw new IllegalArgumentException("unexpected EOF");
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skip();
            if (pos < src.length() && src.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skip();
                String k = parseString();
                skip();
                expect(':');
                map.put(k, parseValue(depth));
                skip();
                if (pos < src.length() && src.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                expect('}');
                return map;
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skip();
            if (pos < src.length() && src.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skip();
                if (pos < src.length() && src.charAt(pos) == ',') {
                    pos++;
                    continue;
                }
                expect(']');
                return list;
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') return out.toString();
                if (c == '\\') {
                    if (pos >= src.length()) throw new IllegalArgumentException("bad escape");
                    char e = src.charAt(pos++);
                    switch (e) {
                        case '"', '\\', '/' -> out.append(e);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) throw new IllegalArgumentException("bad unicode escape");
                            out.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("bad escape: " + e);
                    }
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Number parseNumber() {
            int start = pos;
            if (pos < src.length() && src.charAt(pos) == '-') pos++;
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            boolean flt = false;
            if (pos < src.length() && src.charAt(pos) == '.') {
                flt = true;
                pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            }
            if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                flt = true;
                pos++;
                if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            if (raw.isEmpty() || "-".equals(raw)) throw new IllegalArgumentException("bad number");
            return flt ? Double.parseDouble(raw) : Long.parseLong(raw);
        }

        private Object literal(String lit, Object val) {
            if (!src.startsWith(lit, pos)) throw new IllegalArgumentException("bad token");
            pos += lit.length();
            return val;
        }

        private void skip() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) pos++;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected '" + ch + "' at " + pos);
            }
            pos++;
        }
    }
}
