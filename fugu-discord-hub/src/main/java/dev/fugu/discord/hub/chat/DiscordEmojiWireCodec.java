package dev.fugu.discord.hub.chat;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Wire codec for {@code fugu:discord_emoji_s2c} ({@code FDE1} v1).
 *
 * <p>Format: 4-byte magic {@code 0x46444531} ({@code FDE1}) + 1-byte version ({@code 1}) +
 * strict UTF-8 JSON body (max 262,144 bytes). Never carries guild IDs, CDN URLs, or image bytes.
 */
public final class DiscordEmojiWireCodec {
    public static final String CHANNEL = "fugu:discord_emoji_s2c";
    public static final int MAGIC = 0x46444531;
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_BYTES = 262_144;
    public static final int DEFAULT_MAX_FPS = 15;
    public static final int DEFAULT_MAX_FRAMES = 32;

    public record WireEmoji(
            String id, String name, String alias, boolean animated, boolean usable) {
        public WireEmoji {
            validateEmojiFields(id, name, alias);
        }
    }

    public record CatalogPayload(
            int version,
            String catalogVersion,
            boolean animatedDefault,
            int maxFps,
            int maxFrames,
            List<WireEmoji> emojis) {
        public CatalogPayload {
            if (version != PROTOCOL_VERSION) {
                throw new IllegalArgumentException("unsupported version: " + version);
            }
            if (catalogVersion == null || catalogVersion.isBlank()) {
                throw new IllegalArgumentException("catalogVersion required");
            }
            if (maxFps <= 0) {
                throw new IllegalArgumentException("maxFps must be positive");
            }
            if (maxFrames <= 0) {
                throw new IllegalArgumentException("maxFrames must be positive");
            }
            emojis = emojis == null ? List.of() : List.copyOf(emojis);
        }
    }

    private DiscordEmojiWireCodec() {}

    public static CatalogPayload buildPayload(
            EmojiCatalog catalog,
            Set<String> memberRoleIds,
            boolean linked,
            boolean animatedDefault,
            int maxFps,
            int maxFrames) {
        EmojiCatalog effective = catalog == null ? new EmojiCatalog() : catalog;
        List<EmojiCatalog.Entry> all = effective.all();
        List<WireEmoji> wires = new ArrayList<>(all.size());
        for (EmojiCatalog.Entry entry : all) {
            wires.add(
                    new WireEmoji(
                            entry.id(),
                            entry.name(),
                            entry.alias(),
                            entry.animated(),
                            effective.canUse(entry, memberRoleIds, linked)));
        }
        return new CatalogPayload(
                PROTOCOL_VERSION,
                effective.catalogVersion(),
                animatedDefault,
                maxFps,
                maxFrames,
                wires);
    }

