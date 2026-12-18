package dev.fugu.companion.client.tab;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure integer geometry for the MC UI v2 unified TAB overlay window (no Minecraft types, fully unit
 * testable across standard, compact, and narrow screen sizes).
 *
 * <p>All coordinates are GUI-scaled logical units (same units as {@code Screen.width/height}).
 */
public final class TabOverlayLayout {
    // Unified MC UI v2 floating stone window constants
    public static final int BASE_WIDTH = 442;
    public static final int BASE_HEIGHT = 256;
    public static final int WINDOW_MARGIN = 8;
    public static final int WIDE_MIN_WIDTH = 360;
    public static final int INNER_PAD = 6;
    public static final int PANE_GAP = 6;
    public static final int DIVIDER_WIDTH = 2;
    public static final int HEADER_HEIGHT = 18;
    public static final int SHORT_HEADER_HEIGHT = 16;
    public static final int FOOTER_HEIGHT = 12;
    public static final int UNIFIED_SEARCH_HEIGHT = 16;
    public static final int ROW_HEIGHT = 22;
    public static final int ROW_GAP = 2;
    public static final int ROW_PITCH = ROW_HEIGHT + ROW_GAP;
    public static final int SCROLLBAR_WIDTH = 6;
    public static final int DETAIL_HEADER_HEIGHT = 26;
    public static final int DETAIL_LINE_HEIGHT = 12;
    public static final int ACTION_BUTTON_HEIGHT = 18;
    public static final int ACTION_BUTTON_GAP = 4;
    public static final int PAY_INPUT_HEIGHT = 16;
    public static final int NOTICE_BANNER_HEIGHT = 22;
    public static final int CLOSE_BUTTON_SIZE = 16;
    public static final int SHORT_CLOSE_BUTTON_SIZE = 14;
    public static final int BACK_BUTTON_WIDTH = 48;
    public static final int MIN_THUMB_HEIGHT = 14;

    // Legacy constants retained for TabDetailFlow compatibility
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
    public static final int FOOTER_RESERVE = 12;

    public static final Rect EMPTY = new Rect(0, 0, 0, 0);

    public record Rect(int x, int y, int width, int height) {
        public Rect {
            if (width < 0) {
                width = 0;
            }
            if (height < 0) {
                height = 0;
            }
        }

        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean contains(double mouseX, double mouseY) {
            return width > 0
                    && height > 0
                    && mouseX >= x
                    && mouseX < x + width
                    && mouseY >= y
                    && mouseY < y + height;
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
            if (width <= 0 || height <= 0) {
                return true;
            }
            return x >= other.x
                    && y >= other.y
                    && right() <= other.right()
                    && bottom() <= other.bottom();
        }
    }

    /**
     * Complete geometry for the unified MC UI v2 TAB window (wide 2-pane or narrow 1-pane).
     */
    public record UnifiedLayout(
            boolean wide,
            boolean narrowDetailView,
            boolean payMode,
            Rect window,
            Rect header,
            Rect closeButton,
            Rect backButton,
            Rect footer,
            Rect leftPane,
            Rect divider,
            Rect rightPane,
            Rect searchBar,
            Rect listWell,
            Rect listViewport,
            Rect listScrollbar,
            Rect detailHeader,
            Rect detailParchment,
            Rect detailViewport,
            Rect detailScrollbar,
            Rect noticeBanner,
            Rect tradeButton,
            Rect payButton,
            Rect payInput,
            Rect payConfirmButton,
            Rect payCancelButton) {}

