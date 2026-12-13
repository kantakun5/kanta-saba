package dev.fugu.contracts.blocks;

import dev.fugu.contracts.codec.CanonicalJson;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Shared Block Studio wire codec: 5-byte header (4-byte big-endian magic + 1-byte version=1)
 * followed by strict UTF-8 JSON. Item-count caps and real byte caps (header included) are
 * enforced independently. Image binary / Base64 payloads are forbidden on every channel.
 */
public final class BlockWireProtocol {
    public static final int WIRE_VERSION = 1;
    public static final int HEADER_BYTES = 5;

    // Channel ids / magics / byte caps (mirrored on BlockWireChannel).
    public static final String CHANNEL_STUDIO_S2C = "fugu:block_studio_s2c";
    public static final String CHANNEL_STUDIO_C2S = "fugu:block_studio_c2s";
    public static final String CHANNEL_META_S2C = "fugu:block_meta_s2c";
    public static final String CHANNEL_CHUNK_S2C = "fugu:block_chunk_s2c";
    public static final String CHANNEL_DELTA_S2C = "fugu:block_delta_s2c";
    public static final int MAGIC_FBS1 = 0x46425331;
    public static final int MAGIC_FBA1 = 0x46424131;
    public static final int MAGIC_FBM1 = 0x46424D31;
    public static final int MAGIC_FBC1 = 0x46424331;
    public static final int MAGIC_FBD1 = 0x46424431;
    public static final int MAX_STUDIO_S2C_BYTES = 65_536;
    public static final int MAX_STUDIO_C2S_BYTES = 8_192;
    public static final int MAX_META_S2C_BYTES = 65_536;
    public static final int MAX_CHUNK_S2C_BYTES = 65_536;
    public static final int MAX_DELTA_S2C_BYTES = 4_096;

    // Independent item-count caps.
    public static final int MAX_CATALOG_PAGE_ITEMS = 24;
    public static final int MAX_META_ITEMS = 64;
    public static final int MAX_CHUNK_BLOCKS = 512;
    public static final int MAX_CHUNK_PALETTE = 512;
    public static final int MAX_DELTA_CHANGES = 32;

    // String byte caps (UTF-8). Sized so worst-case pages still fit the byte caps above;
    // BlockWireProtocolTest proves this for max-count / max-length payloads.
    public static final int MAX_BLOCK_DEF_ID_BYTES = 48;
    public static final int MAX_DISPLAY_NAME_BYTES = 256;
    public static final int MAX_HOST_MATERIAL_KEY_BYTES = 48;
    public static final int MAX_WORLD_KEY_BYTES = 64;
    public static final int MAX_TOKEN_REF_BYTES = 128;
    public static final int MAX_REQUEST_ID_BYTES = 64;
    public static final int MAX_DRAFT_ID_BYTES = 64;
    public static final int MAX_ORDER_ID_BYTES = 64;
    public static final int MAX_SHA256_BYTES = 64;
    public static final int MAX_PROMPT_BYTES = 960; // 240 chars * 4 UTF-8 bytes

    private static final int MAX_JSON_DEPTH = 32;
    private static final Set<String> FORBIDDEN_KEY_FRAGMENTS = Set.of(
            "base64", "pngbytes", "png_bytes", "imagebytes", "image_bytes", "binary", "imagedata", "image_data");

    private BlockWireProtocol() {}

    // ----- Encoding -----

