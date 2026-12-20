package dev.fugu.companion.fabric.client.guide;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Pure layout/selection/scroll/wrap logic for {@link AdventureGuideScreen} (B-287). No Minecraft
 * types are used here so the geometry stays unit-testable in the plain JUnit source set.
 *
 * <p>The panel prefers the MC UI v2 reference size ({@code 442x256}) and shrinks to fit smaller
 * screens (minimum supported screen {@code 360x226}). Wide panels use a two-column layout
 * (chapter list left, detail right); narrow panels fall back to a chapter strip on top and a
 * full-width detail below. All returned rects stay inside the panel.
 */
public final class GuideUiLayout {
    public static final int PREFERRED_PANEL_WIDTH = 442;
    public static final int PREFERRED_PANEL_HEIGHT = 256;
    public static final int SCREEN_MARGIN = 4;
    public static final int INNER_PADDING = 8;
    public static final int HEADER_HEIGHT = 18;
    /** Below this panel width the two-column list is replaced by a top strip. */
    public static final int WIDE_MIN_PANEL_WIDTH = 300;
    public static final int FOOTER_HEIGHT = 20;
    /** Pixels scrolled per mouse-wheel notch. */
    public static final int SCROLL_STEP = 18;

    private GuideUiLayout() {}

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        public boolean contains(double mx, double my) {
            return !isEmpty() && mx >= x && mx < right() && my >= y && my < bottom();
        }

