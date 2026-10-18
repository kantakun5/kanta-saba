package dev.fugu.companion.fabric.media;

import java.util.Properties;

/**
 * {@code inlineThumbnails} and {@code inlineThumbHeightLines} in
 * {@code config/fugu-companion/media.properties}. A missing switch means on. A missing height means
 * {@link #DEFAULT_LINES} chat rows, clamped to {@link #MIN_LINES}..{@link #MAX_LINES}.
 */
public final class InlineThumbSettings {
    public static final String KEY = "inlineThumbnails";
    public static final String HEIGHT_KEY = "inlineThumbHeightLines";
    public static final int DEFAULT_LINES = 4;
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

    public static int heightLines(Properties properties) {
        if (properties == null) {
            return DEFAULT_LINES;
        }
        return heightLines(properties.getProperty(HEIGHT_KEY));
    }

    /** Blank or non-numeric text stays at the default. Numbers outside the range are clamped. */
    public static int heightLines(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_LINES;
        }
        int value;
        try {
            value = Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return DEFAULT_LINES;
        }
        return clampLines(value);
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
}
