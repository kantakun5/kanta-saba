package dev.fugu.companion.fabric.media;

/**
 * Chat-thumb geometry. The on-screen box stays a few text rows (default four) and never upscales.
 * The texture is that box in physical pixels, capped on the long side.
 */
public final class InlineThumbLayout {
    public static final int LINES = InlineThumbSettings.DEFAULT_LINES;
    public static final int FONT_PX = 9;
    public static final int MAX_WIDTH = InlineThumbSettings.MAX_WIDTH_PX;
    /** Longest side of a chat-thumb texture. */
    public static final int TEXTURE_EDGE = 512;
    private static final double INTEGER_EPSILON = 0.001;
    /** Leaves a show-slot free. The server allows 3 shows per 10 seconds. */
    public static final long AUTO_GAP_MS = 5_000L;

    public record Box(int width, int height) {}

    private InlineThumbLayout() {}

    public static int lineHeight(double chatLineSpacing) {
        double spacing = chatLineSpacing < 0 ? 0 : chatLineSpacing;
        return (int) (FONT_PX * (spacing + 1.0));
    }

    public static int blockHeight(double chatLineSpacing) {
        return blockHeight(chatLineSpacing, LINES);
    }

    public static int blockHeight(double chatLineSpacing, int lineCount) {
        return lineHeight(chatLineSpacing) * InlineThumbSettings.clampLines(lineCount);
    }

    /** Usable thumb width inside the chat column, using the default configured width. */
    public static int maxWidth(int innerWidth) {
        return maxWidth(innerWidth, InlineThumbSettings.DEFAULT_WIDTH_PX);
    }

    /**
     * Usable thumb width inside the chat column. {@code configuredWidth} is the GUI-unit
     * cap from {@code inlineThumbWidthPx}; the chat column still wins on narrow screens.
     */
    public static int maxWidth(int innerWidth, int configuredWidth) {
        int cap = configuredWidth <= 0 ? InlineThumbSettings.DEFAULT_WIDTH_PX : configuredWidth;
        cap = Math.min(cap, MAX_WIDTH);
        int room = innerWidth - 8;
        if (room < 1) {
            return 1;
        }
        return Math.min(cap, room);
    }

    /**
     * Chat rows needed for a pixel height. Rounds to the nearest row, then clamps to
     * 2..10. The actual height is {@code rows * lineHeight}, which may differ slightly
     * from the configured height when chat line spacing is not zero.
     */
    public static int rowsForHeight(int heightPx, int lineHeight) {
        int line = Math.max(1, lineHeight);
        int rows = (int) Math.round(Math.max(1, heightPx) / (double) line);
        return InlineThumbSettings.clampLines(rows);
    }

    public static int spaceCount(int spaceWidthPx, int targetPx) {
        int space = Math.max(1, spaceWidthPx);
        int target = Math.max(1, targetPx);
        return Math.max(1, target / space);
    }

    /** True once the grouped spacer rows already cover the reserved block. */
    public static boolean blockFull(int top, int bottom, int lineHeight) {
        return blockFull(top, bottom, lineHeight, LINES);
    }

    /** True once the grouped spacer rows already cover {@code lineCount} rows. */
    public static boolean blockFull(int top, int bottom, int lineHeight, int lineCount) {
        if (lineHeight <= 0) {
            return true;
        }
        return bottom - top >= lineHeight * InlineThumbSettings.clampLines(lineCount);
    }

    /**
     * Window GUI scale times chat scale. Non-positive or non-finite inputs fall back to 1
     * for that factor so a thumbnail still has a size.
     */
    public static double pixelsPerUnit(int windowGuiScale, double chatScale) {
        double window = windowGuiScale < 1 ? 1.0 : windowGuiScale;
        double chat = chatScale;
        if (!Double.isFinite(chat) || chat <= 0) {
            chat = 1.0;
        }
        return window * chat;
    }

