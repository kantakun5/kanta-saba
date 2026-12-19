package dev.fugu.media.gateway;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * Minimal pure-Java Ogg/Opus container parser for B-261 voice messages.
 *
 * <p>Validates Ogg page structure and the Ogg CRC (polynomial 0x04C11DB7, init 0), requires the
 * first logical packet to be {@code OpusHead}, derives the duration from the last non-{@code -1}
 * page granule position at the fixed Opus rate of 48000 Hz
 * ({@code durationMs = round(granule * 1000 / 48000)}), and extracts the optional
 * {@code FUGU_WAVEFORM_v1=<base64>} OpusTags comment. A missing waveform yields the all-zero
 * waveform; a present but malformed waveform (non-canonical base64, over 128 chars, or not
 * decoding to exactly 64 bytes) makes the whole stream invalid.
 */
public final class VoiceOggParser {
    public static final int SAMPLE_RATE_HZ = 48_000;
    public static final String WAVEFORM_COMMENT_PREFIX = "FUGU_WAVEFORM_v1=";
    public static final int WAVEFORM_BYTES = 64;
    public static final int MAX_WAVEFORM_BASE64_CHARS = 128;
    public static final String HEAD_MAGIC = "OpusHead";
    public static final String TAGS_MAGIC = "OpusTags";
    public static final String ZERO_WAVEFORM_BASE64 =
            Base64.getEncoder().encodeToString(new byte[WAVEFORM_BYTES]);

    public record Info(long durationMs, String waveformBase64) {}

    private static final int[] CRC_TABLE = buildCrcTable();

    private VoiceOggParser() {}

    /** Returns the parsed info, or empty when the body is not a well-formed Ogg/Opus stream. */
    public static Optional<Info> parse(byte[] body) {
        return Optional.ofNullable(parseInternal(body));
    }

    private static Info parseInternal(byte[] body) {
        if (body == null || body.length < 27) {
            return null;
        }
        List<byte[]> packets = new ArrayList<>();
        ByteArrayOutputStream current = new ByteArrayOutputStream();
        long lastGranule = -1L;
        int offset = 0;
        while (offset < body.length) {
            int remaining = body.length - offset;
            if (remaining < 27) {
                return null;
            }
            if (body[offset] != 'O'
                    || body[offset + 1] != 'g'
                    || body[offset + 2] != 'g'
                    || body[offset + 3] != 'S') {
                return null;
            }
            if (body[offset + 4] != 0) {
                return null;
            }
            int segmentCount = body[offset + 26] & 0xFF;
            int headerLength = 27 + segmentCount;
            if (remaining < headerLength) {
                return null;
            }
            int payloadLength = 0;
            for (int i = 0; i < segmentCount; i++) {
                payloadLength += body[offset + 27 + i] & 0xFF;
            }
            if (payloadLength > remaining - headerLength) {
                return null;
            }
            long storedCrc = readLe32(body, offset + 22);
            if (storedCrc != oggCrc(body, offset, offset + headerLength + payloadLength, offset + 22)) {
                return null;
            }
            long granule = readLe64(body, offset + 6);
            if (granule < -1L) {
                return null;
            }
            if (granule != -1L) {
                lastGranule = granule;
            }
            int segmentPos = offset + 27;
            int payloadPos = offset + headerLength;
            for (int i = 0; i < segmentCount; i++) {
                int segmentLength = body[segmentPos + i] & 0xFF;
                current.write(body, payloadPos, segmentLength);
                payloadPos += segmentLength;
                if (segmentLength < 255) {
                    packets.add(current.toByteArray());
                    current.reset();
                }
            }
            offset = payloadPos;
        }
        if (current.size() != 0 || packets.isEmpty()) {
            return null;
        }
        byte[] first = packets.get(0);
        if (first.length < 19 || !startsWith(first, HEAD_MAGIC)) {
            return null;
        }
        if (lastGranule <= 0L) {
            return null;
        }
        String waveform = null;
        for (byte[] packet : packets) {
            if (startsWith(packet, TAGS_MAGIC)) {
                waveform = extractWaveform(packet);
                if (waveform == MALFORMED) {
                    return null;
                }
                break;
            }
        }
        String waveformBase64 = waveform == null ? ZERO_WAVEFORM_BASE64 : waveform;
        return new Info(durationMsForGranule(lastGranule), waveformBase64);
    }