    /**
     * Detail-only layout retained for {@link TabDetailFlow} unit tests.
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

    /**
     * Computes the unified MC UI v2 floating stone window geometry.
     *
     * @param screenWidth logical GUI width
     * @param screenHeight logical GUI height
     * @param forceSinglePane true when physical window is narrow ({@code < 800x450})
     * @param narrowDetailView true when in 1-pane detail view (ignored in wide mode)
     * @param payMode true when pay amount input controls replace trade/pay buttons
     * @param hasNotice true when a notice banner needs space above the action band
     */
    public static UnifiedLayout computeUnified(
            int screenWidth,
            int screenHeight,
            boolean forceSinglePane,
            boolean narrowDetailView,
            boolean payMode,
            boolean hasNotice) {
        int sw = Math.max(1, screenWidth);
        int sh = Math.max(1, screenHeight);
        int margin = (sw >= 64 && sh >= 64) ? WINDOW_MARGIN : 2;
        int winW = Math.min(BASE_WIDTH, Math.max(1, sw - margin * 2));
        int winH = Math.min(BASE_HEIGHT, Math.max(1, sh - margin * 2));
        int winX = clampValue((sw - winW) / 2, margin, Math.max(margin, sw - margin - winW));
        int winY = clampValue((sh - winH) / 2, margin, Math.max(margin, sh - margin - winH));
        Rect window = new Rect(winX, winY, winW, winH);

        boolean wide = !forceSinglePane && sw >= WIDE_MIN_WIDTH && winW >= 340;
        boolean showDetailOnly = !wide && narrowDetailView;

        int headerH = winH < 210 ? SHORT_HEADER_HEIGHT : HEADER_HEIGHT;
        Rect header = new Rect(winX + 3, winY + 3, Math.max(0, winW - 6), headerH);

        int closeSize = headerH >= HEADER_HEIGHT ? CLOSE_BUTTON_SIZE : SHORT_CLOSE_BUTTON_SIZE;
        Rect closeButton =
                header.width() >= closeSize + 6
                        ? new Rect(
                                header.right() - closeSize - 2,
                                header.y() + Math.max(0, (headerH - closeSize) / 2),
                                closeSize,
                                closeSize)
                        : EMPTY;

        Rect backButton =
                showDetailOnly && header.width() >= BACK_BUTTON_WIDTH + closeSize + 14
                        ? new Rect(
                                header.x() + 6,
                                header.y() + 1,
                                BACK_BUTTON_WIDTH,
                                Math.max(10, headerH - 2))
                        : EMPTY;

        Rect footer =
                new Rect(
                        winX + INNER_PAD,
                        Math.max(header.bottom() + 2, window.bottom() - 3 - FOOTER_HEIGHT),
                        Math.max(0, winW - INNER_PAD * 2),
                        FOOTER_HEIGHT);

        int bodyTop = header.bottom() + 4;
        int bodyBottom = Math.max(bodyTop, footer.y() - 3);
        int bodyH = Math.max(0, bodyBottom - bodyTop);
        int bodyLeft = winX + INNER_PAD;
        int bodyW = Math.max(0, winW - INNER_PAD * 2);

        Rect leftPane;
        Rect divider;
        Rect rightPane;
        if (wide) {
            int contentW = Math.max(0, bodyW - PANE_GAP);
            int leftW = (int) Math.round(contentW * 0.52);
            int rightW = Math.max(0, contentW - leftW);
            leftPane = new Rect(bodyLeft, bodyTop, leftW, bodyH);
            int dividerX = leftPane.right() + Math.max(0, (PANE_GAP - DIVIDER_WIDTH) / 2);
            divider = new Rect(dividerX, bodyTop, DIVIDER_WIDTH, bodyH);
            rightPane = new Rect(leftPane.right() + PANE_GAP, bodyTop, rightW, bodyH);
        } else if (!showDetailOnly) {
            leftPane = new Rect(bodyLeft, bodyTop, bodyW, bodyH);
            divider = EMPTY;
            rightPane = EMPTY;
        } else {
            leftPane = EMPTY;
            divider = EMPTY;
            rightPane = new Rect(bodyLeft, bodyTop, bodyW, bodyH);
        }

        // Left pane: search bar + inset well with scrollable stone cards
        Rect searchBar = EMPTY;
        Rect listWell = EMPTY;
        Rect listViewport = EMPTY;
        Rect listScrollbar = EMPTY;
        if (!leftPane.isEmpty()) {
            int searchH = Math.min(UNIFIED_SEARCH_HEIGHT, Math.max(0, leftPane.height()));
            searchBar = new Rect(leftPane.x(), leftPane.y(), leftPane.width(), searchH);
            int wellTop = searchBar.bottom() + 4;
            int wellH = Math.max(0, leftPane.bottom() - wellTop);
            listWell = new Rect(leftPane.x(), wellTop, leftPane.width(), wellH);
            if (listWell.width() > 4 && listWell.height() > 4) {
                listViewport =
                        new Rect(
                                listWell.x() + 2,
                                listWell.y() + 2,
                                listWell.width() - 4,
                                listWell.height() - 4);
                listScrollbar =
                        new Rect(
                                listViewport.right() - SCROLLBAR_WIDTH,
                                listViewport.y(),
                                SCROLLBAR_WIDTH,
                                listViewport.height());
            }
        }

        // Right pane: detail header card + parchment body + optional notice + action band
        Rect detailHeader = EMPTY;
        Rect detailParchment = EMPTY;
        Rect detailViewport = EMPTY;
        Rect detailScrollbar = EMPTY;
        Rect noticeBanner = EMPTY;
        Rect tradeButton = EMPTY;
        Rect payButton = EMPTY;
        Rect payInput = EMPTY;
        Rect payConfirmButton = EMPTY;
        Rect payCancelButton = EMPTY;

        if (!rightPane.isEmpty()) {
            int headerCardH = Math.min(DETAIL_HEADER_HEIGHT, Math.max(0, rightPane.height()));
            detailHeader = new Rect(rightPane.x(), rightPane.y(), rightPane.width(), headerCardH);

            int btnY = Math.max(detailHeader.bottom() + 2, rightPane.bottom() - ACTION_BUTTON_HEIGHT);
            int btnH = Math.max(0, rightPane.bottom() - btnY);
            int halfW = Math.max(0, (rightPane.width() - ACTION_BUTTON_GAP) / 2);
            int secondW = Math.max(0, rightPane.width() - halfW - ACTION_BUTTON_GAP);

            int actionTop;
            if (payMode) {
                payConfirmButton = new Rect(rightPane.x(), btnY, halfW, btnH);
                payCancelButton =
                        new Rect(payConfirmButton.right() + ACTION_BUTTON_GAP, btnY, secondW, btnH);
                int inputY = Math.max(detailHeader.bottom() + 2, btnY - 3 - PAY_INPUT_HEIGHT);
                int inputH = Math.max(0, Math.min(PAY_INPUT_HEIGHT, btnY - 3 - inputY));
                payInput = new Rect(rightPane.x(), inputY, rightPane.width(), inputH);
                actionTop = payInput.y();
            } else {
                tradeButton = new Rect(rightPane.x(), btnY, halfW, btnH);
                payButton = new Rect(tradeButton.right() + ACTION_BUTTON_GAP, btnY, secondW, btnH);
                actionTop = btnY;
            }

            int parchmentTop = detailHeader.bottom() + 4;
            int parchmentBottom = Math.max(parchmentTop, actionTop - 4);
            if (hasNotice && parchmentBottom - parchmentTop >= NOTICE_BANNER_HEIGHT + 28) {
                int noticeY = actionTop - 3 - NOTICE_BANNER_HEIGHT;
                noticeBanner =
                        new Rect(rightPane.x(), noticeY, rightPane.width(), NOTICE_BANNER_HEIGHT);
                parchmentBottom = Math.max(parchmentTop, noticeBanner.y() - 3);
            }

            int parchmentH = Math.max(0, parchmentBottom - parchmentTop);
            detailParchment = new Rect(rightPane.x(), parchmentTop, rightPane.width(), parchmentH);
            if (detailParchment.width() > 8 && detailParchment.height() > 8) {
                detailViewport =
                        new Rect(
                                detailParchment.x() + 5,
                                detailParchment.y() + 4,
                                detailParchment.width() - 10,
                                detailParchment.height() - 8);
                detailScrollbar =
                        new Rect(
                                detailParchment.right() - SCROLLBAR_WIDTH - 2,
                                detailViewport.y(),
                                SCROLLBAR_WIDTH,
                                detailViewport.height());
            }
        }

        return new UnifiedLayout(
                wide,
                showDetailOnly,
                payMode,
                window,
                header,
                closeButton,
                backButton,
                footer,
                leftPane,
                divider,
                rightPane,
                searchBar,
                listWell,
                listViewport,
                listScrollbar,
                detailHeader,
                detailParchment,
                detailViewport,
                detailScrollbar,
                noticeBanner,
                tradeButton,
                payButton,
                payInput,
                payConfirmButton,
                payCancelButton);
    }

