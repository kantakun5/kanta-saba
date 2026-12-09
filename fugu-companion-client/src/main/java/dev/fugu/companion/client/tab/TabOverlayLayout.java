package dev.fugu.companion.client.tab;

import java.util.ArrayList;
import java.util.List;

/**
 * Geometry for the TAB overlay: the re-drawn vanilla list plus a stone-grey detail panel.
 *
 * <p>Pure integer layout, no Minecraft types, so resize / tiny GUI scale can be unit tested. The
 * panel is placed only in space that is actually free around the captured TAB rectangle (right,
 * left, below, above, in that order). It never clamps on top of the list: if a side is too narrow it
 * is rejected, and the below/above candidate is used instead. On a short screen the panel drops the
 * search row and shows fewer detail lines rather than covering a row or the TAB footer.
 *
 * <p>All coordinates are GUI-scaled units (the same units as Screen.width/height and
 * GuiGraphicsExtractor.guiWidth/guiHeight), never window pixels.
 */
public final class TabOverlayLayout {
    public static final int MARGIN = 4;
    public static final int PANEL_WIDTH = 224;
    public static final int MIN_PANEL_WIDTH = 150;
    public static final int MIN_PANEL_HEIGHT = 56;
    public static final int GAP = 4;

    public static final int PAD = 5;
    public static final int TITLE_HEIGHT = 12;
    public static final int LINE_HEIGHT = 9;
    public static final int NOTICE_HEIGHT = 18;
    public static final int SEARCH_HEIGHT = 9;
    public static final int BUTTON_HEIGHT = 14;
    public static final int BUTTON_GAP = 2;
    public static final int CLOSE_SIZE = 10;

    /** Space below the captured rows that the TAB footer can occupy. */
    public static final int FOOTER_RESERVE = 12;

    public record Rect(int x, int y, int width, int height) {
        public Rect {
            if (width < 0) {
                width = 0;
            }
            if (height < 0) {
                height = 0;
            }
        }

        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        }

        public boolean intersects(Rect other) {
            if (width <= 0 || height <= 0 || other.width <= 0 || other.height <= 0) {
                return false;
            }
            return x < other.right()
                    && other.x < right()
                    && y < other.bottom()
                    && other.y < bottom();
        }

