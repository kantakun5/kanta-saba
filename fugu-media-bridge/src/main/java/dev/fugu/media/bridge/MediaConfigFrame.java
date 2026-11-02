package dev.fugu.media.bridge;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Metadata-only plugin message {@code fugu:media_config}. Version 2 adds a short-lived
 * Paper-issued upload grant. No shared secret is ever sent.
 */
public final class MediaConfigFrame {
    public static final int MAGIC = 0x464D4346; // FMCF
    public static final int VERSION = 2;
    public static final int LEGACY_VERSION = 1;
    public static final String CHANNEL = "fugu:media_config";
    public static final int MAX_URL_BYTES = 2048;
    public static final int MAX_GRANT_BYTES = 1024;

    public record Config(String gatewayUrl, String uploadGrant) {
        public Config {
            Objects.requireNonNull(gatewayUrl, "gatewayUrl");
            Objects.requireNonNull(uploadGrant, "uploadGrant");
            if (gatewayUrl.isBlank()) {
                throw new IllegalArgumentException("blank url");
            }
        }

        public Config(String gatewayUrl) {
            this(gatewayUrl, "");
        }
    }

    private MediaConfigFrame() {}

    public static byte[] encode(Config config) {
        byte[] url = utf(config.gatewayUrl(), MAX_URL_BYTES);
        byte[] grant = utf(config.uploadGrant(), MAX_GRANT_BYTES);
        ByteBuffer buf = ByteBuffer.allocate(4 + 2 + 2 + url.length + 2 + grant.length);
        buf.putInt(MAGIC);
        buf.putShort((short) VERSION);
        buf.putShort((short) url.length);
        buf.put(url);
        buf.putShort((short) grant.length);
        buf.put(grant);
        return buf.array();
    }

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

    private static byte[] utf(String value, int max) {
        if (value == null) {
            throw new IllegalArgumentException("null string");
        }
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        if (raw.length > max) {
            throw new IllegalArgumentException("string too long");
        }
        return raw;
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
