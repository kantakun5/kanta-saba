package dev.fugu.companion.fabric.media;

import java.util.Properties;

/**
 * Chat-thumbnail settings in {@code config/fugu-companion/media.properties}.
 *
 * <p>Sizes are GUI units (before the window GUI scale is applied), the same coordinate
 * space as chat rows and click areas. The physical texture and on-screen pixels follow
 * the GUI scale, just like chat text.
 *
 * <p>{@code inlineThumbWidthPx} and {@code inlineThumbHeightPx} are the preferred keys.
 * The old {@code inlineThumbHeightLines} is still read when the new height key is absent.
 * The old default 4 is treated as the old default and migrated to 72 px; set
 * {@code inlineThumbHeightPx=36} to keep the old size.
 */
public final class InlineThumbSettings {
    public static final String KEY = "inlineThumbnails";
    public static final String WIDTH_PX_KEY = "inlineThumbWidthPx";
    public static final String HEIGHT_PX_KEY = "inlineThumbHeightPx";
    /** Legacy key. Only used when {@link #HEIGHT_PX_KEY} is absent. */
    public static final String HEIGHT_KEY = "inlineThumbHeightLines";

    public static final int DEFAULT_WIDTH_PX = 200;
    public static final int DEFAULT_HEIGHT_PX = 72;
    public static final int MIN_WIDTH_PX = 32;
    public static final int MAX_WIDTH_PX = 320;
    public static final int MIN_HEIGHT_PX = 18;
    public static final int MAX_HEIGHT_PX = 90;

    public static final int DEFAULT_LINES = 8;
    public static final int MIN_LINES = 2;
    public static final int MAX_LINES = 10;

    private InlineThumbSettings() {}

    public static boolean enabled(Properties properties) {
        if (properties == null) {
            return true;
        }
        return enabled(properties.getProperty(KEY));
    }

    public static boolean enabled(String raw) {
        if (raw == null || raw.isBlank()) {
            return true;
        }
        return !"false".equalsIgnoreCase(raw.trim());
    }

    /**
     * Resolved size. {@code heightPx > 0} means use the pixel height; otherwise use
     * {@code heightLines}. Width is always a positive GUI-unit cap.
     */
    public record Sizing(int widthPx, int heightPx, int heightLines) {
        public Sizing {
            if (widthPx < MIN_WIDTH_PX || widthPx > MAX_WIDTH_PX) {
                throw new IllegalArgumentException("widthPx out of range");
            }
            if (heightPx < 0 || heightLines < 0) {
                throw new IllegalArgumentException("negative height");
            }
            if (heightPx == 0 && heightLines == 0) {
                throw new IllegalArgumentException("no height");
            }
        }

        public boolean useHeightPx() {
            return heightPx > 0;
        }
    }

    public static Sizing sizing(Properties properties) {
        int width = widthPx(properties);
        int px = heightPx(properties);
        if (px > 0) {
            return new Sizing(width, px, 0);
        }
        String legacy = properties == null ? null : properties.getProperty(HEIGHT_KEY);
        if (legacy == null || legacy.isBlank()) {
            return new Sizing(width, DEFAULT_HEIGHT_PX, 0);
        }
        int lines = heightLines(legacy);
        if (lines == 4) {
            // The old default. Make the default larger for existing files, while
            // keeping an explicit non-default line count.
            return new Sizing(width, DEFAULT_HEIGHT_PX, 0);
        }
        return new Sizing(width, 0, lines);
    }

    public static int widthPx(Properties properties) {
        if (properties == null) {
            return DEFAULT_WIDTH_PX;
        }
        return widthPx(properties.getProperty(WIDTH_PX_KEY));
    }

    /** Blank, non-numeric, or non-positive values use the default. */
    public static int widthPx(String raw) {
        Integer value = parseInt(raw);
        if (value == null || value <= 0) {
            return DEFAULT_WIDTH_PX;
        }
        return clampWidthPx(value);
    }

    /** 0 means the new height key is absent, blank, invalid, or non-positive. */
    public static int heightPx(Properties properties) {
        if (properties == null) {
            return 0;
        }
        return heightPx(properties.getProperty(HEIGHT_PX_KEY));
    }

    /** 0 means the new height key is absent, blank, invalid, or non-positive. */
    public static int heightPx(String raw) {
        Integer value = parseInt(raw);
        if (value == null || value <= 0) {
            return 0;
        }
        return clampHeightPx(value);
    }

    public static int heightLines(Properties properties) {
        if (properties == null) {
            return DEFAULT_LINES;
        }
        return heightLines(properties.getProperty(HEIGHT_KEY));
    }

    /** Blank or non-numeric text stays at the default. Numbers outside the range are clamped. */
    public static int heightLines(String raw) {
        Integer value = parseInt(raw);
        if (value == null) {
            return DEFAULT_LINES;
        }
        return clampLines(value);
    }

    public static int clampWidthPx(int px) {
        if (px < MIN_WIDTH_PX) {
            return MIN_WIDTH_PX;
        }
        if (px > MAX_WIDTH_PX) {
            return MAX_WIDTH_PX;
        }
        return px;
    }

    public static int clampHeightPx(int px) {
        if (px < MIN_HEIGHT_PX) {
            return MIN_HEIGHT_PX;
        }
        if (px > MAX_HEIGHT_PX) {
            return MAX_HEIGHT_PX;
        }
        return px;
    }

    public static int clampLines(int lines) {
        if (lines < MIN_LINES) {
            return MIN_LINES;
        }
        if (lines > MAX_LINES) {
            return MAX_LINES;
        }
        return lines;
    }

    private static Integer parseInt(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
