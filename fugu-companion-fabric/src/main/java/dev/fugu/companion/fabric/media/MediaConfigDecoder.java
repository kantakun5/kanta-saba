package dev.fugu.companion.fabric.media;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Decoder for {@code fugu:media_config}. Version 2 carries the public gateway origin plus a
 * short-lived Paper-issued upload grant. Version 1 (origin only) is still accepted for older
 * servers, but the gateway will reject unauthenticated token minting.
 */
public final class MediaConfigDecoder {
    public static final int MAGIC = 0x464D4346;
    public static final int VERSION = 2;
    public static final int LEGACY_VERSION = 1;
    public static final int MAX_URL_BYTES = 2048;
    public static final int MAX_GRANT_BYTES = 1024;

    public record Config(String gatewayUrl, String uploadGrant) {}

    private MediaConfigDecoder() {}

    public static Config decode(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("empty");
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        if (buf.remaining() < 8) {
            throw new IllegalArgumentException("short");
        }
        int magic = buf.getInt();
        if (magic != MAGIC) {
            throw new IllegalArgumentException("bad magic");
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != VERSION && version != LEGACY_VERSION) {
            throw new IllegalArgumentException("bad version " + version);
        }
        String url = readUtf(buf, MAX_URL_BYTES);
        String grant = version == LEGACY_VERSION ? "" : readUtf(buf, MAX_GRANT_BYTES);
        if (buf.hasRemaining()) {
            throw new IllegalArgumentException("trailing");
        }
        return new Config(url, grant);
    }

    private static String readUtf(ByteBuffer buf, int max) {
        if (buf.remaining() < 2) {
            throw new IllegalArgumentException("short");
        }
        int length = Short.toUnsignedInt(buf.getShort());
        if (length > max || buf.remaining() < length) {
            throw new IllegalArgumentException("bad string");
        }
        byte[] raw = new byte[length];
        buf.get(raw);
        return new String(raw, StandardCharsets.UTF_8);
    }
}