    /** Total pixel height of {@code itemCount} stone cards in the left list well. */
    public static int listContentHeight(int itemCount) {
        if (itemCount <= 0) {
            return 0;
        }
        return itemCount * ROW_HEIGHT + (itemCount - 1) * ROW_GAP;
    }

    /** Maximum vertical scroll offset in pixels. */
    public static int maxScroll(int contentHeight, int viewportHeight) {
        return Math.max(0, contentHeight - Math.max(0, viewportHeight));
    }

    /** Clamps a scroll offset into {@code [0, maxScroll]}. */
    public static int clampScroll(int scrollPx, int contentHeight, int viewportHeight) {
        return Math.max(0, Math.min(scrollPx, maxScroll(contentHeight, viewportHeight)));
    }

    /** Computes the bounding rectangle of player card {@code index} inside {@code listViewport}. */
    public static Rect listRowRect(
            Rect listViewport, int index, int scrollPx, boolean hasScrollbar) {
        if (listViewport == null || listViewport.isEmpty() || index < 0) {
            return EMPTY;
        }
        int rowW =
                hasScrollbar
                        ? Math.max(0, listViewport.width() - SCROLLBAR_WIDTH - 2)
                        : listViewport.width();
        int rowY = listViewport.y() + index * ROW_PITCH - scrollPx;
        return new Rect(listViewport.x(), rowY, rowW, ROW_HEIGHT);
    }

