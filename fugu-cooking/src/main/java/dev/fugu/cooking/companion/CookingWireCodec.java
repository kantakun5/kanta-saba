package dev.fugu.cooking.companion;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * B-240 wire framing: {@code FGCS} S2C (max 131072B) / {@code FGCC} C2S (max 28672B),
 * {@code int32 magic + int32 version(1) + int32 utf8Length + UTF-8 JSON}. Exact-length
 * decoding rejects truncation, length tampering and trailing garbage.
 */
public final class CookingWireCodec {
    public static final int MAGIC_S2C = 0x46474353;
    public static final int MAGIC_C2S = 0x46474343;
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 12;
    public static final int MAX_S2C_BYTES = 131_072;
    public static final int MAX_C2S_BYTES = 28_672;
    public static final String S2C_CHANNEL = "fugu:cooking_s2c";
    public static final String C2S_CHANNEL = "fugu:cooking_c2s";

    private CookingWireCodec() {}

    public static byte[] encodeS2C(String json) {
        return encode(MAGIC_S2C, json, MAX_S2C_BYTES);
    }

    public static byte[] encodeC2S(String json) {
        return encode(MAGIC_C2S, json, MAX_C2S_BYTES);
    }

    public static byte[] encode(int magic, String json, int maxBytes) {
        if (json == null) {
            throw new IllegalArgumentException("json must not be null");
        }
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + body.length > maxBytes) {
            throw new IllegalArgumentException(
                    "frame exceeds max " + maxBytes + ": " + (HEADER_BYTES + body.length));
        }
        byte[] frame = new byte[HEADER_BYTES + body.length];
        writeInt(frame, 0, magic);
        writeInt(frame, 4, VERSION);
        writeInt(frame, 8, body.length);
        System.arraycopy(body, 0, frame, HEADER_BYTES, body.length);
        return frame;
    }

    public static String decodeS2C(byte[] frame) {
        return decode(MAGIC_S2C, frame, MAX_S2C_BYTES);
    }

    public static String decodeC2S(byte[] frame) {
        return decode(MAGIC_C2S, frame, MAX_C2S_BYTES);
    }

    public static String decode(int expectedMagic, byte[] frame, int maxBytes) {
        if (frame == null || frame.length < HEADER_BYTES) {
            throw new IllegalArgumentException("frame too short");
        }
        if (frame.length > maxBytes) {
            throw new IllegalArgumentException("frame exceeds max " + maxBytes + ": " + frame.length);
        }
        int magic = readInt(frame, 0);
        if (magic != expectedMagic) {
            throw new IllegalArgumentException("bad magic: " + Integer.toHexString(magic));
        }
        int version = readInt(frame, 4);
        if (version != VERSION) {
            throw new IllegalArgumentException("unsupported version: " + version);
        }
        int len = readInt(frame, 8);
        if (len <= 0 || HEADER_BYTES + len != frame.length) {
            throw new IllegalArgumentException(
                    "length mismatch: declared " + len + " actual " + (frame.length - HEADER_BYTES));
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(frame, HEADER_BYTES, len))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid utf-8 payload", ex);
        }
    }

    private static void writeInt(byte[] out, int off, int value) {
        out[off] = (byte) (value >>> 24);
        out[off + 1] = (byte) (value >>> 16);
        out[off + 2] = (byte) (value >>> 8);
        out[off + 3] = (byte) value;
    }

    private static int readInt(byte[] in, int off) {
        return ((in[off] & 0xFF) << 24) | ((in[off + 1] & 0xFF) << 16)
                | ((in[off + 2] & 0xFF) << 8) | (in[off + 3] & 0xFF);
    }
}
