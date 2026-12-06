package dev.fugu.companion.client.fishing;

import dev.fugu.companion.client.ui.McUiPalette;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java layout geometry and WCAG-verified {@link McUiPalette} helpers for the Plan C
 * {@code 442x256} 2-container stone {@code FishingTerminalScreen} (138px left dock + 4px gap +
 * 300px right stone panel with 6 seamless top Creative tabs).
 */
public final class FishingLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int LEFT_WIDTH_DEFAULT = 138;
    public static final int RIGHT_WIDTH_DEFAULT = 300;
    public static final int PANEL_GAP = 4;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int INNER_PAD = 6;
    public static final int SECTION_GAP = 3;
    public static final int WELL_PAD = 4;

    public static final int TAB_COUNT = 6;
    public static final int FILTER_PILL_COUNT = 6;
    public static final int DEX_COLS = 5;
    public static final int DEX_ROWS = 4;
    public static final int DEX_SLOTS_PER_PAGE = DEX_COLS * DEX_ROWS;
    public static final int SHOP_COLS = 2;
    public static final int SHOP_ROWS = 3;
    public static final int SHOP_CARD_COUNT = SHOP_COLS * SHOP_ROWS;
    public static final int DEFAULT_LIST_ROWS = 6;
    public static final int TOURNEY_TOP_COUNT = 5;

    private static final String[] TAB_IDS = {
        FishingSnapshot.TAB_DEX,
        FishingSnapshot.TAB_MARKET,
        FishingSnapshot.TAB_SHOP,
        FishingSnapshot.TAB_RECORDS,
        FishingSnapshot.TAB_TOURNEY,
        FishingSnapshot.TAB_TANKS
    };
    private static final String[] TAB_LABELS = {"図鑑", "売却", "お店", "記録", "大会", "水槽"};

    private static final String[] FILTER_IDS = {
        FishingSnapshot.FILTER_ALL,
        FishingSnapshot.FILTER_COMMON,
        FishingSnapshot.FILTER_UNCOMMON,
        FishingSnapshot.FILTER_RARE,
        FishingSnapshot.FILTER_EPIC,
        FishingSnapshot.FILTER_LEGENDARY
    };
    private static final String[] FILTER_LABELS = {"全", "C", "U", "R", "E", "L"};

    private FishingLayoutMath() {}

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

        public boolean intersects(Rect other) {
            if (other == null || isEmpty() || other.isEmpty()) {
                return false;
            }
            return x < other.right() && right() > other.x() && y < other.bottom() && bottom() > other.y();
        }

        public boolean containsRect(Rect inner) {
            if (inner == null || inner.isEmpty()) {
                return true;
            }
            return inner.x() >= x
                    && inner.y() >= y
                    && inner.right() <= right()
                    && inner.bottom() <= bottom();
        }
    }

    public record LeftFooterButtons(Rect minigameToggleBtn, Rect classicUiBtn) {}

    public record RightFooterPager(
            Rect prevBtn, Rect pageLabelArea, Rect nextBtn, Rect primaryActionBtn) {}

    public record Layout(
            Rect panel,
            Rect leftPane,
            Rect leftHeader,
            Rect balancePill,
            Rect statusArea,
            Rect selectedPreviewCard,
            Rect leftFooter,
            Rect minigameToggleBtn,
            Rect classicUiBtn,
            Rect rightPane,
            Rect tabBar,
            Rect rightHeader,
            Rect noticeBar,
            Rect rightContentWell,
            Rect rightFooter,
            Rect prevBtn,
            Rect pageLabelArea,
            Rect nextBtn,
            Rect primaryActionBtn) {

        public LeftFooterButtons leftFooterButtons() {
            return new LeftFooterButtons(minigameToggleBtn, classicUiBtn);
        }

        public RightFooterPager rightFooterPager() {
            return new RightFooterPager(prevBtn, pageLabelArea, nextBtn, primaryActionBtn);
        }

        public Rect tabRect(int index) {
            int safeIdx = Math.max(0, Math.min(TAB_COUNT - 1, index));
            return splitRow(tabBar, TAB_COUNT, 2).get(safeIdx);
        }

        public List<Rect> tabRects() {
            return splitRow(tabBar, TAB_COUNT, 2);
        }

        public List<Rect> dexFilterPills() {
            return FishingLayoutMath.dexFilterPills(this);
        }

        public List<Rect> dexSlotGrid() {
            return FishingLayoutMath.dexSlotGrid(this);
        }

        public List<Rect> marketSlotGrid() {
            return FishingLayoutMath.marketSlotGrid(this);
        }

        public Rect dexMilestoneStrip() {
            return FishingLayoutMath.dexMilestoneStrip(this);
        }

        public List<Rect> shopCards() {
            return FishingLayoutMath.shopCards(this);
        }

        public List<Rect> listRows() {
            return FishingLayoutMath.listRows(this, DEFAULT_LIST_ROWS);
        }

        public List<Rect> listRows(int count) {
            return FishingLayoutMath.listRows(this, count);
        }

        public Rect tourneyHeader() {
            return FishingLayoutMath.tourneyHeader(this);
        }

        public List<Rect> tourneyTopRows() {
            return FishingLayoutMath.tourneyTopRows(this, TOURNEY_TOP_COUNT);
        }

        public List<Rect> tourneyTopRows(int count) {
            return FishingLayoutMath.tourneyTopRows(this, count);
        }
    }

    public static Layout compute(int screenW, int screenH) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(180, screenH);
        int outerPadX = sw >= 560 ? 16 : (sw >= 460 ? 8 : 4);
        int outerPadY = sh >= 320 ? 12 : (sh >= 250 ? 6 : 4);
        int tabH = sh >= 280 ? TAB_STRIP_HEIGHT : (sh >= 240 ? 16 : 14);
        int sectionGap = sh >= 240 ? SECTION_GAP : 2;

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(220, sw - outerPadX * 2));
        int availPanelH = Math.max(150, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_HEIGHT, availPanelH);
        int panelX = (sw - panelW) / 2;
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }

        Rect panel = new Rect(panelX, panelY, panelW, panelH);
        int leftW =
                panelW >= MAX_PANEL_WIDTH
                        ? LEFT_WIDTH_DEFAULT
                        : Math.min(
                                LEFT_WIDTH_DEFAULT,
                                Math.max(96, panelW * LEFT_WIDTH_DEFAULT / MAX_PANEL_WIDTH));
        int rightW = Math.max(120, panelW - leftW - PANEL_GAP);

        Rect leftPane = new Rect(panelX, panelY, leftW, panelH);
        Rect rightPane = new Rect(panelX + leftW + PANEL_GAP, panelY, rightW, panelH);
        Rect tabBar =
                new Rect(
                        rightPane.x() + 4,
                        rightPane.y() - tabH,
                        Math.max(120, rightPane.width() - 8),
                        tabH);

        // Left dock internal stack: header + balance pill + status area + preview card + footer buttons
        int lx = leftPane.x() + INNER_PAD;
        int lyTop = leftPane.y() + INNER_PAD;
        int lw = Math.max(48, leftPane.width() - INNER_PAD * 2);
        int lInnerH = Math.max(80, leftPane.height() - INNER_PAD * 2);
        int lBottom = lyTop + lInnerH;

        int leftHeaderH = sh >= 260 ? 16 : 14;
        int balancePillH = sh >= 260 ? 15 : 13;
        int leftFooterH = sh >= 260 ? 18 : 15;
        int flexLeftH =
                Math.max(40, lInnerH - leftHeaderH - balancePillH - leftFooterH - sectionGap * 4);
        int statusH = clamp((int) Math.round(flexLeftH * 0.34), 36, 60);
        int previewH = Math.max(30, flexLeftH - statusH);

        int ly = lyTop;
        Rect leftHeader = new Rect(lx, ly, lw, leftHeaderH);
        ly += leftHeaderH + sectionGap;
        Rect balancePill = new Rect(lx, ly, lw, balancePillH);
        ly += balancePillH + sectionGap;
        Rect statusArea = new Rect(lx, ly, lw, statusH);
        ly += statusH + sectionGap;
        Rect selectedPreviewCard = new Rect(lx, ly, lw, previewH);

        int leftFooterY = Math.max(selectedPreviewCard.bottom() + sectionGap, lBottom - leftFooterH);
        Rect leftFooter = new Rect(lx, leftFooterY, lw, Math.max(12, lBottom - leftFooterY));
        int footerGap = 3;
        int minigameW = Math.max(24, ((lw - footerGap) * 58) / 100);
        Rect minigameToggleBtn =
                new Rect(leftFooter.x(), leftFooter.y(), minigameW, leftFooter.height());
        Rect classicUiBtn =
                new Rect(
                        minigameToggleBtn.right() + footerGap,
                        leftFooter.y(),
                        Math.max(20, leftFooter.right() - (minigameToggleBtn.right() + footerGap)),
                        leftFooter.height());

        // Right stone panel internal stack: header + notice bar + content well + footer pager
        int rx = rightPane.x() + INNER_PAD;
        int ryTop = rightPane.y() + INNER_PAD;
        int rw = Math.max(80, rightPane.width() - INNER_PAD * 2);
        int rInnerH = Math.max(80, rightPane.height() - INNER_PAD * 2);
        int rBottom = ryTop + rInnerH;

        int rightHeaderH = sh >= 260 ? 15 : 13;
        int noticeBarH = sh >= 260 ? 12 : 11;
        int rightFooterH = sh >= 260 ? 16 : 14;
        int wellH = Math.max(60, rInnerH - rightHeaderH - noticeBarH - rightFooterH - sectionGap * 3);

        int ry = ryTop;
        Rect rightHeader = new Rect(rx, ry, rw, rightHeaderH);
        ry += rightHeaderH + sectionGap;
        Rect noticeBar = new Rect(rx, ry, rw, noticeBarH);
        ry += noticeBarH + sectionGap;
        Rect rightContentWell = new Rect(rx, ry, rw, wellH);

        int rightFooterY = Math.max(rightContentWell.bottom() + sectionGap, rBottom - rightFooterH);
        Rect rightFooter = new Rect(rx, rightFooterY, rw, Math.max(12, rBottom - rightFooterY));

        int navBtnW = clamp(rw / 7, 30, 44);
        int pageLabelW = clamp(rw / 9, 22, 34);
        int pagerGap = 2;
        Rect prevBtn = new Rect(rightFooter.x(), rightFooter.y(), navBtnW, rightFooter.height());
        Rect pageLabelArea =
                new Rect(
                        prevBtn.right() + pagerGap,
                        rightFooter.y(),
                        pageLabelW,
                        rightFooter.height());
        Rect nextBtn =
                new Rect(
                        pageLabelArea.right() + pagerGap,
                        rightFooter.y(),
                        navBtnW,
                        rightFooter.height());
        int primaryX = nextBtn.right() + 6;
        int availPrimaryW = Math.max(16, rightFooter.right() - primaryX);
        int primaryW = Math.min(136, availPrimaryW);
        int primaryBtnX = Math.max(primaryX, rightFooter.right() - primaryW);
        Rect primaryActionBtn =
                new Rect(
                        primaryBtnX,
                        rightFooter.y(),
                        Math.max(1, rightFooter.right() - primaryBtnX),
                        rightFooter.height());

        return new Layout(
                panel,
                leftPane,
                leftHeader,
                balancePill,
                statusArea,
                selectedPreviewCard,
                leftFooter,
                minigameToggleBtn,
                classicUiBtn,
                rightPane,
                tabBar,
                rightHeader,
                noticeBar,
                rightContentWell,
                rightFooter,
                prevBtn,
                pageLabelArea,
                nextBtn,
                primaryActionBtn);
    }

    public static List<Rect> dexFilterPills(Layout layout) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        int innerW = Math.max(60, cw.width() - pad * 2);
        int pillH = cw.height() >= 165 ? 14 : 12;
        Rect row = new Rect(cw.x() + pad, cw.y() + pad, innerW, pillH);
        return splitRow(row, FILTER_PILL_COUNT, 2);
    }

    public static Rect dexMilestoneStrip(Layout layout) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        int innerW = Math.max(60, cw.width() - pad * 2);
        int stripH = cw.height() >= 165 ? 16 : 13;
        int y = Math.max(cw.y() + pad, cw.bottom() - pad - stripH);
        return new Rect(cw.x() + pad, y, innerW, stripH);
    }

    public static List<Rect> dexSlotGrid(Layout layout) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        List<Rect> pills = dexFilterPills(layout);
        Rect strip = dexMilestoneStrip(layout);
        int vGap = cw.height() >= 165 ? 3 : 2;
        int top = pills.get(0).bottom() + vGap;
        int bottom = Math.max(top + 20, strip.y() - vGap);
        Rect region = new Rect(cw.x() + pad, top, Math.max(60, cw.width() - pad * 2), bottom - top);
        return computeGrid(region, DEX_COLS, DEX_ROWS, 3, 2);
    }

    public static List<Rect> marketSlotGrid(Layout layout) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        Rect region =
                new Rect(
                        cw.x() + pad,
                        cw.y() + pad,
                        Math.max(60, cw.width() - pad * 2),
                        Math.max(40, cw.height() - pad * 2));
        return computeGrid(region, DEX_COLS, DEX_ROWS, 3, 3);
    }

    public static Rect slotIconRect(Rect slotTile) {
        if (slotTile == null || slotTile.isEmpty()) {
            return new Rect(0, 0, 0, 0);
        }
        int iconW = Math.min(18, slotTile.width());
        int iconH = Math.min(18, slotTile.height());
        int ix = slotTile.x() + (slotTile.width() - iconW) / 2;
        int iy = slotTile.height() >= 26 ? slotTile.y() + 2 : slotTile.y() + (slotTile.height() - iconH) / 2;
        return new Rect(ix, iy, iconW, iconH);
    }

    public static List<Rect> shopCards(Layout layout) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        Rect region =
                new Rect(
                        cw.x() + pad,
                        cw.y() + pad,
                        Math.max(60, cw.width() - pad * 2),
                        Math.max(40, cw.height() - pad * 2));
        return computeGrid(region, SHOP_COLS, SHOP_ROWS, 4, 4);
    }

    public static List<Rect> listRows(Layout layout, int count) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        Rect region =
                new Rect(
                        cw.x() + pad,
                        cw.y() + pad,
                        Math.max(60, cw.width() - pad * 2),
                        Math.max(20, cw.height() - pad * 2));
        return computeRows(region, count, count >= 7 ? 2 : 3);
    }

    public static Rect tourneyHeader(Layout layout) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        int innerW = Math.max(60, cw.width() - pad * 2);
        int innerH = Math.max(40, cw.height() - pad * 2);
        int headerH = clamp((int) Math.round(innerH * 0.36), 42, 68);
        return new Rect(cw.x() + pad, cw.y() + pad, innerW, headerH);
    }

    public static List<Rect> tourneyTopRows(Layout layout, int count) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        Rect header = tourneyHeader(layout);
        int gap = cw.height() >= 165 ? 4 : 3;
        int top = header.bottom() + gap;
        int availH = Math.max(20, cw.bottom() - pad - top);
        Rect region = new Rect(cw.x() + pad, top, Math.max(60, cw.width() - pad * 2), availH);
        return computeRows(region, count, 2);
    }

    public static String tabId(int index) {
        return TAB_IDS[clamp(index, 0, TAB_COUNT - 1)];
    }

    public static String tabLabel(int index) {
        return TAB_LABELS[clamp(index, 0, TAB_COUNT - 1)];
    }

    public static String filterId(int index) {
        return FILTER_IDS[clamp(index, 0, FILTER_PILL_COUNT - 1)];
    }

    public static String filterLabel(int index) {
        return FILTER_LABELS[clamp(index, 0, FILTER_PILL_COUNT - 1)];
    }

    /** WCAG-compliant rarity badge color on dark pill surfaces ({@link McUiPalette#MICRO_TAG_BG}). */
    public static int rarityColorOnDark(String rarity) {
        if (rarity == null || rarity.isBlank()) {
            return McUiPalette.DARK_TEXT_PRIMARY;
        }
        return switch (rarity.trim().toUpperCase(Locale.ROOT)) {
            case FishingSnapshot.FILTER_UNCOMMON -> McUiPalette.DARK_GREEN;
            case FishingSnapshot.FILTER_RARE -> McUiPalette.DARK_AQUA;
            case FishingSnapshot.FILTER_EPIC -> 0xFFFF88FF;
            case FishingSnapshot.FILTER_LEGENDARY -> McUiPalette.DARK_GOLD;
            default -> McUiPalette.DARK_TEXT_PRIMARY;
        };
    }

    /**
     * WCAG AA (>= 4.5:1) rarity ink color on light stone surfaces including {@link
     * McUiPalette#SLOT_TILE_BG} and {@link McUiPalette#PANEL_BG}.
     */
    public static int rarityColorOnLight(String rarity) {
        if (rarity == null || rarity.isBlank()) {
            return McUiPalette.INK_PRIMARY;
        }
        return switch (rarity.trim().toUpperCase(Locale.ROOT)) {
            case FishingSnapshot.FILTER_UNCOMMON -> 0xFF0E4423;
            case FishingSnapshot.FILTER_RARE -> McUiPalette.INK_BLUE;
            case FishingSnapshot.FILTER_EPIC -> 0xFF56188A;
            case FishingSnapshot.FILTER_LEGENDARY -> 0xFF632E00;
            default -> McUiPalette.INK_PRIMARY;
        };
    }

    /** WCAG AA (>= 4.5:1) notice text color on light stone {@link McUiPalette#PANEL_BG}. */
    public static int noticeColorOnLight(String tone) {
        return switch (FishingSnapshot.normalizeNoticeTone(tone)) {
            case FishingSnapshot.TONE_OK -> McUiPalette.INK_GREEN;
            case FishingSnapshot.TONE_WARN -> McUiPalette.INK_AMBER;
            case FishingSnapshot.TONE_DANGER -> McUiPalette.INK_RED;
            default -> McUiPalette.INK_PRIMARY;
        };
    }

    private static int wellPad(Rect cw) {
        return cw.height() >= 150 ? WELL_PAD : 3;
    }

    private static List<Rect> splitRow(Rect row, int count, int gap) {
        int safeCount = Math.max(1, count);
        int totalGap = gap * (safeCount - 1);
        int itemW = Math.max(12, (row.width() - totalGap) / safeCount);
        List<Rect> out = new ArrayList<>(safeCount);
        int x = row.x();
        for (int i = 0; i < safeCount; i++) {
            int w = i == safeCount - 1 ? Math.max(12, row.right() - x) : itemW;
            out.add(new Rect(x, row.y(), w, row.height()));
            x += w + gap;
        }
        return List.copyOf(out);
    }

    private static List<Rect> computeGrid(Rect region, int cols, int rows, int gapX, int gapY) {
        int safeCols = Math.max(1, cols);
        int safeRows = Math.max(1, rows);
        int totalGapX = gapX * (safeCols - 1);
        int totalGapY = gapY * (safeRows - 1);
        int cellW = Math.max(1, (region.width() - totalGapX) / safeCols);
        int cellH = Math.max(1, (region.height() - totalGapY) / safeRows);
        int usedW = cellW * safeCols + totalGapX;
        int usedH = cellH * safeRows + totalGapY;
        int startX = region.x() + Math.max(0, (region.width() - usedW) / 2);
        int startY = region.y() + Math.max(0, (region.height() - usedH) / 2);
        List<Rect> out = new ArrayList<>(safeCols * safeRows);
        for (int r = 0; r < safeRows; r++) {
            for (int c = 0; c < safeCols; c++) {
                int x = startX + c * (cellW + gapX);
                int y = startY + r * (cellH + gapY);
                out.add(new Rect(x, y, cellW, cellH));
            }
        }
        return List.copyOf(out);
    }

    private static List<Rect> computeRows(Rect region, int count, int gap) {
        int safeCount = Math.max(1, count);
        int totalGap = gap * (safeCount - 1);
        int rowH = Math.max(12, (region.height() - totalGap) / safeCount);
        List<Rect> out = new ArrayList<>(safeCount);
        for (int i = 0; i < safeCount; i++) {
            int y = region.y() + i * (rowH + gap);
            if (y + rowH > region.bottom()) {
                break;
            }
            out.add(new Rect(region.x(), y, region.width(), rowH));
        }
        return List.copyOf(out);
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
