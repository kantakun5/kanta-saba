package dev.fugu.companion.fabric.media;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Decoder for {@code fugu:media_offer} version 1. Must match fugu-media-bridge {@code MediaOfferFrame}.
 * Image bytes are not in the frame.
 */
public final class MediaOfferDecoder {
    public static final int MAGIC = 0x464D4441;
    public static final int VERSION = 1;
    public static final int MAX_STRING_BYTES = 2048;

    public record Offer(String assetId, String mime, int byteLength, String readToken, String gatewayUrl) {}

    private MediaOfferDecoder() {}

    public static Offer decode(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("empty");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        if (buf.remaining() < 6) {
            throw new IllegalArgumentException("short");
        }
        int magic = buf.getInt();
        if (magic != MAGIC) {
            throw new IllegalArgumentException("bad magic");
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != VERSION) {
            throw new IllegalArgumentException("bad version " + version);
        }
        String assetId = readUtf(buf);
        String mime = readUtf(buf);
        if (buf.remaining() < 4) {
            throw new IllegalArgumentException("short");
        }
        int length = buf.getInt();
        String token = readUtf(buf);
        String gateway = readUtf(buf);
        if (buf.hasRemaining()) {
            throw new IllegalArgumentException("trailing");
        }
        return new Offer(assetId, mime, length, token, gateway);
    }

    private static String readUtf(ByteBuffer buf) {
        if (buf.remaining() < 2) {
            throw new IllegalArgumentException("short");
        }
        int length = Short.toUnsignedInt(buf.getShort());
        if (length > MAX_STRING_BYTES || buf.remaining() < length) {
            throw new IllegalArgumentException("bad string");
        }
        byte[] raw = new byte[length];
        buf.get(raw);
        return new String(raw, StandardCharsets.UTF_8);
    }
}
