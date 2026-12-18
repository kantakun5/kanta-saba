package dev.fugu.media.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Metadata-only plugin message {@code fugu:voice_offer}. Version 1 (B-261).
 * Big-endian, same UTF pattern as {@link MediaOfferFrame} plus {@code durationMs}.
 * Not part of the shared Companion protocol (that stays at 1 in fugu-companion-bridge).
 */
public final class VoiceOfferFrame {
    public static final int MAGIC = 0x46564F41; // FVOA
    public static final int VERSION = 1;
    public static final String CHANNEL = "fugu:voice_offer";
    public static final int MAX_STRING_BYTES = 2048;

    public record Offer(
            String assetId, String mime, int byteLength, int durationMs, String readToken, String gatewayUrl) {}

    private VoiceOfferFrame() {}

    public static byte[] encode(Offer offer) {
        if (offer == null) {
            throw new IllegalArgumentException("null offer");
        }
        if (offer.byteLength() < 0) {
            throw new IllegalArgumentException("negative byteLength");
        }
        if (offer.durationMs() < 0) {
            throw new IllegalArgumentException("negative durationMs");
        }
        byte[] assetId = utf(offer.assetId());
        byte[] mime = utf(offer.mime());
        byte[] token = utf(offer.readToken());
        byte[] gateway = utf(offer.gatewayUrl());
        ByteBuffer buf =
                ByteBuffer.allocate(
                        4
                                + 2
                                + 2 + assetId.length
                                + 2 + mime.length
                                + 4
                                + 4
                                + 2 + token.length
                                + 2 + gateway.length);
        buf.putInt(MAGIC);
        buf.putShort((short) VERSION);
        putUtf(buf, assetId);
        putUtf(buf, mime);
        buf.putInt(offer.byteLength());
        buf.putInt(offer.durationMs());
        putUtf(buf, token);
        putUtf(buf, gateway);
        return buf.array();
    }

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
        if (buf.remaining() < 8) {
            throw new IllegalArgumentException("short");
        }
        int length = buf.getInt();
        int durationMs = buf.getInt();
        if (length < 0) {
            throw new IllegalArgumentException("negative byteLength");
        }
        if (durationMs < 0) {
            throw new IllegalArgumentException("negative durationMs");
        }
        String token = readUtf(buf);
        String gateway = readUtf(buf);
        if (buf.hasRemaining()) {
            throw new IllegalArgumentException("trailing");
        }
        return new Offer(assetId, mime, length, durationMs, token, gateway);
    }

    private static byte[] utf(String value) {
        if (value == null) {
            throw new IllegalArgumentException("null string");
        }
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        if (raw.length > MAX_STRING_BYTES) {
            throw new IllegalArgumentException("string too long");
        }
        return raw;
    }

    private static void putUtf(ByteBuffer buf, byte[] raw) {
        buf.putShort((short) raw.length);
        buf.put(raw);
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
