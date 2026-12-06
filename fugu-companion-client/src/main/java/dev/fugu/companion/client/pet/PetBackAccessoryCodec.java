package dev.fugu.companion.client.pet;

import dev.fugu.companion.client.pet.PetBackAccessorySnapshot.BackEntry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Binary framing and zero-dependency JSON codec for {@code fugu:pet_back_s2c} ({@code FPB1} v1).
 *
 * <p>Envelope: 4B magic {@code FPB1} + 1B version {@code 1} + 4B big-endian payload length
 * ({@code 0 <= len <= 32768}) + UTF-8 JSON.
 */
public final class PetBackAccessoryCodec {
    public static final String S2C_CHANNEL = "fugu:pet_back_s2c";

    public static final int MAGIC = 0x46504231; // FPB1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 9; // 4B magic + 1B version + 4B int length
    public static final int MAX_PAYLOAD_BYTES = 32_768;

    private PetBackAccessoryCodec() {}

    public static byte[] encode(PetBackAccessorySnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        if (snapshot.version() != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported FPB1 version: " + snapshot.version());
        }
        String json = toJson(snapshot);
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException(
                    "pet_back_s2c payload exceeds " + MAX_PAYLOAD_BYTES + " bytes: " + utf8.length);
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC);
        buf.put((byte) PROTOCOL_VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static PetBackAccessorySnapshot decode(byte[] bytes) {
        if (bytes == null || bytes.length < HEADER_BYTES) {
            throw new IllegalArgumentException(
                    "pet_back_s2c frame too short: " + (bytes == null ? -1 : bytes.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != MAGIC) {
            throw new IllegalArgumentException(
                    "unexpected pet_back_s2c magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported pet_back_s2c version: " + version);
        }
        int len = buf.getInt();
        if (len < 0 || len > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("pet_back_s2c length out of range: " + len);
        }
        if (bytes.length != HEADER_BYTES + len) {
            throw new IllegalArgumentException(
                    "pet_back_s2c frame length mismatch: expected "
                            + (HEADER_BYTES + len)
                            + ", got "
                            + bytes.length);
        }
        String json = decodeUtf8Strict(bytes, HEADER_BYTES, len);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalArgumentException("pet_back_s2c root JSON must be an object");
        }
        int jsonVersion = asInt(root.get("v"), PROTOCOL_VERSION);
        if (jsonVersion != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported pet_back_s2c JSON version: " + jsonVersion);
        }
        List<BackEntry> entries = parseEntries(root.get("entries"));
        return new PetBackAccessorySnapshot(PROTOCOL_VERSION, entries);
    }

    private static List<BackEntry> parseEntries(Object rawEntries) {
        if (rawEntries == null) {
            return List.of();
        }
        if (!(rawEntries instanceof List<?> list)) {
            throw new IllegalArgumentException("pet_back_s2c entries must be an array");
        }
        List<BackEntry> entries = new ArrayList<>(Math.min(list.size(), PetBackAccessorySnapshot.MAX_ENTRIES));
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                entries.add(toBackEntry(map));
                if (entries.size() >= PetBackAccessorySnapshot.MAX_ENTRIES) {
                    break;
                }
            }
        }
        return entries;
    }

    private static BackEntry toBackEntry(Map<?, ?> m) {
        List<String> fallbackUuids = parseFallbackUuids(m.get("fallbackDisplayUuids"));
        return new BackEntry(
                asString(m.get("playerUuid")),
                asString(m.get("petEntityUuid")),
                asString(m.get("species")),
                asString(m.get("carrierStyle")),
                asString(m.get("petName")),
                asInt(m.get("bondLevel"), 1),
                asInt(m.get("primaryColor"), 0),
                asInt(m.get("secondaryColor"), 0),
                asInt(m.get("accentColor"), 0),
                asString(m.get("variantKey")),
                asBoolean(m.get("hasHelmet"), false),
                asInt(m.get("helmetColor"), 0),
                asBoolean(m.get("hasWeapon"), false),
                asString(m.get("weaponMaterial")),
                fallbackUuids);
    }

