package dev.fugu.media.gateway;

/** Caps for in-game animation. Source byte and pixel limits stay on {@link PreviewPng}. */
public final class FrameBudget {
    public static final int MAX_FRAMES = 120;
    /** Sum of preview-frame pixels. Above this, the long edge shrinks. */
    public static final long MAX_PREVIEW_PIXELS = 2_000_000L;
    public static final int MIN_EDGE = 32;
    public static final int MIN_DELAY_MS = 20;
    /** GIF delay 0 is "as fast as possible"; browsers use about 100ms. */
    public static final int ZERO_DELAY_MS = 100;
    public static final int MAX_DELAY_MS = 60_000;

    private FrameBudget() {}

    public static int clampDelay(int ms) {
        if (ms <= 0) {
            return ZERO_DELAY_MS;
        }
        if (ms < MIN_DELAY_MS) {
            return MIN_DELAY_MS;
        }
        return Math.min(MAX_DELAY_MS, ms);
    }

    /**
     * Largest preview edge at or below {@link PreviewPng#PREVIEW_EDGE} whose frames fit
     * {@link #MAX_PREVIEW_PIXELS}. Never upscales.
     */
    public static int previewEdge(int srcW, int srcH, int frames) {
        int count = Math.max(1, frames);
        int edge = PreviewPng.PREVIEW_EDGE;
        while (edge > MIN_EDGE) {
            int[] size = PreviewPng.fit(srcW, srcH, edge);
            long pixels = (long) count * size[0] * size[1];
            if (pixels <= MAX_PREVIEW_PIXELS) {
                return edge;
            }
            edge /= 2;
        }
        return MIN_EDGE;
    }
}