    private static final String MALFORMED = "\u0000MALFORMED";

    /** Returns the waveform value, {@code null} when absent, or {@link #MALFORMED} when invalid. */
    private static String extractWaveform(byte[] packet) {
        if (packet.length < 12) {
            return MALFORMED;
        }
        int pos = 8;
        long vendorLength = readLe32(packet, pos);
        pos += 4;
        if (vendorLength > packet.length - pos) {
            return MALFORMED;
        }
        pos += (int) vendorLength;
        if (packet.length - pos < 4) {
            return MALFORMED;
        }
        long commentCount = readLe32(packet, pos);
        pos += 4;
        String found = null;
        for (long i = 0; i < commentCount; i++) {
            if (packet.length - pos < 4) {
                return MALFORMED;
            }
            long commentLength = readLe32(packet, pos);
            pos += 4;
            if (commentLength > packet.length - pos) {
                return MALFORMED;
            }
            int len = (int) commentLength;
            // Only judge the prefix inside this comment's own range: a short comment
            // followed by more bytes must not match across the boundary (which would
            // also make len - prefix.length() negative).
            if (found == null
                    && len >= WAVEFORM_COMMENT_PREFIX.length()
                    && pos + WAVEFORM_COMMENT_PREFIX.length() <= packet.length
                    && startsWithAt(packet, pos, WAVEFORM_COMMENT_PREFIX)) {
                String value =
                        new String(
                                packet,
                                pos + WAVEFORM_COMMENT_PREFIX.length(),
                                len - WAVEFORM_COMMENT_PREFIX.length(),
                                StandardCharsets.US_ASCII);
                if (!isValidWaveform(value)) {
                    return MALFORMED;
                }
                found = value;
            }
            pos += len;
        }
        return found;
    }

    private static boolean isValidWaveform(String value) {
        if (value.isEmpty() || value.length() > MAX_WAVEFORM_BASE64_CHARS) {
            return false;
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return decoded.length == WAVEFORM_BYTES
                && Base64.getEncoder().encodeToString(decoded).equals(value);
    }

    static long durationMsForGranule(long granule) {
        if (granule > (Long.MAX_VALUE - 24_000L) / 1000L) {
            return Long.MAX_VALUE;
        }
        return (granule * 1000L + SAMPLE_RATE_HZ / 2L) / SAMPLE_RATE_HZ;
    }

    private static boolean startsWith(byte[] data, String prefix) {
        return startsWithAt(data, 0, prefix);
    }

    private static boolean startsWithAt(byte[] data, int offset, String prefix) {
        if (offset < 0 || data.length - offset < prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (data[offset + i] != (byte) prefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static long readLe32(byte[] data, int offset) {
        return (data[offset] & 0xFFL)
                | ((data[offset + 1] & 0xFFL) << 8)
                | ((data[offset + 2] & 0xFFL) << 16)
                | ((data[offset + 3] & 0xFFL) << 24);
    }

    private static long readLe64(byte[] data, int offset) {
        long value = 0L;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (data[offset + i] & 0xFFL);
        }
        return value;
    }

    private static int[] buildCrcTable() {
        int[] table = new int[256];
        for (int i = 0; i < 256; i++) {
            int crc = i << 24;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x80000000) != 0 ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
            }
            table[i] = crc;
        }
        return table;
    }

    /** Ogg CRC32: polynomial 0x04C11DB7, initial value 0, no reflection, no final XOR. */
    private static long oggCrc(byte[] body, int start, int end, int crcFieldOffset) {
        int crc = 0;
        for (int i = start; i < end; i++) {
            int b = (i >= crcFieldOffset && i < crcFieldOffset + 4) ? 0 : body[i] & 0xFF;
            crc = (crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ b) & 0xFF];
        }
        return crc & 0xFFFFFFFFL;
    }
}