        public boolean containsRect(Rect inner) {
            if (inner == null || inner.isEmpty()) {
                return true;
            }
            if (isEmpty()) {
                return false;
            }
            return inner.x() >= x
                    && inner.y() >= y
                    && inner.right() <= right()
                    && inner.bottom() <= bottom();
        }
    }

    public record Layout(
            Rect panel,
            Rect header,
            Rect progressBar,
            Rect chapterList,
            List<Rect> chapterRows,
            Rect detail,
            Rect prevButton,
            Rect nextButton,
            Rect hubButton,
            Rect backButton,
            boolean narrow) {
        public Layout {
            chapterRows = chapterRows == null ? List.of() : List.copyOf(chapterRows);
        }
    }

    public static Layout compute(int screenW, int screenH) {
        return compute(screenW, screenH, false);
    }

    public static Layout compute(int screenW, int screenH, boolean hubAvailable) {
        Rect empty = new Rect(0, 0, 0, 0);
        if (screenW <= 0 || screenH <= 0) {
            return new Layout(
                    empty, empty, empty, empty, List.of(), empty, empty, empty, empty, empty, false);
        }
        int panelW = Math.min(PREFERRED_PANEL_WIDTH, Math.max(0, screenW - SCREEN_MARGIN * 2));
        int panelH = Math.min(PREFERRED_PANEL_HEIGHT, Math.max(0, screenH - SCREEN_MARGIN * 2));
        Rect panel = new Rect((screenW - panelW) / 2, (screenH - panelH) / 2, panelW, panelH);

        int innerX = panel.x() + INNER_PADDING;
        int innerW = Math.max(0, panel.width() - INNER_PADDING * 2);
        Rect header = new Rect(innerX, panel.y() + INNER_PADDING, innerW, HEADER_HEIGHT);

        int progressY = header.bottom() + 4;
        int barW = Math.min(120, Math.max(0, innerW / 3));
        Rect progressBar = new Rect(innerX, progressY + 3, barW, 5);

        int footerY = panel.bottom() - INNER_PADDING - FOOTER_HEIGHT;
        int contentY = progressY + 12 + 4;
        int contentH = Math.max(0, footerY - 4 - contentY);

        Rect prevButton;
        Rect nextButton;
        Rect hubButton;
        Rect backButton;
        if (hubAvailable && innerW >= 304) {
            prevButton = new Rect(innerX, footerY, 56, FOOTER_HEIGHT);
            nextButton = new Rect(innerX + 60, footerY, 56, FOOTER_HEIGHT);
            backButton = new Rect(panel.right() - INNER_PADDING - 68, footerY, 68, FOOTER_HEIGHT);
            hubButton = new Rect(backButton.x() - 4 - 88, footerY, 88, FOOTER_HEIGHT);
        } else {
            prevButton = new Rect(innerX, footerY, 64, FOOTER_HEIGHT);
            nextButton = new Rect(innerX + 68, footerY, 64, FOOTER_HEIGHT);
            backButton = new Rect(panel.right() - INNER_PADDING - 72, footerY, 72, FOOTER_HEIGHT);
            hubButton = empty;
        }

        boolean narrow = panel.width() < WIDE_MIN_PANEL_WIDTH;
        Rect chapterList;
        List<Rect> rows = new ArrayList<>();
        Rect detail;
        if (narrow) {
            int stripH = 16;
            chapterList = new Rect(innerX, contentY, innerW, stripH);
            int gap = 2;
            int rowW = Math.max(0, (innerW - gap * 6) / 7);
            for (int i = 0; i < 7; i++) {
                rows.add(new Rect(innerX + i * (rowW + gap), contentY, rowW, stripH));
            }
            detail = new Rect(
                    innerX, contentY + stripH + 4, innerW, Math.max(0, contentH - stripH - 4));
        } else {
            int listW = Math.max(96, Math.min(128, innerW * 30 / 100));
            chapterList = new Rect(innerX, contentY, listW, contentH);
            int gap = 2;
            int rowH = Math.max(8, (contentH - gap * 6) / 7);
            for (int i = 0; i < 7; i++) {
                rows.add(new Rect(innerX, contentY + i * (rowH + gap), listW, rowH));
            }
            detail = new Rect(
                    innerX + listW + 4,
                    contentY,
                    Math.max(0, innerW - listW - 4),
                    contentH);
        }
        return new Layout(
                panel, header, progressBar, chapterList, rows, detail,
                prevButton, nextButton, hubButton, backButton, narrow);
    }

    // ------------------------------------------------------------------ selection

    public static int clampChapter(int index, int chapterCount) {
        if (chapterCount <= 0) {
            return 0;
        }
        return Math.max(0, Math.min(chapterCount - 1, index));
    }

    /** Moves the chapter selection by {@code delta}, clamped to the available chapters. */
    public static int moveChapter(int index, int delta, int chapterCount) {
        return clampChapter(index + delta, chapterCount);
    }

    // ------------------------------------------------------------------ scroll

    public static int maxScroll(int contentHeight, int viewportHeight) {
        return Math.max(0, contentHeight - Math.max(0, viewportHeight));
    }

    public static int clampScroll(int offset, int contentHeight, int viewportHeight) {
        return Math.max(0, Math.min(maxScroll(contentHeight, viewportHeight), offset));
    }

    /** Applies a mouse-wheel delta (positive = wheel up = scroll up) in {@link #SCROLL_STEP}px. */
    public static int scrollByWheel(
            int offset, double scrollY, int contentHeight, int viewportHeight) {
        int delta = (int) Math.round(-scrollY * SCROLL_STEP);
        return clampScroll(offset + delta, contentHeight, viewportHeight);
    }

    // ------------------------------------------------------------------ progress

    public static float progressFraction(int completedSteps, int totalSteps) {
        if (totalSteps <= 0) {
            return 0.0f;
        }
        float fraction = (float) completedSteps / (float) totalSteps;
        return Math.max(0.0f, Math.min(1.0f, fraction));
    }

    // ------------------------------------------------------------------ wrap

    /**
     * Greedy character wrap: fills each line with as many characters as fit in {@code maxWidth}
     * (measured by {@code measurer}, e.g. the MC font width). A single character wider than the
     * limit still gets its own line so wrapping always terminates. Empty text yields one empty
     * line.
     */
    public static List<String> wrap(String text, int maxWidth, Function<String, Integer> measurer) {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            lines.add("");
            return lines;
        }
        if (maxWidth <= 0) {
            lines.add(text);
            return lines;
        }
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            String candidate = line.length() == 0 ? String.valueOf(c) : line.toString() + c;
            if (line.length() > 0 && measurer.apply(candidate) > maxWidth) {
                lines.add(line.toString());
                line = new StringBuilder().append(c);
            } else {
                line.append(c);
            }
        }
        lines.add(line.toString());
        return lines;
    }
}