    private static List<String> parseFallbackUuids(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("fallbackDisplayUuids must be an array");
        }
        List<String> out = new ArrayList<>(Math.min(list.size(), PetBackAccessorySnapshot.MAX_FALLBACK_UUIDS));
        for (Object item : list) {
            if (item instanceof String s && !s.isBlank()) {
                out.add(s);
                if (out.size() >= PetBackAccessorySnapshot.MAX_FALLBACK_UUIDS) {
                    break;
                }
            }
        }
        return out;
    }

    private static String toJson(PetBackAccessorySnapshot s) {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        appendField(sb, "v", s.version(), true);
        sb.append(",\"entries\":[");
        for (int i = 0; i < s.entries().size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendBackEntry(sb, s.entries().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendBackEntry(StringBuilder sb, BackEntry e) {
        sb.append('{');
        appendField(sb, "playerUuid", e.playerUuid(), true);
        appendField(sb, "petEntityUuid", e.petEntityUuid(), false);
        appendField(sb, "species", e.species(), false);
        appendField(sb, "carrierStyle", e.carrierStyle(), false);
        appendField(sb, "petName", e.petName(), false);
        appendField(sb, "bondLevel", e.bondLevel(), false);
        appendField(sb, "primaryColor", e.primaryColor(), false);
        appendField(sb, "secondaryColor", e.secondaryColor(), false);
        appendField(sb, "accentColor", e.accentColor(), false);
        appendField(sb, "variantKey", e.variantKey(), false);
        appendField(sb, "hasHelmet", e.hasHelmet(), false);
        appendField(sb, "helmetColor", e.helmetColor(), false);
        appendField(sb, "hasWeapon", e.hasWeapon(), false);
        appendField(sb, "weaponMaterial", e.weaponMaterial(), false);
        sb.append(",\"fallbackDisplayUuids\":[");
        for (int i = 0; i < e.fallbackDisplayUuids().size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendJsonString(sb, e.fallbackDisplayUuids().get(i));
        }
        sb.append("]}");
    }

    private static void appendField(StringBuilder sb, String key, String value, boolean first) {
        appendKey(sb, key, first);
        appendJsonString(sb, value);
    }

    private static void appendField(StringBuilder sb, String key, int value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, boolean value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendKey(StringBuilder sb, String key, boolean first) {
        if (!first) {
            sb.append(',');
        }
        appendJsonString(sb, key);
        sb.append(':');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        String s = value == null ? "" : value;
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

    private static String asString(Object value) {
        return value instanceof String s ? s : "";
    }

    private static int asInt(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("integer out of range: " + l);
            }
            return l.intValue();
        }
        if (value instanceof Integer i) {
            return i;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("expected integer, got: " + d);
            }
            return (int) d.doubleValue();
        }
        throw new IllegalArgumentException("expected integer, got: " + value);
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("unexpected trailing JSON content at " + pos);
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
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
                    throw new IllegalArgumentException("unexpected JSON char '" + c + "' at " + pos);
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
                    throw new IllegalArgumentException("expected string key at " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}' at " + pos);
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
                throw new IllegalArgumentException("expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("incomplete \\u escape at " + pos);
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            for (int h = 0; h < 4; h++) {
                                char hc = hex.charAt(h);
                                boolean isHex =
                                        (hc >= '0' && hc <= '9')
                                                || (hc >= 'a' && hc <= 'f')
                                                || (hc >= 'A' && hc <= 'F');
                                if (!isHex) {
                                    throw new IllegalArgumentException("invalid \\u escape: " + hex);
                                }
                            }
                            out.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("invalid JSON escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.parseDouble(raw);
                }
                return Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                try {
                    return Double.parseDouble(raw);
                } catch (NumberFormatException ex2) {
                    throw new IllegalArgumentException("invalid number: " + raw, ex2);
                }
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("unexpected token at " + pos);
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
                throw new IllegalArgumentException("expected '" + ch + "' at " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