    /**
     * Texture pixels for a GUI-unit box. {@code pixelsPerUnit} is {@link #pixelsPerUnit}.
     * Does not enlarge past the source. The long side is at most {@link #TEXTURE_EDGE}.
     */
    public static Box textureSize(
            int srcWidth, int srcHeight, int displayWidth, int displayHeight, double pixelsPerUnit) {
        if (srcWidth <= 0 || srcHeight <= 0) {
            return new Box(1, 1);
        }
        double scale = pixelsPerUnit;
        if (!Double.isFinite(scale) || scale <= 0) {
            scale = 1.0;
        }
        int physicalW = Math.max(1, (int) Math.round(Math.max(1, displayWidth) * scale));
        int physicalH = Math.max(1, (int) Math.round(Math.max(1, displayHeight) * scale));
        Box capped = capLongSide(physicalW, physicalH, TEXTURE_EDGE);
        return fit(capped.width(), capped.height(), srcWidth, srcHeight);
    }

    /**
     * True when the texture is not mapped onto the screen by a whole number of physical pixels.
     * Callers use linear filtering in that case and nearest when the scale is an integer.
     */
    public static boolean needsLinear(
            int textureWidth, int textureHeight, int displayWidth, int displayHeight, double pixelsPerUnit) {
        double scale = pixelsPerUnit;
        if (!Double.isFinite(scale) || scale <= 0) {
            scale = 1.0;
        }
        if (textureWidth < 1 || textureHeight < 1 || displayWidth < 1 || displayHeight < 1) {
            return true;
        }
        double sx = displayWidth * scale / textureWidth;
        double sy = displayHeight * scale / textureHeight;
        return !nearInteger(sx) || !nearInteger(sy);
    }

    private static Box capLongSide(int width, int height, int maxEdge) {
        int w = Math.max(1, width);
        int h = Math.max(1, height);
        int edge = Math.max(1, maxEdge);
        int longSide = Math.max(w, h);
        if (longSide <= edge) {
            return new Box(w, h);
        }
        double factor = edge / (double) longSide;
        return new Box(Math.max(1, (int) Math.round(w * factor)), Math.max(1, (int) Math.round(h * factor)));
    }

    private static boolean nearInteger(double value) {
        return Double.isFinite(value) && Math.abs(value - Math.rint(value)) <= INTEGER_EPSILON;
    }

    /**
     * Fit inside the box. Never scales up. A non-positive source or box becomes 1×1
     * so a later texture upload still has a size.
     */
    public static Box fit(int srcWidth, int srcHeight, int maxWidth, int maxHeight) {
        if (srcWidth <= 0 || srcHeight <= 0 || maxWidth <= 0 || maxHeight <= 0) {
            return new Box(1, 1);
        }
        double scale = Math.min(maxWidth / (double) srcWidth, maxHeight / (double) srcHeight);
        if (scale > 1.0) {
            scale = 1.0;
        }
        int width = Math.max(1, (int) Math.round(srcWidth * scale));
        int height = Math.max(1, (int) Math.round(srcHeight * scale));
        if (width > maxWidth) {
            width = maxWidth;
        }
        if (height > maxHeight) {
            height = maxHeight;
        }
        return new Box(width, height);
    }

    /**
     * Same fade as chat: full for most of 10 seconds, then a short square fade.
     * Open chat passes {@code fullyVisible} and stays at 1.
     */
    public static float lineAlpha(int ticks, int addedTime, boolean fullyVisible) {
        if (fullyVisible) {
            return 1f;
        }
        double faded = 1.0 - (ticks - addedTime) / 200.0;
        faded *= 10.0;
        if (faded < 0) {
            faded = 0;
        } else if (faded > 1) {
            faded = 1;
        }
        return (float) (faded * faded);
    }

    public static boolean maySendAuto(long now, long lastSentAt, long notBefore) {
        if (now < notBefore) {
            return false;
        }
        if (lastSentAt <= 0L) {
            return true;
        }
        return now - lastSentAt >= AUTO_GAP_MS;
    }
}
