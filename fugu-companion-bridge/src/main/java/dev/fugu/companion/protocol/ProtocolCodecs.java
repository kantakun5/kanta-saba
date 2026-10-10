package dev.fugu.companion.protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Big-endian binary framing shared by Paper bridge and Fabric client (headless).
 */
public final class ProtocolCodecs {
    public static final int PROTOCOL_VERSION = 1;
    public static final int MAGIC = 0x46554755; // 'FUGU'
    public static final int MAX_STRING_BYTES = 2048;
    public static final int MAX_FEATURES = 32;

    private ProtocolCodecs() {
    }

    public static ByteBuffer allocate(int capacity) {
        ByteBuffer buffer = ByteBuffer.allocate(capacity);
        buffer.order(ByteOrder.BIG_ENDIAN);
        return buffer;
    }

    public static void writeHeader(ByteBuffer buffer, CompanionChannel channel) {
        buffer.putInt(MAGIC);
        buffer.putShort(channel.wireId());
        buffer.putShort((short) PROTOCOL_VERSION);
    }

    public static CompanionChannel readHeader(ByteBuffer buffer) {
        buffer.order(ByteOrder.BIG_ENDIAN);
        int magic = buffer.getInt();
        if (magic != MAGIC) {
            throw new IllegalArgumentException("Bad magic: " + Integer.toHexString(magic));
        }
        short wireId = buffer.getShort();
        short version = buffer.getShort();
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("Unsupported protocol version: " + version);
        }
        return CompanionChannel.fromWireId(wireId);
    }

    public static void writeString(ByteBuffer buffer, String value) {
        Objects.requireNonNull(value, "value");
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("String exceeds max length: " + bytes.length);
        }
        buffer.putShort((short) bytes.length);
        buffer.put(bytes);
    }

    public static String readString(ByteBuffer buffer) {
        int length = Short.toUnsignedInt(buffer.getShort());
        if (length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("String length too large: " + length);
        }
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static void writeStringList(ByteBuffer buffer, List<String> values) {
        if (values.size() > MAX_FEATURES) {
            throw new IllegalArgumentException("Too many feature entries: " + values.size());
        }
        buffer.putShort((short) values.size());
        for (String value : values) {
            writeString(buffer, value);
        }
    }

    public static List<String> readStringList(ByteBuffer buffer) {
        int size = Short.toUnsignedInt(buffer.getShort());
        if (size > MAX_FEATURES) {
            throw new IllegalArgumentException("Too many feature entries: " + size);
        }
        List<String> values = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            values.add(readString(buffer));
        }
        return List.copyOf(values);
    }

    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public static byte[] fromHex(String hex) {
        if (hex.length() % 2 != 0) {
            throw new IllegalArgumentException("hex length must be even");
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
