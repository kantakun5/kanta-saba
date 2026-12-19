package dev.fugu.companion.fabric.client.life;

/**
 * Pure scroll-window maths for the milestone list in {@link FuguLifeScreen}. The screen
 * shows a fixed number of rows ({@code pageSize}, 6 at the base layout) while the server
 * may send up to 42 rows (7 jobs × 6 milestone levels); mouse-wheel scrolling moves the
 * window one row at a time and {@link #window} clamps it so every row is reachable.
 */
public final class LifeMilestoneScrollMath {
    /**
     * Footer note for the milestones tab (B-284): Lv60/80/100 milestone rewards
     * are main-only. Kept short so the footer fit alongside the scroll position
     * and the workshop Wave4 note (see {@code FuguLifeScreen}).
     */
    public static final String MAIN_ONLY_FOOTER_NOTE = "Lv60/80/100はメイン限定";

    private LifeMilestoneScrollMath() {}

    /** Visible slice {@code [start, endExclusive)} of {@code total} rows. */
    public record Window(
            int total, int pageSize, int offset, int start, int endExclusive, int pageCount,
            int pageIndex) {}

    public static int safePageSize(int pageSize) {
        return Math.max(1, pageSize);
    }

    public static int safeTotal(int total) {
        return Math.max(0, total);
    }

    /** Largest legal first-row offset; {@code 0} when everything fits in one window. */
    public static int maxOffset(int total, int pageSize) {
        int safeTotal = safeTotal(total);
        int safePage = safePageSize(pageSize);
        return Math.max(0, safeTotal - safePage);
    }

    public static int clampOffset(int offset, int total, int pageSize) {
        return Math.max(0, Math.min(maxOffset(total, pageSize), offset));
    }

    public static int pageCount(int total, int pageSize) {
        int safeTotal = safeTotal(total);
        if (safeTotal == 0) {
            return 0;
        }
        int safePage = safePageSize(pageSize);
        return (safeTotal + safePage - 1) / safePage;
    }

    /** First-row offset for a zero-based page index, clamped into the legal range. */
    public static int offsetForPage(int page, int total, int pageSize) {
        int pages = pageCount(total, pageSize);
        if (pages == 0) {
            return 0;
        }
        int safePage = Math.max(0, Math.min(pages - 1, page));
        return clampOffset(safePage * safePageSize(pageSize), total, pageSize);
    }

    /** Window for a (possibly out-of-range) first-row offset. */
    public static Window window(int offset, int total, int pageSize) {
        int safeTotal = safeTotal(total);
        int safePage = safePageSize(pageSize);
        int clamped = clampOffset(offset, safeTotal, safePage);
        int end = Math.min(safeTotal, clamped + safePage);
        int pages = pageCount(safeTotal, safePage);
        int pageIndex = pages == 0 ? 0 : Math.min(pages - 1, clamped / safePage);
        return new Window(safeTotal, safePage, clamped, clamped, end, pages, pageIndex);
    }

    /**
     * Offset after a mouse-wheel notch: wheel up ({@code deltaY > 0}) moves the window
     * towards the first row, wheel down towards the last row, one row per notch
     * (fractional deltas are rounded to the nearest whole row, minimum one row).
     */
    public static int scrolledOffset(int offset, int total, int pageSize, double deltaY) {
        if (Double.isNaN(deltaY) || deltaY == 0.0) {
            return clampOffset(offset, total, pageSize);
        }
        int rows = (int) Math.max(1L, Math.round(Math.abs(deltaY)));
        int next = deltaY > 0.0 ? offset - rows : offset + rows;
        return clampOffset(next, total, pageSize);
    }

    /** Human-readable position shown in the footer, e.g. {@code "1-6 / 42"}. */
    public static String positionLabel(Window window) {
        if (window == null || window.total() <= 0) {
            return "0 / 0";
        }
        return (window.start() + 1) + "-" + window.endExclusive() + " / " + window.total();
    }
}
