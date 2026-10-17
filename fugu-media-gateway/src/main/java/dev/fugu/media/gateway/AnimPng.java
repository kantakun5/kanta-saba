package dev.fugu.media.gateway;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Big-endian preview animation. Must match Companion {@code AnimPayload}.
 *
 * <pre>
 * int magic 'FANI' (0x46414E49)
 * unsigned short version = 1
 * unsigned short frameCount (2..120 when encoded)
 * repeated:
 *   int delayMs
 *   int pngLength
 *   png bytes
 * </pre>
 *
 * The whole buffer stays within the existing 2MB preview cap.
 */
public final class AnimPng {
    public static final int MAGIC = 0x46414E49;
    public static final int VERSION = 1;
    public static final String CONTENT_TYPE = "application/vnd.fugu.anim-png";

    public record Frame(int delayMs, byte[] png) {}

    private AnimPng() {}

    /** Null when the clip is not a multi-frame payload that fits the byte cap. */
    public static byte[] encode(List<Frame> frames) {
        if (frames == null || frames.size() < 2 || frames.size() > FrameBudget.MAX_FRAMES) {
            return null;
        }
        long total = 8;
        for (Frame frame : frames) {
            byte[] png = frame.png();
            if (png == null || png.length < 8 || png[0] != (byte) 0x89 || png[1] != 0x50) {
                return null;
            }
            total += 8L + png.length;
            if (total > InspectService.DEFAULT_MAX_BYTES) {
                return null;
            }
        }
        ByteBuffer buf = ByteBuffer.allocate((int) total);
        buf.putInt(MAGIC);
        buf.putShort((short) VERSION);
        buf.putShort((short) frames.size());
        for (Frame frame : frames) {
            buf.putInt(frame.delayMs());
            buf.putInt(frame.png().length);
            buf.put(frame.png());
        }
        return buf.array();
    }

    public static List<Frame> decode(byte[] raw) {
        if (raw == null || raw.length < 8) {
            throw new IllegalArgumentException("short");
        }
        ByteBuffer buf = ByteBuffer.wrap(raw);
        if (buf.getInt() != MAGIC) {
            throw new IllegalArgumentException("magic");
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != VERSION) {
            throw new IllegalArgumentException("version");
        }
        int count = Short.toUnsignedInt(buf.getShort());
        if (count < 1 || count > FrameBudget.MAX_FRAMES) {
            throw new IllegalArgumentException("count");
        }
        List<Frame> frames = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (buf.remaining() < 8) {
                throw new IllegalArgumentException("short");
            }
            int delay = buf.getInt();
            int len = buf.getInt();
            if (len < 8 || len > buf.remaining()) {
                throw new IllegalArgumentException("png");
            }
            byte[] png = new byte[len];
            buf.get(png);
            if (png[0] != (byte) 0x89 || png[1] != 0x50) {
                throw new IllegalArgumentException("png magic");
            }
            frames.add(new Frame(delay, png));
        }
        if (buf.hasRemaining()) {
            throw new IllegalArgumentException("trailing");
        }
        return frames;
    }
}