    public static byte[] encode(CatalogPayload payload) {
        if (payload == null) {
            throw new IllegalArgumentException("payload required");
        }
        StringBuilder json = new StringBuilder(256);
        json.append("{\"version\":").append(payload.version());
        json.append(",\"catalogVersion\":");
        appendJsonString(json, payload.catalogVersion());
        json.append(",\"animatedDefault\":").append(payload.animatedDefault());
        json.append(",\"maxFps\":").append(payload.maxFps());
        json.append(",\"maxFrames\":").append(payload.maxFrames());
        json.append(",\"emojis\":[");
        List<WireEmoji> emojis = payload.emojis();
        for (int i = 0; i < emojis.size(); i++) {
            WireEmoji e = emojis.get(i);
            if (e == null) {
                throw new IllegalArgumentException("null emoji element");
            }
            validateEmojiFields(e.id(), e.name(), e.alias());
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"id\":");
            appendJsonString(json, e.id());
            json.append(",\"name\":");
            appendJsonString(json, e.name());
            json.append(",\"alias\":");
            appendJsonString(json, e.alias());
            json.append(",\"animated\":").append(e.animated());
            json.append(",\"usable\":").append(e.usable());
            json.append('}');
        }
        json.append("]}");
        byte[] body;
        try {
            ByteBuffer encoded =
                    StandardCharsets.UTF_8
                            .newEncoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .encode(CharBuffer.wrap(json));
            body = new byte[encoded.remaining()];
            encoded.get(body);
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-16 sequence in payload", ex);
        }
        if (HEADER_BYTES + body.length > MAX_BYTES) {
            throw new IllegalArgumentException(
                    "payload exceeds MAX_BYTES: " + (HEADER_BYTES + body.length));
        }
        byte[] packet = new byte[HEADER_BYTES + body.length];
        packet[0] = (byte) ((MAGIC >>> 24) & 0xFF);
        packet[1] = (byte) ((MAGIC >>> 16) & 0xFF);
        packet[2] = (byte) ((MAGIC >>> 8) & 0xFF);
        packet[3] = (byte) (MAGIC & 0xFF);
        packet[4] = (byte) (payload.version() & 0xFF);
        System.arraycopy(body, 0, packet, HEADER_BYTES, body.length);
        return packet;
    }

    public static CatalogPayload decode(byte[] bytes) {
        if (bytes == null || bytes.length < HEADER_BYTES || bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("invalid payload length");
        }
        int magic =
                ((bytes[0] & 0xFF) << 24)
                        | ((bytes[1] & 0xFF) << 16)
                        | ((bytes[2] & 0xFF) << 8)
                        | (bytes[3] & 0xFF);
        if (magic != MAGIC) {
            throw new IllegalArgumentException("invalid magic");
        }
        int version = bytes[4] & 0xFF;
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported version: " + version);
        }
        String json;
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, HEADER_BYTES, bytes.length - HEADER_BYTES));
            json = decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 payload", ex);
        }
        JsonParser parser = new JsonParser(json);
        Map<String, Object> root = parser.parseObjectEnd();
        int jsonVersion = requireInt(root, "version");
        if (jsonVersion != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("version mismatch: " + jsonVersion);
        }
        String catalogVersion = requireString(root, "catalogVersion");
        boolean animatedDefault = requireBoolean(root, "animatedDefault");
        int maxFps = requireInt(root, "maxFps");
        int maxFrames = requireInt(root, "maxFrames");
        List<Object> rawEmojis = requireArray(root, "emojis");
        List<WireEmoji> emojis = new ArrayList<>(rawEmojis.size());
        for (Object item : rawEmojis) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("emoji item must be object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> obj = (Map<String, Object>) map;
            emojis.add(
                    new WireEmoji(
                            requireString(obj, "id"),
                            requireString(obj, "name"),
                            requireString(obj, "alias"),
                            requireBoolean(obj, "animated"),
                            requireBoolean(obj, "usable")));
        }
        return new CatalogPayload(
                jsonVersion, catalogVersion, animatedDefault, maxFps, maxFrames, emojis);
    }

    private static void validateEmojiFields(String id, String name, String alias) {
        if (id == null || !EmojiCatalog.ID.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid emoji id");
        }
        if (name == null || !EmojiCatalog.NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("invalid emoji name");
        }
        if (alias == null || !EmojiCatalog.NAME.matcher(alias).matches()) {
            throw new IllegalArgumentException("invalid emoji alias");
        }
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

    private static String requireString(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (!(value instanceof String str)) {
            throw new IllegalArgumentException("missing or invalid string: " + key);
        }
        return str;
    }

    private static boolean requireBoolean(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (!(value instanceof Boolean b)) {
            throw new IllegalArgumentException("missing or invalid boolean: " + key);
        }
        return b;
    }

    private static int requireInt(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (!(value instanceof Number n)) {
            throw new IllegalArgumentException("missing or invalid int: " + key);
        }
        long l = n.longValue();
        if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("int out of range: " + key);
        }
        return (int) l;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> requireArray(Map<String, Object> obj, String key) {
        Object value = obj.get(key);
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("missing or invalid array: " + key);
        }
        return (List<Object>) list;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 16;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Map<String, Object> parseObjectEnd() {
            skipWs();
            Map<String, Object> map = parseObject(0);
            skipWs();
            if (pos != src.length()) {
                throw new IllegalArgumentException("trailing characters at " + pos);
            }
            return map;
        }

        private Object parseValue(int depth) {
            skipWs();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth);
                case '[' -> parseArray(depth);
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject(int depth) {
            if (depth >= MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(':');
                Object value = parseValue(depth + 1);
                map.put(key, value);
                skipWs();
                if (peek('}')) {
                    pos++;
                    return map;
                }
                expect(',');
            }
        }

        private List<Object> parseArray(int depth) {
            if (depth >= MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth + 1));
                skipWs();
                if (peek(']')) {
                    pos++;
                    return list;
                }
                expect(',');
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
                if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control char in JSON string");
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("dangling escape");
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
                            char unit = parseHexEscape();
                            if (Character.isHighSurrogate(unit)) {
                                if (pos + 6 > src.length()
                                        || src.charAt(pos) != '\\'
                                        || src.charAt(pos + 1) != 'u') {
                                    throw new IllegalArgumentException(
                                            "unpaired high surrogate in JSON string");
                                }
                                pos += 2;
                                char low = parseHexEscape();
                                if (!Character.isLowSurrogate(low)) {
                                    throw new IllegalArgumentException(
                                            "unpaired high surrogate in JSON string");
                                }
                                out.append(unit).append(low);
                            } else if (Character.isLowSurrogate(unit)) {
                                throw new IllegalArgumentException(
                                        "unpaired low surrogate in JSON string");
                            } else {
                                out.append(unit);
                            }
                        }
                        default -> throw new IllegalArgumentException("invalid escape: " + esc);
                    }
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Boolean parseBoolean() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("invalid boolean at " + pos);
        }

        private Object parseNull() {
            if (src.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw new IllegalArgumentException("invalid null at " + pos);
        }

        private char parseHexEscape() {
            if (pos + 4 > src.length()) {
                throw new IllegalArgumentException("short unicode escape");
            }
            String hex = src.substring(pos, pos + 4);
            for (int i = 0; i < 4; i++) {
                char h = hex.charAt(i);
                boolean isHex =
                        (h >= '0' && h <= '9')
                                || (h >= 'a' && h <= 'f')
                                || (h >= 'A' && h <= 'F');
                if (!isHex) {
                    throw new IllegalArgumentException("invalid unicode escape");
                }
            }
            pos += 4;
            return (char) Integer.parseInt(hex, 16);
        }

        private Long parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            int digitsStart = pos;
            if (pos >= src.length()) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            char first = src.charAt(pos);
            if (first == '0') {
                pos++;
                if (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("leading zero in number at " + start);
                }
            } else if (first >= '1' && first <= '9') {
                pos++;
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    pos++;
                }
            } else {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (pos == digitsStart) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            try {
                return Long.parseLong(src.substring(start, pos));
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("invalid integer", ex);
            }
        }

        private static boolean isAsciiDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private void skipWs() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char expected) {
            return pos < src.length() && src.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (pos >= src.length() || src.charAt(pos) != expected) {
                throw new IllegalArgumentException("expected '" + expected + "' at " + pos);
            }
            pos++;
        }
    }
}
