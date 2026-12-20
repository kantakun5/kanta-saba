package dev.fugu.companion.client;

import dev.fugu.contracts.money.MoneyFormatter;
import java.util.ArrayList;
import java.util.List;

/** Floating +/- balance popups with merge window (D-044). */
public final class BalanceDeltaAnimator {
    public static final int MAX_LINES = 4;
    public static final long DISPLAY_MILLIS = 2_000L;
    public static final long JACKPOT_DISPLAY_MILLIS = 20_000L;
    /** Major units (¥10,000.00 at scale 2). */
    public static final long JACKPOT_MAJOR_UNITS = 10_000L;
    public static final long MERGE_MILLIS = 80L;
    public static final float FLOAT_PIXELS = 32f;
    public static final float JACKPOT_FLOAT_PIXELS = 8f;
    public static final long RAINBOW_CYCLE_MILLIS = 1_800L;

    public record Line(
            String text,
            boolean positive,
            boolean rainbow,
            long startedAtMillis,
            long expiresAtMillis) {
        public float progress(long nowMillis) {
            long duration = expiresAtMillis - startedAtMillis;
            if (duration <= 0L) {
                return 1f;
            }
            return Math.min(1f, (nowMillis - startedAtMillis) / (float) duration);
        }
    }

    private long pendingMinor = 0L;
    private long pendingUntilMillis = -1L;
    private final List<Line> lines = new ArrayList<>();

    public void onDelta(long deltaMinor, int scale, long nowMillis) {
        if (deltaMinor == 0L) {
            return;
        }
        if (pendingMinor != 0L
                && nowMillis <= pendingUntilMillis
                && (pendingMinor > 0L && deltaMinor > 0L || pendingMinor < 0L && deltaMinor < 0L)) {
            pendingMinor += deltaMinor;
            pendingUntilMillis = nowMillis + MERGE_MILLIS;
            return;
        }
        flushPending(scale, nowMillis);
        pendingMinor = deltaMinor;
        pendingUntilMillis = nowMillis + MERGE_MILLIS;
    }

    public void tick(long nowMillis, int scale) {
        if (pendingMinor != 0L && nowMillis > pendingUntilMillis) {
            flushPending(scale, nowMillis);
        }
        lines.removeIf(line -> nowMillis >= line.expiresAtMillis());
        while (lines.size() > MAX_LINES) {
            int drop = indexToEvict();
            if (drop < 0) {
                break;
            }
            lines.remove(drop);
        }
    }

    public void reset() {
        pendingMinor = 0L;
        pendingUntilMillis = -1L;
        lines.clear();
    }

    public List<Line> visibleLines(long nowMillis) {
        List<Line> out = new ArrayList<>();
        for (Line line : lines) {
            if (nowMillis < line.expiresAtMillis()) {
                out.add(line);
            }
        }
        return out;
    }

    private void flushPending(int scale, long nowMillis) {
        if (pendingMinor == 0L) {
            return;
        }
        boolean rainbow = isJackpotDelta(pendingMinor, scale);
        long life = rainbow ? JACKPOT_DISPLAY_MILLIS : DISPLAY_MILLIS;
        lines.add(
                new Line(
                        formatDelta(pendingMinor, scale),
                        pendingMinor > 0L,
                        rainbow,
                        nowMillis,
                        nowMillis + life));
        pendingMinor = 0L;
        pendingUntilMillis = -1L;
    }

    public static boolean isJackpotDelta(long deltaMinor, int scale) {
        return deltaMinor >= jackpotThresholdMinor(scale);
    }

    public static long jackpotThresholdMinor(int scale) {
        long threshold = JACKPOT_MAJOR_UNITS;
        int steps = Math.max(0, scale);
        for (int i = 0; i < steps; i++) {
            if (threshold > Long.MAX_VALUE / 10L) {
                return Long.MAX_VALUE;
            }
            threshold *= 10L;
        }
        return threshold;
    }

