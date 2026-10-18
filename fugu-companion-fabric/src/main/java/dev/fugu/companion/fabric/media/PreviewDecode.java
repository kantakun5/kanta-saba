package dev.fugu.companion.fabric.media;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns a gateway body into PNG frames on a worker thread.
 * Pixel size is checked from the PNG header before any bitmap is allocated.
 */
public final class PreviewDecode {
    public static final int MAX_EDGE = 8192;
    /** One still, matching the source pixel cap. */
    public static final long MAX_STILL_PIXELS = 8_000_000L;
    /** All animation frames together, matching the preview budget. */
    public static final long MAX_ANIM_PIXELS = 2_000_000L;

    public record Plan(boolean ok, String message, List<byte[]> pngs, int[] delays) {
        static Plan fail(String message) {
            String line = message == null || message.isBlank() ? PreviewMessages.FAILED : message;
            return new Plan(false, line, List.of(), new int[0]);
        }

        static Plan ready(List<byte[]> pngs, int[] delays) {
            return new Plan(true, null, List.copyOf(pngs), delays.clone());
        }
    }

    private PreviewDecode() {}

    public static Plan from(MediaPreviewClient.Fetch fetch) {
        if (fetch == null || !fetch.ok() || fetch.body() == null) {
            return Plan.fail(PreviewMessages.forCode(fetch == null ? null : fetch.code()));
        }
        try {
            if (fetch.animation()) {
                return animation(fetch.body());
            }
            return still(fetch.body());
        } catch (RuntimeException ex) {
            return Plan.fail(PreviewMessages.FAILED);
        }
    }

    private static Plan still(byte[] png) {
        String problem = dimensions(png, MAX_STILL_PIXELS, 0L);
        if (problem != null) {
            return Plan.fail(PreviewMessages.forCode(problem));
        }
        return Plan.ready(List.of(png), new int[] {AnimPayload.ZERO_DELAY_MS});
    }

    private static Plan animation(byte[] body) {
        AnimPayload.Parsed parsed = AnimPayload.parse(body);
        if (!parsed.ok()) {
            return Plan.fail(PreviewMessages.forCode(parsed.code()));
        }
        List<byte[]> pngs = new ArrayList<>(parsed.frames().size());
        int[] delays = new int[parsed.frames().size()];
        long used = 0L;
        for (int i = 0; i < parsed.frames().size(); i++) {
            AnimPayload.Frame frame = parsed.frames().get(i);
            String problem = dimensions(frame.png(), MAX_STILL_PIXELS, used);
            if (problem != null) {
                return Plan.fail(PreviewMessages.forCode(problem));
            }
            used += pixels(frame.png());
            if (used > MAX_ANIM_PIXELS) {
                return Plan.fail(PreviewMessages.TOO_LARGE);
            }
            pngs.add(frame.png());
            delays[i] = frame.delayMs();
        }
        return Plan.ready(pngs, delays);
    }

    /**
     * @param already counted pixels of earlier frames; stills pass 0 and use {@code cap} only
     * @return a failure code, or null when this frame may be decoded
     */
    static String dimensions(byte[] png, long cap, long already) {
        if (png == null || png.length < 24 || !pngMagic(png) || !ihdr(png)) {
            return "BAD_IMAGE";
        }
        int width = u32(png, 16);
        int height = u32(png, 20);
        if (width <= 0 || height <= 0) {
            return "BAD_IMAGE";
        }
        if (width > MAX_EDGE || height > MAX_EDGE) {
            return "TOO_LARGE";
        }
        long pixels = (long) width * (long) height;
        if (pixels > cap || already > Long.MAX_VALUE - pixels) {
            return "TOO_LARGE";
        }
        return null;
    }

    private static long pixels(byte[] png) {
        return (long) u32(png, 16) * (long) u32(png, 20);
    }

    private static boolean pngMagic(byte[] png) {
        return (png[0] & 0xFF) == 0x89 && png[1] == 0x50 && png[2] == 0x4E && png[3] == 0x47;
    }

    private static boolean ihdr(byte[] png) {
        return png[12] == 'I' && png[13] == 'H' && png[14] == 'D' && png[15] == 'R';
    }

    private static int u32(byte[] raw, int offset) {
        return ((raw[offset] & 0xFF) << 24)
                | ((raw[offset + 1] & 0xFF) << 16)
                | ((raw[offset + 2] & 0xFF) << 8)
                | (raw[offset + 3] & 0xFF);
    }
}
