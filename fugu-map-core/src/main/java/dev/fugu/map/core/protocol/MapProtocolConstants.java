package dev.fugu.map.core.protocol;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * Wire constants for Fugu Map (B-242a). Limits are total on-wire frame sizes
 * (4-byte magic + version byte + header + payload included).
 */
public final class MapProtocolConstants {
    public static final String CHANNEL_STATE_S2C = "fugu:map_state_s2c";
    public static final String CHANNEL_TILE_S2C = "fugu:map_tile_s2c";
    public static final String CHANNEL_ACTION_C2S = "fugu:map_action_c2s";

    public static final int MAGIC_FMP1 = 0x464D5031; // FMP1
    public static final int MAGIC_FMT1 = 0x464D5431; // FMT1
    public static final int MAGIC_FMW1 = 0x464D5731; // FMW1
    public static final int MAGIC_FMG1 = 0x464D4731; // FMG1
    public static final int MAGIC_FM3D = 0x464D3344; // FM3D
    public static final int MAGIC_FMA2 = 0x464D4132; // FMA2

    public static final int VERSION_1 = 1;

    public static final int MAX_FMP1_BYTES = 32_767;
    public static final int MAX_FMT1_BYTES = 32_767;
    public static final int MAX_FMW1_BYTES = 8_192;
    public static final int MAX_FMG1_BYTES = 262_144;
    public static final int MAX_FM3D_BYTES = 131_072;
    public static final int MAX_FMA2_BYTES = 131_072;

    public static final int MAX_PERSONAL_PINS = 50;
    public static final int MAX_PARTY_PINS_PER_PLAYER = 3;
    public static final int MAX_PARTY_PINS_TOTAL = 12;
    public static final int MAX_DEATH_RECORDS = 50;
    public static final int MAX_TILES_PER_FRAME = 48;
    public static final int MAX_PIN_NAME_CHARS = 32;

    // Shared strict wire helpers (package-private, used by all codecs in this package).

    static ByteBuffer wrapChecked(byte[] raw, int expectedMagic, int maxBytes, String label) {
        Objects.requireNonNull(raw, label + " frame");
        if (raw.length > maxBytes) {
            throw new IllegalArgumentException(label + " frame exceeds limit " + maxBytes + ": " + raw.length);
        }
        if (raw.length < 5) {
            throw new IllegalArgumentException(label + " frame truncated: " + raw.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(raw);
        int magic = buf.getInt(0);
        if (magic != expectedMagic) {
            throw new IllegalArgumentException(label + " frame has wrong magic: 0x" + Integer.toHexString(magic));
        }
        int version = buf.get(4) & 0xFF;
        if (version != VERSION_1) {
            throw new IllegalArgumentException(label + " frame has unsupported version: " + version);
        }
        buf.position(5);
        return buf;
    }

    static void requireRemaining(ByteBuffer buf, int needed, String label) {
        if (buf.remaining() < needed) {
            throw new IllegalArgumentException(label + " truncated: need " + needed + " byte(s), have " + buf.remaining());
        }
    }

    static int readInt(ByteBuffer buf, String label) {
        requireRemaining(buf, 4, label);
        return buf.getInt();
    }

    static long readLong(ByteBuffer buf, String label) {
        requireRemaining(buf, 8, label);
        return buf.getLong();
    }

    static double readFiniteDouble(ByteBuffer buf, String label) {
        double v = readLongDouble(buf, label);
        requireFinite(v, label);
        return v;
    }

    private static double readLongDouble(ByteBuffer buf, String label) {
        requireRemaining(buf, 8, label);
        return buf.getDouble();
    }

    static float readFiniteFloat(ByteBuffer buf, String label) {
        requireRemaining(buf, 4, label);
        float v = buf.getFloat();
        requireFinite(v, label);
        return v;
    }

    static byte[] readBytes(ByteBuffer buf, int length, String label) {
        if (length < 0) {
            throw new IllegalArgumentException(label + " has negative length: " + length);
        }
        requireRemaining(buf, length, label);
        byte[] out = new byte[length];
        buf.get(out);
        return out;
    }

    static String readString(ByteBuffer buf, int maxBytes, String label) {
        int len = readInt(buf, label);
        if (len < 0) {
            throw new IllegalArgumentException(label + " has negative length: " + len);
        }
        if (len > maxBytes) {
            throw new IllegalArgumentException(label + " exceeds max bytes " + maxBytes + ": " + len);
        }
        byte[] bytes = readBytes(buf, len, label);
        return decodeUtf8Strict(bytes, label);
    }

    static String decodeUtf8Strict(byte[] bytes, String label) {
        try {
            CharBuffer cb = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes));
            return cb.toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(label + " is not valid UTF-8", e);
        }
    }

    static UUID readUuid(ByteBuffer buf, String label) {
        long msb = readLong(buf, label);
        long lsb = readLong(buf, label);
        return new UUID(msb, lsb);
    }

    static void requireExhausted(ByteBuffer buf, String label) {
        if (buf.hasRemaining()) {
            throw new IllegalArgumentException(label + " has trailing bytes: " + buf.remaining());
        }
    }

    public static void requireFinite(double value, String label) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(label + " must be finite: " + value);
        }
    }

    public static void requireFinite(float value, String label) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(label + " must be finite: " + value);
        }
    }

    static void requireFrameWithinLimit(byte[] frame, int maxBytes, String label) {
        if (frame.length > maxBytes) {
            throw new IllegalArgumentException(label + " frame exceeds limit " + maxBytes + ": " + frame.length);
        }
    }

    static byte[] encodeUtf8(String value, int maxBytes, int maxChars, String label) {
        Objects.requireNonNull(value, label);
        if (maxChars >= 0 && value.length() > maxChars) {
            throw new IllegalArgumentException(label + " exceeds max chars " + maxChars + ": " + value.length());
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException(label + " exceeds max bytes " + maxBytes + ": " + bytes.length);
        }
        return bytes;
    }

    static void writeString(java.io.DataOutputStream dos, String value, int maxBytes, int maxChars, String label)
            throws java.io.IOException {
        byte[] bytes = encodeUtf8(value, maxBytes, maxChars, label);
        dos.writeInt(bytes.length);
        dos.write(bytes);
    }

    static void writeUuid(java.io.DataOutputStream dos, UUID uuid) throws java.io.IOException {
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
    }

    public static void checkStringLength(String value, int maxChars, String label) {
        Objects.requireNonNull(value, label);
        if (maxChars >= 0 && value.length() > maxChars) {
            throw new IllegalArgumentException(label + " exceeds max chars " + maxChars + ": " + value.length());
        }
    }

    private MapProtocolConstants() {
    }
}