    /** Encodes a payload map as header + canonical strict-UTF-8 JSON, enforcing the byte cap. */
    public static byte[] encodeFrame(BlockWireChannel channel, Map<String, Object> payload) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(payload, "payload");
        rejectForbiddenPayload(payload);
        String json = CanonicalJson.encode(payload);
        return encodeFrameJson(channel, json);
    }

    /** Encodes an already-serialised JSON string after strict parsing. */
    public static byte[] encodeFrameJson(BlockWireChannel channel, String json) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(json, "json");
        // Strict parse first: rejects duplicate keys, floats, malformed escapes, trailing junk.
        Object parsed = parseStrictJson(json);
        rejectForbiddenPayload(parsed);
        byte[] body = strictUtf8Bytes(json);
        int total = HEADER_BYTES + body.length;
        if (total > channel.maxBytes()) {
            throw new IllegalArgumentException(
                    "frame for " + channel.channelId() + " exceeds " + channel.maxBytes() + " bytes: " + total);
        }
        byte[] frame = new byte[total];
        frame[0] = (byte) (channel.magic() >>> 24);
        frame[1] = (byte) (channel.magic() >>> 16);
        frame[2] = (byte) (channel.magic() >>> 8);
        frame[3] = (byte) channel.magic();
        frame[4] = (byte) WIRE_VERSION;
        System.arraycopy(body, 0, frame, HEADER_BYTES, body.length);
        return frame;
    }

    // ----- Decoding -----

    private record DecodedFrame(String json, Object parsed) {}

    /** Single-pass decode: header/UTF-8 checks, one strict parse, forbidden-payload screening. */
    private static DecodedFrame decodeOnce(BlockWireChannel expected, byte[] frame) {
        Objects.requireNonNull(expected, "expected");
        if (frame == null || frame.length < HEADER_BYTES) {
            throw new IllegalArgumentException("frame too short");
        }
        if (frame.length > expected.maxBytes()) {
            throw new IllegalArgumentException(
                    "frame for " + expected.channelId() + " exceeds " + expected.maxBytes() + " bytes: " + frame.length);
        }
        int magic = ((frame[0] & 0xFF) << 24) | ((frame[1] & 0xFF) << 16) | ((frame[2] & 0xFF) << 8) | (frame[3] & 0xFF);
        if (magic != expected.magic()) {
            throw new IllegalArgumentException("wire magic mismatch for " + expected.channelId());
        }
        if ((frame[4] & 0xFF) != WIRE_VERSION) {
            throw new IllegalArgumentException("unsupported wire version: " + (frame[4] & 0xFF));
        }
        String json;
        try {
            json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(frame, HEADER_BYTES, frame.length - HEADER_BYTES))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("frame body is not strict UTF-8", ex);
        }
        Object parsed = parseStrictJson(json);
        rejectForbiddenPayload(parsed);
        return new DecodedFrame(json, parsed);
    }

    /** Validates header + strict UTF-8 and returns the JSON text. */
    public static String decodeFrameToJson(BlockWireChannel expected, byte[] frame) {
        return decodeOnce(expected, frame).json();
    }

    /** Decodes a frame and requires a top-level JSON object. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> decodeFrame(BlockWireChannel expected, byte[] frame) {
        Object parsed = decodeOnce(expected, frame).parsed();
        if (!(parsed instanceof Map)) {
            throw new IllegalArgumentException("frame payload must be a JSON object");
        }
        return (Map<String, Object>) parsed;
    }

    /** Decodes a frame and rejects any top-level key outside {@code allowedKeys}. */
    public static Map<String, Object> decodeFrame(
            BlockWireChannel expected, byte[] frame, Set<String> allowedKeys) {
        Map<String, Object> payload = decodeFrame(expected, frame);
        for (String key : payload.keySet()) {
            if (!allowedKeys.contains(key)) {
                throw new IllegalArgumentException("unknown wire key: " + key);
            }
        }
        return payload;
    }

    // ----- Strict JSON parser (integers only; no floats, no duplicates, no trailing data) -----

    public static Object parseStrictJson(String json) {
        if (json == null) {
            throw new IllegalArgumentException("json must not be null");
        }
        StrictParser parser = new StrictParser(json);
        parser.skipWhitespace();
        Object value = parser.parseValue(0);
        parser.skipWhitespace();
        if (!parser.atEnd()) {
            throw new IllegalArgumentException("trailing data after JSON value");
        }
        return value;
    }

    /** Rejects Base64/image/binary keys and inline data-URI / PNG-signature string values. */
    public static void rejectForbiddenPayload(Object value) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                String lower = key.toLowerCase(java.util.Locale.ROOT);
                for (String fragment : FORBIDDEN_KEY_FRAGMENTS) {
                    if (lower.contains(fragment)) {
                        throw new IllegalArgumentException("forbidden wire key (binary/Base64): " + key);
                    }
                }
                rejectForbiddenPayload(entry.getValue());
            }
        } else if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                rejectForbiddenPayload(item);
            }
        } else if (value instanceof String s) {
            String stripped = s.stripLeading();
            String lower = stripped.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("data:image") || lower.startsWith("data:application")
                    || stripped.startsWith("iVBORw0")) {
                throw new IllegalArgumentException("binary/Base64 image payloads are forbidden on the wire");
            }
        }
    }

    public static byte[] strictUtf8Bytes(String value) {
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(value));
            byte[] out = new byte[encoded.remaining()];
            encoded.get(out);
            return out;
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("string is not encodable as strict UTF-8", ex);
        }
    }

    public static int utf8Length(String value) {
        if (value == null) {
            return 0;
        }
        return strictUtf8Bytes(value).length;
    }

    public static void validateUtf8ByteLength(String value, int maxBytes, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " must not be null");
        }
        int len = utf8Length(value);
        if (len > maxBytes) {
            throw new IllegalArgumentException(field + " exceeds " + maxBytes + " UTF-8 bytes: " + len);
        }
    }

    public static byte[] headerFor(BlockWireChannel channel) {
        return Arrays.copyOf(encodeFrameJson(channel, "{}"), HEADER_BYTES);
    }

    private static final class StrictParser {
        private final String input;
        private int pos;

        StrictParser(String input) {
            this.input = input;
        }

        boolean atEnd() {
            return pos >= input.length();
        }

        void skipWhitespace() {
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    return;
                }
            }
        }

        Object parseValue(int depth) {
            if (depth > MAX_JSON_DEPTH) {
                throw new IllegalArgumentException("JSON nesting too deep");
            }
            if (atEnd()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = input.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth);
                case '[' -> parseArray(depth);
                case '"' -> parseString();
                case 't' -> {
                    expectLiteral("true");
                    yield Boolean.TRUE;
                }
                case 'f' -> {
                    expectLiteral("false");
                    yield Boolean.FALSE;
                }
                case 'n' -> {
                    expectLiteral("null");
                    yield null;
                }
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject(int depth) {
            expectChar('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (!atEnd() && input.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = parseString();
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("duplicate JSON key: " + key);
                }
                skipWhitespace();
                expectChar(':');
                skipWhitespace();
                Object value = parseValue(depth + 1);
                map.put(key, value);
                skipWhitespace();
                if (atEnd()) {
                    throw new IllegalArgumentException("unterminated JSON object");
                }
                char next = input.charAt(pos);
                if (next == '}') {
                    pos++;
                    return map;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("expected ',' or '}' in JSON object");
                }
                pos++;
            }
        }

        private List<Object> parseArray(int depth) {
            expectChar('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (!atEnd() && input.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (true) {
                skipWhitespace();
                list.add(parseValue(depth + 1));
                skipWhitespace();
                if (atEnd()) {
                    throw new IllegalArgumentException("unterminated JSON array");
                }
                char next = input.charAt(pos);
                if (next == ']') {
                    pos++;
                    return list;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("expected ',' or ']' in JSON array");
                }
                pos++;
            }
        }

        private String parseString() {
            expectChar('"');
            StringBuilder sb = new StringBuilder();
            while (true) {
                if (atEnd()) {
                    throw new IllegalArgumentException("unterminated JSON string");
                }
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in JSON string");
                }
                if (c == '\\') {
                    sb.append(parseEscape());
                } else {
                    if (Character.isHighSurrogate(c)) {
                        if (atEnd() || !Character.isLowSurrogate(input.charAt(pos))) {
                            throw new IllegalArgumentException("lone surrogate in JSON string");
                        }
                        sb.append(c).append(input.charAt(pos++));
                    } else if (Character.isLowSurrogate(c)) {
                        throw new IllegalArgumentException("lone surrogate in JSON string");
                    } else {
                        sb.append(c);
                    }
                }
            }
        }

        private String parseEscape() {
            if (atEnd()) {
                throw new IllegalArgumentException("unterminated escape in JSON string");
            }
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
                case 'u' -> parseUnicodeEscape();
                default -> throw new IllegalArgumentException("invalid JSON escape: \\" + e);
            };
        }

        private String parseUnicodeEscape() {
            int first = readHex4();
            if (Character.isHighSurrogate((char) first)) {
                if (pos + 1 >= input.length() || input.charAt(pos) != '\\' || input.charAt(pos + 1) != 'u') {
                    throw new IllegalArgumentException("lone high surrogate in JSON string");
                }
                pos += 2;
                int second = readHex4();
                if (!Character.isLowSurrogate((char) second)) {
                    throw new IllegalArgumentException("invalid surrogate pair in JSON string");
                }
                return new String(new char[] {(char) first, (char) second});
            }
            if (Character.isLowSurrogate((char) first)) {
                throw new IllegalArgumentException("lone low surrogate in JSON string");
            }
            return String.valueOf((char) first);
        }

        private int readHex4() {
            if (pos + 4 > input.length()) {
                throw new IllegalArgumentException("short \\u escape");
            }
            int value = 0;
            for (int i = 0; i < 4; i++) {
                int digit = asciiHexValue(input.charAt(pos++));
                if (digit < 0) {
                    throw new IllegalArgumentException("invalid hex in \\u escape");
                }
                value = (value << 4) | digit;
            }
            return value;
        }

        private Long parseNumber() {
            int start = pos;
            if (!atEnd() && input.charAt(pos) == '-') {
                pos++;
            }
            if (atEnd() || !isAsciiDigit(input.charAt(pos))) {
                throw new IllegalArgumentException("invalid JSON value");
            }
            if (input.charAt(pos) == '0') {
                pos++;
            } else {
                while (!atEnd() && isAsciiDigit(input.charAt(pos))) {
                    pos++;
                }
            }
            if (!atEnd() && (input.charAt(pos) == '.' || input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
                throw new IllegalArgumentException("non-integer JSON numbers are forbidden on the wire");
            }
            try {
                return Long.valueOf(input.substring(start, pos));
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("JSON integer out of range", ex);
            }
        }

        /** ASCII-only digit check: full-width / Arabic-Indic digits are rejected. */
        private static boolean isAsciiDigit(char c) {
            return c >= '0' && c <= '9';
        }

        /** ASCII-only hex value: '0'..'9', 'a'..'f', 'A'..'F'; anything else is -1. */
        private static int asciiHexValue(char c) {
            if (c >= '0' && c <= '9') {
                return c - '0';
            }
            if (c >= 'a' && c <= 'f') {
                return c - 'a' + 10;
            }
            if (c >= 'A' && c <= 'F') {
                return c - 'A' + 10;
            }
            return -1;
        }

        private void expectLiteral(String literal) {
            if (!input.startsWith(literal, pos)) {
                throw new IllegalArgumentException("invalid JSON literal");
            }
            pos += literal.length();
        }

        private void expectChar(char expected) {
            if (atEnd() || input.charAt(pos) != expected) {
                throw new IllegalArgumentException("expected '" + expected + "' in JSON");
            }
            pos++;
        }
    }
}