        public boolean inside(Rect other) {
            return x >= other.x
                    && y >= other.y
                    && right() <= other.right()
                    && bottom() <= other.bottom();
        }
    }

    /**
     * @param visibleLines how many detail lines actually fit; the caller draws only these
     * @param compact true when the search row was dropped to keep the panel disjoint
     */
    public record Layout(
            Rect list,
            Rect panel,
            Rect notice,
            Rect search,
            Rect trade,
            Rect pay,
            Rect close,
            Rect back,
            List<Rect> lines,
            int visibleLines,
            boolean compact) {

        public Layout {
            lines = List.copyOf(lines);
        }
    }

    /**
     * Detail-only layout whose content area is sized from the real wrapped height (not from a fixed
     * line count). The search row sits just under the title, the fields take the middle, and the
     * notice + buttons are pinned to the bottom, so none of them can overlap the fields.
     */
    public record DetailFlow(
            Rect panel,
            Rect content,
            Rect notice,
            Rect search,
            Rect trade,
            Rect pay,
            Rect close,
            Rect back,
            boolean compact) {}

    private TabOverlayLayout() {}

    /** Width the detail-only panel would use on this screen. */
    public static int detailWidth(int screenWidth) {
        return Math.min(520, Math.max(1, screenWidth) - MARGIN * 2);
    }

    /**
     * @param contentHeight the height needed by all fields after wrapping; the panel grows to it and
     *     shrinks (with {@code hidden} fields reported by {@link TabDetailFlow}) when the screen is
     *     shorter
     */
    public static DetailFlow computeDetailFlow(
            int screenWidth, int screenHeight, int contentHeight, boolean withSearch) {
        int w = Math.max(1, screenWidth);
        int h = Math.max(1, screenHeight);
        int width = detailWidth(w);
        // Very short screens drop the search row and use a one-line notice, so the fields keep room.
        boolean compact = h < 240;
        boolean showSearch = withSearch && !compact;
        int noticeHeight = compact ? LINE_HEIGHT : NOTICE_HEIGHT;
        int searchHeight = showSearch ? SEARCH_HEIGHT + 2 : 0;
        int fixedTop = PAD + TITLE_HEIGHT + 2 + searchHeight;
        int fixedBottom = PAD + BUTTON_HEIGHT * 2 + BUTTON_GAP + 3 + noticeHeight + 3;
        int maxContent = Math.max(0, h - MARGIN * 2 - fixedTop - fixedBottom);
        int content = Math.max(0, Math.min(contentHeight, maxContent));
        int height = Math.min(h - MARGIN * 2, fixedTop + content + fixedBottom);
        // Re-fit the content to the height that actually fit.
        content = Math.max(0, Math.min(content, height - fixedTop - fixedBottom));
        int x = clampValue((w - width) / 2, MARGIN, Math.max(MARGIN, w - MARGIN - width));
        int y = clampValue((h - height) / 2, MARGIN, Math.max(MARGIN, h - MARGIN - height));
        Rect panel = new Rect(x, y, width, height);
        int searchTop = panel.y() + PAD + TITLE_HEIGHT + 2;
        Rect inner = new Rect(
                panel.x() + PAD,
                searchTop + searchHeight,
                Math.max(0, panel.width() - PAD * 2),
                content);
        Rect search =
                showSearch
                        ? new Rect(inner.x(), searchTop, inner.width(), SEARCH_HEIGHT)
                        : new Rect(0, 0, 0, 0);
        int afterContent = inner.bottom();
        Rect close =
                new Rect(panel.right() - 2 - CLOSE_SIZE, panel.y() + 2, CLOSE_SIZE, CLOSE_SIZE);
        Rect back = new Rect(inner.x(), panel.y() + 2, 52, TITLE_HEIGHT);
        int buttonsTop = panel.bottom() - PAD - BUTTON_HEIGHT * 2 - BUTTON_GAP;
        Rect trade = new Rect(inner.x(), buttonsTop, inner.width(), BUTTON_HEIGHT);
        Rect pay = new Rect(inner.x(), buttonsTop + BUTTON_HEIGHT + BUTTON_GAP, inner.width(), BUTTON_HEIGHT);
        Rect notice =
                new Rect(
                        inner.x(),
                        Math.min(afterContent + 3, buttonsTop - 3 - noticeHeight),
                        inner.width(),
                        noticeHeight);
        return new DetailFlow(
                panel,
                inner,
                notice,
                search,
                trade,
                pay,
                close.inside(panel) ? close : new Rect(0, 0, 0, 0),
                back.inside(panel) ? back : new Rect(0, 0, 0, 0),
                compact);
    }

    public static Layout compute(int screenWidth, int screenHeight, Rect listBounds, int contentLines) {
        int w = Math.max(1, screenWidth);
        int h = Math.max(1, screenHeight);
        Rect list = clamp(listBounds, w, h);
        int lines = Math.max(0, contentLines);

        // Reserve room for the TAB footer below the last captured row.
        Rect occupied =
                new Rect(list.x(), list.y(), list.width(), Math.min(list.height() + FOOTER_RESERVE,
                        Math.max(0, h - MARGIN - list.y())));

        int rightFree = (w - MARGIN) - (occupied.right() + GAP);
        int leftFree = (occupied.x() - GAP) - MARGIN;
        int belowFree = (h - MARGIN) - (occupied.bottom() + GAP);
        int aboveFree = (occupied.y() - GAP) - MARGIN;

        int widthSide = Math.max(rightFree, leftFree);
        int heightVertical = Math.max(belowFree, aboveFree);

        Rect panel;
        boolean compact = true;
        boolean side = widthSide >= MIN_PANEL_WIDTH;
        if (side) {
            boolean right = rightFree >= leftFree;
            int width = Math.min(PANEL_WIDTH, Math.max(MIN_PANEL_WIDTH, widthSide));
            int height = Math.min(desiredHeight(false, lines), h - MARGIN * 2);
            compact = false;
            int x = right ? occupied.right() + GAP : occupied.x() - GAP - width;
            if (x < MARGIN || x + width > w - MARGIN) {
                // The free space was not actually usable; fall through to the vertical candidate.
                side = false;
                panel = new Rect(0, 0, 0, 0);
            } else {
                int y = clampValue(list.y(), MARGIN, Math.max(MARGIN, h - MARGIN - height));
                panel = new Rect(x, y, width, height);
            }
        } else {
            panel = new Rect(0, 0, 0, 0);
        }

        if (!side) {
            boolean below = belowFree >= aboveFree;
            int available = below ? belowFree : aboveFree;
            if (available >= MIN_PANEL_HEIGHT) {
                int width = Math.min(PANEL_WIDTH, w - MARGIN * 2);
                int full = desiredHeight(false, lines);
                int compactHeight = desiredHeight(true, lines);
                if (full <= available) {
                    compact = false;
                    panel = new Rect(centerX(occupied, width, w), below ? occupied.bottom() + GAP
                            : occupied.y() - GAP - full, width, full);
                } else {
                    compact = true;
                    int height = Math.min(compactHeight, available);
                    panel = new Rect(centerX(occupied, width, w), below ? occupied.bottom() + GAP
                            : occupied.y() - GAP - height, width, Math.max(0, height));
                }
            } else {
                // No disjoint area at all. Do not paint over the list; the screen shows a hint.
                compact = true;
                panel = new Rect(0, 0, 0, 0);
            }
        }

        if (panel.width() <= 0 || panel.height() <= 0) {
            return new Layout(
                    list,
                    panel,
                    new Rect(0, 0, 0, 0),
                    new Rect(0, 0, 0, 0),
                    new Rect(0, 0, 0, 0),
                    new Rect(0, 0, 0, 0),
                    new Rect(0, 0, 0, 0),
                    new Rect(0, 0, 0, 0),
                    List.of(),
                    0,
                    true);
        }

        int fixed = fixedHeight(compact);
        int visible = Math.max(0, Math.min(lines, (panel.height() - fixed) / LINE_HEIGHT));
        int height = Math.min(h - MARGIN * 2, fixed + visible * LINE_HEIGHT);
        if (height < panel.height()) {
            int y = panel.y();
            if (panel.bottom() > h - MARGIN) {
                y = Math.max(MARGIN, h - MARGIN - height);
            }
            panel = new Rect(panel.x(), y, panel.width(), height);
        }

        int innerX = panel.x() + PAD;
        int innerWidth = Math.max(0, panel.width() - PAD * 2);
        Rect close =
                new Rect(panel.right() - 2 - CLOSE_SIZE, panel.y() + 2, CLOSE_SIZE, CLOSE_SIZE);

        List<Rect> lineRects = new ArrayList<>(visible);
        int lineTop = panel.y() + PAD + TITLE_HEIGHT + 2;
        for (int i = 0; i < visible; i++) {
            lineRects.add(new Rect(innerX, lineTop + i * LINE_HEIGHT, innerWidth, LINE_HEIGHT - 1));
        }

        int buttonsTop = panel.bottom() - PAD - BUTTON_HEIGHT * 2 - BUTTON_GAP;
        Rect trade = new Rect(innerX, buttonsTop, innerWidth, BUTTON_HEIGHT);
        Rect pay = new Rect(innerX, buttonsTop + BUTTON_HEIGHT + BUTTON_GAP, innerWidth, BUTTON_HEIGHT);
        int noticeTop = buttonsTop - 3 - NOTICE_HEIGHT;
        Rect notice = new Rect(innerX, noticeTop, innerWidth, NOTICE_HEIGHT);
        Rect search =
                compact
                        ? new Rect(0, 0, 0, 0)
                        : new Rect(innerX, noticeTop - SEARCH_HEIGHT, innerWidth, SEARCH_HEIGHT);
        boolean controlsFit = panel.height() >= fixed;
        if (!controlsFit) {
            trade = new Rect(0, 0, 0, 0);
            pay = new Rect(0, 0, 0, 0);
            notice = new Rect(0, 0, 0, 0);
            search = new Rect(0, 0, 0, 0);
        }

        return new Layout(
                list, panel, notice, search, trade, pay, close, new Rect(0, 0, 0, 0),
                lineRects, visible, compact);
    }

    /**
     * A dedicated detail view for small windows: the list is not drawn at all, so the panel cannot
     * steal hover or overlap a row. The caller switches to this mode from the list view.
     */
    public static Layout computeDetailOnly(int screenWidth, int screenHeight, int contentLines) {
        int w = Math.max(1, screenWidth);
        int h = Math.max(1, screenHeight);
        int lines = Math.max(0, contentLines);
        int width = Math.min(520, w - MARGIN * 2);
        int fixed = fixedHeight(false);
        int desired = fixed + lines * LINE_HEIGHT;
        int height = Math.min(desired, h - MARGIN * 2);
        int visible = Math.max(0, Math.min(lines, (height - fixed) / LINE_HEIGHT));
        if (visible < lines) {
            height = Math.min(h - MARGIN * 2, fixed + visible * LINE_HEIGHT);
        }
        int x = clampValue((w - width) / 2, MARGIN, Math.max(MARGIN, w - MARGIN - width));
        int y = clampValue((h - height) / 2, MARGIN, Math.max(MARGIN, h - MARGIN - height));
        Rect panel = new Rect(x, y, width, height);
        int innerX = panel.x() + PAD;
        int innerWidth = Math.max(0, panel.width() - PAD * 2);
        Rect close =
                new Rect(panel.right() - 2 - CLOSE_SIZE, panel.y() + 2, CLOSE_SIZE, CLOSE_SIZE);
        Rect back = new Rect(innerX, panel.y() + 2, 52, TITLE_HEIGHT);
        List<Rect> lineRects = new ArrayList<>(visible);
        int lineTop = panel.y() + PAD + TITLE_HEIGHT + 2;
        for (int i = 0; i < visible; i++) {
            lineRects.add(new Rect(innerX, lineTop + i * LINE_HEIGHT, innerWidth, LINE_HEIGHT - 1));
        }
        int buttonsTop = panel.bottom() - PAD - BUTTON_HEIGHT * 2 - BUTTON_GAP;
        Rect trade = new Rect(innerX, buttonsTop, innerWidth, BUTTON_HEIGHT);
        Rect pay = new Rect(innerX, buttonsTop + BUTTON_HEIGHT + BUTTON_GAP, innerWidth, BUTTON_HEIGHT);
        int noticeTop = buttonsTop - 3 - NOTICE_HEIGHT;
        Rect notice = new Rect(innerX, noticeTop, innerWidth, NOTICE_HEIGHT);
        Rect search = new Rect(innerX, noticeTop - SEARCH_HEIGHT, innerWidth, SEARCH_HEIGHT);
        boolean controlsFit = panel.height() >= fixed;
        if (!controlsFit) {
            trade = new Rect(0, 0, 0, 0);
            pay = new Rect(0, 0, 0, 0);
            notice = new Rect(0, 0, 0, 0);
            search = new Rect(0, 0, 0, 0);
        }
        return new Layout(
                new Rect(0, 0, 0, 0),
                panel,
                notice,
                search,
                trade,
                pay,
                close.inside(panel) ? close : new Rect(0, 0, 0, 0),
                back.inside(panel) ? back : new Rect(0, 0, 0, 0),
                lineRects,
                visible,
                false);
    }

    /** Centered box used when the vanilla list could not be captured (draw-only fallback). */
    public static Rect fallbackList(int screenWidth, int screenHeight, int rowCount) {
        int w = Math.max(60, Math.min(320, screenWidth - MARGIN * 2));
        int rows = Math.max(1, Math.min(rowCount, 20));
        int h = Math.max(24, Math.min(rows * LINE_HEIGHT + 18, screenHeight - MARGIN * 2));
        return new Rect((screenWidth - w) / 2, Math.max(MARGIN, (screenHeight - h) / 2), w, h);
    }

    public static Rect unionOf(List<TabRowRect> rows) {
        if (rows == null || rows.isEmpty()) {
            return new Rect(0, 0, 0, 0);
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (TabRowRect row : rows) {
            minX = Math.min(minX, row.x());
            minY = Math.min(minY, row.y());
            maxX = Math.max(maxX, row.right());
            maxY = Math.max(maxY, row.bottom());
        }
        return new Rect(minX, minY, maxX - minX, maxY - minY);
    }

    public static final long EDGE_TOLERANCE_PX = 2L;

    /**
     * Row under the cursor.
     *
     * <p>R4 clicked row 2 at 640x360 and opened row 1. The captured bands are 9px tall and can be
     * adjacent, so:
     *
     * <ul>
     *   <li>an exact band match is resolved by the nearest band centre, never by list order (a
     *       duplicated/overlapping capture can no longer make the first row win);
     *   <li>a click 1-2px outside a band (font/rounding at the edge) still resolves to that band,
     *       so the row the player sees highlighted is the row they select.
     * </ul>
     *
     * <p>The caller additionally falls back to the hovered row when this returns null, so a click
     * can never land on a row that is not the one under the visible highlight.
     */
    public static TabRowRect hit(List<TabRowRect> rows, double mouseX, double mouseY) {
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        TabRowRect best = null;
        double bestDistance = Double.MAX_VALUE;
        for (TabRowRect row : rows) {
            if (mouseX < row.x() || mouseX >= row.right()) {
                continue;
            }
            if (mouseY >= row.y() && mouseY < row.bottom()) {
                double distance = Math.abs((row.y() + row.bottom()) / 2.0 - mouseY);
                if (distance < bestDistance) {
                    best = row;
                    bestDistance = distance;
                }
            }
        }
        if (best != null) {
            return best;
        }
        for (TabRowRect row : rows) {
            if (mouseX < row.x() || mouseX >= row.right()) {
                continue;
            }
            double distance =
                    mouseY < row.y() ? row.y() - mouseY : mouseY - (row.bottom() - 1);
            if (distance > 0 && distance <= EDGE_TOLERANCE_PX && distance < bestDistance) {
                best = row;
                bestDistance = distance;
            }
        }
        return best;
    }

    /**
     * Fixed rows other than detail lines. Compact mode drops the offline-search row so a short
     * screen can still show a useful number of lines and both buttons.
     */
    public static int fixedHeight(boolean compact) {
        return PAD
                + TITLE_HEIGHT
                + 2
                + NOTICE_HEIGHT
                + 3
                + (compact ? 0 : SEARCH_HEIGHT)
                + BUTTON_HEIGHT * 2
                + BUTTON_GAP
                + PAD;
    }

    private static int desiredHeight(boolean compact, int lines) {
        return fixedHeight(compact) + Math.max(0, lines) * LINE_HEIGHT;
    }

    private static int centerX(Rect list, int width, int screenWidth) {
        int preferred = list.x() + (list.width() - width) / 2;
        return clampValue(preferred, MARGIN, Math.max(MARGIN, screenWidth - MARGIN - width));
    }

    private static Rect clamp(Rect rect, int screenWidth, int screenHeight) {
        int width = Math.max(0, Math.min(rect.width(), screenWidth - MARGIN * 2));
        int height = Math.max(0, Math.min(rect.height(), screenHeight - MARGIN * 2));
        int x = clampValue(rect.x(), MARGIN, Math.max(MARGIN, screenWidth - MARGIN - width));
        int y = clampValue(rect.y(), MARGIN, Math.max(MARGIN, screenHeight - MARGIN - height));
        return new Rect(x, y, width, height);
    }

    private static int clampValue(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