    private int indexToEvict() {
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).rainbow()) {
                return i;
            }
        }
        return lines.isEmpty() ? -1 : 0;
    }

    public static String formatDelta(long deltaMinor, int scale) {
        long abs = Math.abs(deltaMinor);
        String major = MoneyFormatter.formatMajorExact(abs, scale);
        String[] parts = major.split("\\.", 2);
        String grouped = groupIntegerPart(parts[0]);
        String decimals = parts.length > 1 ? parts[1] : "00";
        String body = grouped + "." + decimals;
        return deltaMinor > 0L ? "+" + body : "-" + body;
    }

    private static String groupIntegerPart(String intPart) {
        boolean negative = intPart.startsWith("-");
        String digits = negative ? intPart.substring(1) : intPart;
        StringBuilder sb = new StringBuilder();
        int len = digits.length();
        for (int i = 0; i < len; i++) {
            if (i > 0 && (len - i) % 3 == 0) {
                sb.append(',');
            }
            sb.append(digits.charAt(i));
        }
        return negative ? "-" + sb : sb.toString();
    }

    /** Upward drift in pixels (negative Y). */
    public static float floatOffsetY(float progress, boolean reduceMotion) {
        return floatOffsetY(progress, reduceMotion, false);
    }

    public static float floatOffsetY(float progress, boolean reduceMotion, boolean rainbow) {
        if (reduceMotion) {
            return rainbow ? -4f : -6f;
        }
        float eased = 1f - (1f - progress) * (1f - progress);
        float pixels = rainbow ? JACKPOT_FLOAT_PIXELS : FLOAT_PIXELS;
        return -eased * pixels;
    }

    public static int floatAlpha(float progress, boolean reduceMotion) {
        return floatAlpha(progress, reduceMotion, false);
    }

    public static int floatAlpha(float progress, boolean reduceMotion, boolean rainbow) {
        if (rainbow) {
            if (progress < 0.88f) {
                return 255;
            }
            return (int) (255 * (1f - Math.min(1f, (progress - 0.88f) / 0.12f)));
        }
        if (reduceMotion) {
            return progress < 0.85f ? 255 : (int) (255 * (1f - (progress - 0.85f) / 0.15f));
        }
        if (progress <= 0.12f) {
            return 255;
        }
        float fade = (progress - 0.12f) / 0.88f;
        return (int) (255 * (1f - Math.min(1f, fade)));
    }

    /**
     * Resolves non-overlapping local Ys (HUD13): newest line keeps its raw Y, older lines are
     * pushed up so successive lines keep at least {@code minPitchLocalPx}. Single-line input is
     * byte-for-byte the legacy {@code -floatBaseOffset + offsetY/textScale} formula.
     */
    public static int[] resolveNonOverlappingLocalYs(java.util.List<Line> lines, long nowMillis, boolean reduceMotion, float textScale, int floatBaseOffset, int minPitchLocalPx) {
        if (lines == null || lines.isEmpty()) {
            return new int[0];
        }
        float safeScale = Float.isFinite(textScale) && textScale > 0f ? textScale : 1f;
        int pitch = Math.max(1, minPitchLocalPx);
        int n = lines.size();
        int[] raw = new int[n];
        for (int i = 0; i < n; i++) {
            Line line = lines.get(i);
            float offset = line == null ? 0f : floatOffsetY(line.progress(nowMillis), reduceMotion, line.rainbow());
            raw[i] = -floatBaseOffset + (int) (offset / safeScale);
        }
        int[] ys = new int[n];
        ys[n - 1] = raw[n - 1];
        for (int i = n - 2; i >= 0; i--) {
            ys[i] = Math.min(raw[i], ys[i + 1] - pitch);
        }
        return ys;
    }

    /** Saturated RGB cycle, no alpha. */
    public static int rainbowRgb(long nowMillis) {
        float h = ((nowMillis % RAINBOW_CYCLE_MILLIS) / (float) RAINBOW_CYCLE_MILLIS) * 6f;
        if (h < 0f) {
            h += 6f;
        }
        int i = (int) h;
        float f = h - i;
        float q = 1f - f;
        float r;
        float g;
        float b;
        switch (i % 6) {
            case 0 -> {
                r = 1f;
                g = f;
                b = 0f;
            }
            case 1 -> {
                r = q;
                g = 1f;
                b = 0f;
            }
            case 2 -> {
                r = 0f;
                g = 1f;
                b = f;
            }
            case 3 -> {
                r = 0f;
                g = q;
                b = 1f;
            }
            case 4 -> {
                r = f;
                g = 0f;
                b = 1f;
            }
            default -> {
                r = 1f;
                g = 0f;
                b = q;
            }
        }
        int ri = Math.round(r * 255f);
        int gi = Math.round(g * 255f);
        int bi = Math.round(b * 255f);
        return (ri << 16) | (gi << 8) | bi;
    }

    public static int colorWithAlpha(int rgb, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return (clamped << 24) | (rgb & 0xFFFFFF);
    }
}