    /** Computes the scrollbar thumb rect inside {@code track} (empty if scrolling is unnecessary). */
    public static Rect scrollbarThumb(
            Rect track, int contentHeight, int viewportHeight, int scrollPx) {
        if (track == null || track.isEmpty() || viewportHeight <= 0 || contentHeight <= viewportHeight) {
            return EMPTY;
        }
        int max = maxScroll(contentHeight, viewportHeight);
        int clamped = clampScroll(scrollPx, contentHeight, viewportHeight);
        int thumbH =
                Math.max(
                        MIN_THUMB_HEIGHT,
                        Math.min(track.height(), (int) Math.round((double) viewportHeight * track.height() / contentHeight)));
        int travel = Math.max(0, track.height() - thumbH);
        int thumbY = track.y() + (max <= 0 ? 0 : (int) Math.round((double) clamped * travel / max));
        return new Rect(track.x(), thumbY, track.width(), thumbH);
    }

    /** Width the legacy detail-only panel would use on this screen. */
    public static int detailWidth(int screenWidth) {
        return Math.min(520, Math.max(1, screenWidth) - MARGIN * 2);
    }

    /** Legacy flow helper retained for {@link TabDetailFlow} unit tests. */
    public static DetailFlow computeDetailFlow(
            int screenWidth, int screenHeight, int contentHeight, boolean withSearch) {
        int w = Math.max(1, screenWidth);
        int h = Math.max(1, screenHeight);
        int width = detailWidth(w);
        boolean compact = h < 240;
        boolean showSearch = withSearch && !compact;
        int noticeHeight = compact ? LINE_HEIGHT : NOTICE_HEIGHT;
        int searchHeight = showSearch ? SEARCH_HEIGHT + 2 : 0;
        int fixedTop = PAD + TITLE_HEIGHT + 2 + searchHeight;
        int fixedBottom = PAD + BUTTON_HEIGHT * 2 + BUTTON_GAP + 3 + noticeHeight + 3;
        int maxContent = Math.max(0, h - MARGIN * 2 - fixedTop - fixedBottom);
        int content = Math.max(0, Math.min(contentHeight, maxContent));
        int height = Math.min(h - MARGIN * 2, fixedTop + content + fixedBottom);
        content = Math.max(0, Math.min(content, height - fixedTop - fixedBottom));
        int x = clampValue((w - width) / 2, MARGIN, Math.max(MARGIN, w - MARGIN - width));
        int y = clampValue((h - height) / 2, MARGIN, Math.max(MARGIN, h - MARGIN - height));
        Rect panel = new Rect(x, y, width, height);
        int searchTop = panel.y() + PAD + TITLE_HEIGHT + 2;
        Rect inner =
                new Rect(
                        panel.x() + PAD,
                        searchTop + searchHeight,
                        Math.max(0, panel.width() - PAD * 2),
                        content);
        Rect search =
                showSearch
                        ? new Rect(inner.x(), searchTop, inner.width(), SEARCH_HEIGHT)
                        : EMPTY;
        int afterContent = inner.bottom();
        Rect close =
                new Rect(panel.right() - 2 - CLOSE_SIZE, panel.y() + 2, CLOSE_SIZE, CLOSE_SIZE);
        Rect back = new Rect(inner.x(), panel.y() + 2, 52, TITLE_HEIGHT);
        int buttonsTop = panel.bottom() - PAD - BUTTON_HEIGHT * 2 - BUTTON_GAP;
        Rect trade = new Rect(inner.x(), buttonsTop, inner.width(), BUTTON_HEIGHT);
        Rect pay =
                new Rect(
                        inner.x(),
                        buttonsTop + BUTTON_HEIGHT + BUTTON_GAP,
                        inner.width(),
                        BUTTON_HEIGHT);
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
                close.inside(panel) ? close : EMPTY,
                back.inside(panel) ? back : EMPTY,
                compact);
    }

    public static final long EDGE_TOLERANCE_PX = 2L;

    /** Hit-tests rendered row rectangles by nearest vertical centre. */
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
            double distance = mouseY < row.y() ? row.y() - mouseY : mouseY - (row.bottom() - 1);
            if (distance > 0 && distance <= EDGE_TOLERANCE_PX && distance < bestDistance) {
                best = row;
                bestDistance = distance;
            }
        }
        return best;
    }

    public static Rect unionOf(List<TabRowRect> rows) {
        if (rows == null || rows.isEmpty()) {
            return EMPTY;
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

    private static int clampValue(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
