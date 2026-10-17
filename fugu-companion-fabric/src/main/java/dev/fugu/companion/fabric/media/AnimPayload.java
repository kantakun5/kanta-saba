package dev.fugu.companion.fabric.media;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Big-endian preview animation from the gateway. Must match gateway {@code AnimPng}.
 *
 * <pre>
 * int magic 'FANI' (0x46414E49)
 * unsigned short version = 1
 * unsigned short frameCount (1..120)
 * repeated:
 *   int delayMs
 *   int pngLength
 *   png bytes
 * </pre>
 */
public final class AnimPayload {
    public static final int MAGIC = 0x46414E49;
    public static final int VERSION = 1;
    public static final int MAX_FRAMES = 120;
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    public static final int MIN_DELAY_MS = 20;
    public static final int ZERO_DELAY_MS = 100;
    public static final int MAX_DELAY_MS = 60_000;
    public static final String CONTENT_TYPE = "application/vnd.fugu.anim-png";

    public record Frame(int delayMs, byte[] png) {}

    public record Parsed(boolean ok, String code, List<Frame> frames) {
        static Parsed fail(String code) {
            return new Parsed(false, code, List.of());
        }

        static Parsed ready(List<Frame> frames) {
            return new Parsed(true, "OK", frames);
        }
    }

    private AnimPayload() {}

    public static Parsed parse(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return Parsed.fail("EMPTY");
        }
        if (raw.length > MAX_BYTES) {
            return Parsed.fail("OVERSIZED");
        }
        try {
            ByteBuffer buf = ByteBuffer.wrap(raw);
            if (buf.remaining() < 8 || buf.getInt() != MAGIC) {
                return Parsed.fail("BAD_IMAGE");
            }
            int version = Short.toUnsignedInt(buf.getShort());
            if (version != VERSION) {
                return Parsed.fail("BAD_IMAGE");
            }
            int count = Short.toUnsignedInt(buf.getShort());
            if (count < 1) {
                return Parsed.fail("BAD_IMAGE");
            }
            if (count > MAX_FRAMES) {
                return Parsed.fail("TOO_MANY_FRAMES");
            }
            List<Frame> frames = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                if (buf.remaining() < 8) {
                    return Parsed.fail("BAD_IMAGE");
                }
                int delay = buf.getInt();
                int len = buf.getInt();
                if (len < 8 || len > buf.remaining()) {
                    return Parsed.fail("BAD_IMAGE");
                }
                byte[] png = new byte[len];
                buf.get(png);
                if (png[0] != (byte) 0x89 || png[1] != 0x50) {
                    return Parsed.fail("BAD_IMAGE");
                }
                frames.add(new Frame(clampDelay(delay), png));
            }
            if (buf.hasRemaining()) {
                return Parsed.fail("BAD_IMAGE");
            }
            return Parsed.ready(List.copyOf(frames));
        } catch (RuntimeException ex) {
            return Parsed.fail("BAD_IMAGE");
        }
    }

    public static int clampDelay(int ms) {
        if (ms <= 0) {
            return ZERO_DELAY_MS;
        }
        if (ms < MIN_DELAY_MS) {
            return MIN_DELAY_MS;
        }
        return Math.min(MAX_DELAY_MS, ms);
    }

    /** Frame index at {@code elapsedMs}, looping the clip. */
    public static int indexAt(int[] delayMs, long elapsedMs) {
        if (delayMs == null || delayMs.length <= 1) {
            return 0;
        }
        long total = 0;
        for (int delay : delayMs) {
            total += Math.max(1, delay);
        }
        if (total <= 0) {
            return 0;
        }
        long t = Math.floorMod(elapsedMs, total);
        long acc = 0;
        for (int i = 0; i < delayMs.length; i++) {
            acc += Math.max(1, delayMs[i]);
            if (t < acc) {
                return i;
            }
        }
        return delayMs.length - 1;
    }
}
