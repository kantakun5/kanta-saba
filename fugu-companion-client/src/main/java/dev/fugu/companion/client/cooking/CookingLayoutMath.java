package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.ui.McUiPalette;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java layout geometry for the Plan C {@code 442x256} two-container cooking screen:
 * a 148px slim left dock and a 290px right stone tray (4px gap) topped by a seamless
 * Creative-style strip of 6 tabs spanning the whole panel width. Tab widths are weighted
 * by estimated label text width (never an equal split) so the 5-character tabs keep their
 * full label at {@code 426x240} (P1-5). Narrow viewports (e.g. {@code 360x220}) shrink both
 * containers proportionally while keeping every element inside the panel and overlap-free.
 */
public final class CookingLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int LEFT_WIDTH_DEFAULT = 148;
    public static final int RIGHT_WIDTH_DEFAULT = 290;
    public static final int PANEL_GAP = 4;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int INNER_PAD = 6;
    public static final int SECTION_GAP = 3;
    public static final int WELL_PAD = 4;

    public static final int TAB_COUNT = 6;
    public static final int CATEGORY_PILL_COUNT = 6;
    public static final int GRID_COLS = 5;
    public static final int GRID_ROWS = 4;
    public static final int SLOTS_PER_PAGE = GRID_COLS * GRID_ROWS;

    private static final String[] TAB_IDS = {
        CookingSnapshot.TAB_CLASSIC,
        CookingSnapshot.TAB_AI,
        CookingSnapshot.TAB_CONSULT,
        CookingSnapshot.TAB_STUDIO,
        CookingSnapshot.TAB_SHOP,
        CookingSnapshot.TAB_SETTINGS
    };
    private static final String[] TAB_LABELS = {"定番図鑑", "AI創作", "シェフ相談", "見た目", "ショップ", "食卓・設定"};

    /**
     * Per-tab layout weights: estimated label text width (full-width char 9px, ASCII 6px)
     * plus 10px of side padding. For the current labels this is {@code [46, 40, 55, 37, 46, 55]},
     * so at {@code 426x240} (410px tab strip) the 5-char tabs get ~79px, {@code AI創作} ~57px,
     * the 4-char tabs ~66px and {@code 見た目} ~53px — every label fits without {@code ...} truncation.
     */
    private static final int[] TAB_WEIGHTS = tabWeightsFor(TAB_LABELS);

    private static final String[] CATEGORY_IDS = {
        "all", "japanese_seafood", "hearty_meat", "exploration_work", "sweets_drinks", "feast_platter"
    };
    private static final String[] CATEGORY_LABELS = {"すべて", "和食・海鮮", "麺・ガッツリ肉", "探索・作業飯", "スイーツ", "大皿"};

    /** Short classic-dex category pill labels, in {@link #CATEGORY_IDS} order. */
    public static final String[] PILL_LABELS = {"すべて", "和食", "肉・麺", "探索飯", "甘味", "大皿"};

    private CookingLayoutMath() {}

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

    /**
     * @param panel whole 2-container group footprint (excluding the tab strip above it)
     * @param leftHeader wood header sharing the top row with {@code menuBackBtn}
     * @param stageRect central 360° stall stage in the left dock
     * @param inspectorRect bottom lectern-parchment inspector in the left dock
     * @param rightFooter operation / chef-journal bar that also carries the pager buttons
     * @param noticeBar bottom-most notification strip in the right tray
     */
    public record Layout(
            Rect panel,
            Rect leftPane,
            Rect leftHeader,
            Rect menuBackBtn,
            Rect stageRect,
            Rect inspectorRect,
            Rect rightPane,
            Rect tabBar,
            Rect rightHeader,
            Rect filterPillRow,
            Rect rightContentWell,
            Rect rightFooter,
            Rect noticeBar,
            Rect prevBtn,
            Rect pageLabelArea,
            Rect nextBtn,
            Rect primaryActionBtn) {

        /** {@code ← メニュー} safe-return button (top-left of the dock, clear of all others). */
        public Rect backBtn() {
            return menuBackBtn;
        }

        /** Bottom operation / chef-journal bar (same rect as {@link #rightFooter()}). */
        public Rect bottomBar() {
            return rightFooter;
        }

        public Rect operationBar() {
            return rightFooter;
        }

        public Rect tabRect(int index) {
            int safeIdx = Math.max(0, Math.min(TAB_COUNT - 1, index));
            return splitRowWeighted(tabBar, 2, TAB_WEIGHTS).get(safeIdx);
        }

        public List<Rect> tabRects() {
            return splitRowWeighted(tabBar, 2, TAB_WEIGHTS);
        }

        public List<Rect> categoryPills() {
            return CookingLayoutMath.categoryPills(this);
        }

        public List<Rect> slotGrid() {
            return CookingLayoutMath.slotGrid(this);
        }

        public Rect slotRect(int index) {
            List<Rect> grid = slotGrid();
            int safeIdx = Math.max(0, Math.min(grid.size() - 1, index));
            return grid.get(safeIdx);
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
        // The tab strip spans the whole panel (not just the right tray): at 426x240 the
        // right tray alone is only ~267px wide, which cannot hold 6 untruncated labels
        // even when weighted. Spanning the panel gives ~410px at 426px and stays inside
        // the screen and clear of both panes (its bottom edge is the panel's top edge).
        Rect tabBar =
                new Rect(
                        panelX + 4,
                        panelY - tabH,
                        Math.max(120, panelW - 8),
                        tabH);

        // Left dock: top row (back button + wood header) -> 360-degree stage -> parchment inspector.
        int lx = leftPane.x() + INNER_PAD;
        int lyTop = leftPane.y() + INNER_PAD;
        int lw = Math.max(48, leftPane.width() - INNER_PAD * 2);
        int lInnerH = Math.max(80, leftPane.height() - INNER_PAD * 2);
        int lBottom = lyTop + lInnerH;

        int topRowH = sh >= 260 ? 16 : 14;
        int backBtnW = clamp(lw * 34 / 100, 40, 58);
        Rect menuBackBtn = new Rect(lx, lyTop, backBtnW, topRowH);
        int headerX = menuBackBtn.right() + 3;
        Rect leftHeader = new Rect(headerX, lyTop, Math.max(24, lx + lw - headerX), topRowH);

        int inspectorMinH = sh >= 260 ? 56 : 52;
        int stageMinH = 44;
        int availBelowTop = Math.max(stageMinH + inspectorMinH + sectionGap, lBottom - (lyTop + topRowH + sectionGap));
        // B-262: give the parchment inspector a larger share (0.52 vs 0.58) and a higher cap
        // (+34 vs +24) so the classic-detail lines (station/ingredients/sources/buff/balance)
        // fit at 442x256 (86px) and 360x226 (82px) instead of being pushed off the card.
        int stageH = clamp((int) Math.round(availBelowTop * 0.52), stageMinH, Math.max(stageMinH, availBelowTop - inspectorMinH - sectionGap));
        int stageY = lyTop + topRowH + sectionGap;
        Rect stageRect = new Rect(lx, stageY, lw, stageH);
        int inspectorY = stageRect.bottom() + sectionGap;
        int inspectorH = Math.max(20, Math.min(inspectorMinH + 34, lBottom - inspectorY));
        Rect inspectorRect = new Rect(lx, inspectorY, lw, inspectorH);

        // Right tray: wood header -> content well (pills + 5x4 grid) -> footer pager -> notice bar.
        int rx = rightPane.x() + INNER_PAD;
        int ryTop = rightPane.y() + INNER_PAD;
        int rw = Math.max(80, rightPane.width() - INNER_PAD * 2);
        int rInnerH = Math.max(80, rightPane.height() - INNER_PAD * 2);
        int rBottom = ryTop + rInnerH;

        int rightHeaderH = sh >= 260 ? 15 : 13;
        int rightFooterH = sh >= 260 ? 16 : 14;
        int noticeBarH = sh >= 260 ? 12 : 11;
        int wellH =
                Math.max(
                        56,
                        rInnerH - rightHeaderH - rightFooterH - noticeBarH - sectionGap * 3);

        int ry = ryTop;
        Rect rightHeader = new Rect(rx, ry, rw, rightHeaderH);
        ry += rightHeaderH + sectionGap;
        Rect rightContentWell = new Rect(rx, ry, rw, wellH);
        int rightFooterY = Math.max(rightContentWell.bottom() + sectionGap, rBottom - noticeBarH - sectionGap - rightFooterH);
        Rect rightFooter = new Rect(rx, rightFooterY, rw, rightFooterH);
        int noticeY = rightFooter.bottom() + sectionGap;
        Rect noticeBar = new Rect(rx, noticeY, rw, Math.max(10, Math.min(noticeBarH, rBottom - noticeY)));

        int navBtnW = clamp(rw / 7, 30, 44);
        int pageLabelW = clamp(rw / 9, 22, 34);
        int pagerGap = 2;
        Rect prevBtn = new Rect(rightFooter.x(), rightFooter.y(), navBtnW, rightFooter.height());
        Rect pageLabelArea =
                new Rect(prevBtn.right() + pagerGap, rightFooter.y(), pageLabelW, rightFooter.height());
        Rect nextBtn =
                new Rect(pageLabelArea.right() + pagerGap, rightFooter.y(), navBtnW, rightFooter.height());
        int primaryX = nextBtn.right() + 6;
        int primaryBtnX = Math.max(primaryX, rightFooter.right() - Math.min(136, Math.max(16, rightFooter.right() - primaryX)));
        Rect primaryActionBtn =
                new Rect(primaryBtnX, rightFooter.y(), Math.max(1, rightFooter.right() - primaryBtnX), rightFooter.height());

        Rect filterPillRow = pillRowOf(rightContentWell);

        return new Layout(
                panel,
                leftPane,
                leftHeader,
                menuBackBtn,
                stageRect,
                inspectorRect,
                rightPane,
                tabBar,
                rightHeader,
                filterPillRow,
                rightContentWell,
                rightFooter,
                noticeBar,
                prevBtn,
                pageLabelArea,
                nextBtn,
                primaryActionBtn);
    }

    public static List<Rect> categoryPills(Layout layout) {
        return splitRow(layout.filterPillRow(), CATEGORY_PILL_COUNT, 2);
    }

    public static List<Rect> slotGrid(Layout layout) {
        Rect cw = layout.rightContentWell();
        int pad = wellPad(cw);
        Rect pillRow = layout.filterPillRow();
        int vGap = cw.height() >= 165 ? 3 : 2;
        int top = pillRow.bottom() + vGap;
        int bottom = Math.max(top + 20, cw.bottom() - pad);
        Rect region = new Rect(cw.x() + pad, top, Math.max(60, cw.width() - pad * 2), bottom - top);
        return computeGrid(region, GRID_COLS, GRID_ROWS, 3, 2);
    }

    public static Rect slotIconRect(Rect slotTile) {
        if (slotTile == null || slotTile.isEmpty()) {
            return new Rect(0, 0, 0, 0);
        }
        int iconW = Math.min(18, slotTile.width());
        int iconH = Math.min(18, slotTile.height() - 8);
        if (iconH < 1) {
            iconH = Math.min(18, slotTile.height());
        }
        int ix = slotTile.x() + (slotTile.width() - iconW) / 2;
        int iy = slotTile.height() >= 26 ? slotTile.y() + 2 : slotTile.y() + Math.max(0, (slotTile.height() - iconH) / 2);
        return new Rect(ix, iy, iconW, iconH);
    }

    public static String tabId(int index) {
        return TAB_IDS[clamp(index, 0, TAB_COUNT - 1)];
    }

    public static String tabLabel(int index) {
        return TAB_LABELS[clamp(index, 0, TAB_COUNT - 1)];
    }

    public static String categoryId(int index) {
        return CATEGORY_IDS[clamp(index, 0, CATEGORY_PILL_COUNT - 1)];
    }

    public static String categoryLabel(int index) {
        return CATEGORY_LABELS[clamp(index, 0, CATEGORY_PILL_COUNT - 1)];
    }

    /** WCAG AA (>= 4.5:1) notice ink color on light stone {@link McUiPalette#PANEL_BG}. */
    public static int noticeColorOnLight(String tone) {
        return switch (CookingSnapshot.normalizeNoticeTone(tone)) {
            case CookingSnapshot.TONE_OK -> McUiPalette.INK_GREEN;
            case CookingSnapshot.TONE_WARN -> McUiPalette.INK_AMBER;
            case CookingSnapshot.TONE_DANGER -> McUiPalette.INK_RED;
            default -> McUiPalette.INK_PRIMARY;
        };
    }

    /** WCAG AA (>= 4.5:1) notice ink color on parchment {@link McUiPalette#PARCHMENT_BG}. */
    public static int noticeColorOnParchment(String tone) {
        return noticeColorOnLight(tone);
    }

    /** Short pill label for a classic-dex category id (server enum name or legacy id). */
    public static String categoryShortLabel(String categoryId) {
        return switch (normalizeCategoryId(categoryId)) {
            case "", "ALL" -> PILL_LABELS[0];
            case "JAPANESE_SEAFOOD" -> PILL_LABELS[1];
            case "NOODLES_MEAT", "HEARTY_MEAT" -> PILL_LABELS[2];
            case "EXPLORE_WORK", "EXPLORATION_WORK" -> PILL_LABELS[3];
            case "CAFE_SWEETS", "SWEETS_DRINKS" -> PILL_LABELS[4];
            case "FEAST_SPECIAL", "FEAST_PLATTER" -> PILL_LABELS[5];
            default -> "その他";
        };
    }

    /** Full Japanese label for a classic-dex category id (server enum name or legacy id). */
    public static String categoryFullLabel(String categoryId) {
        return switch (normalizeCategoryId(categoryId)) {
            case "", "ALL" -> "すべて";
            case "JAPANESE_SEAFOOD" -> "和食・海鮮";
            case "NOODLES_MEAT", "HEARTY_MEAT" -> "麺・ガッツリ肉";
            case "EXPLORE_WORK", "EXPLORATION_WORK" -> "探索・作業飯";
            case "CAFE_SWEETS", "SWEETS_DRINKS" -> "喫茶・スイーツ";
            case "FEAST_SPECIAL", "FEAST_PLATTER" -> "大皿・特別";
            default -> "その他";
        };
    }

    private static String normalizeCategoryId(String categoryId) {
        return categoryId == null ? "" : categoryId.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * WCAG AA (>= 4.5:1) synergy-star ink on light {@link McUiPalette#PANEL_BG} /
     * {@link McUiPalette#SLOT_TILE_BG} slot tiles. The 4-star dark amber replaces
     * {@link McUiPalette#TEXT_PRICE_GOLD}, which only reached 4.01:1 on the tile.
     */
    public static int synergyColorOnLight(int synergy) {
        if (synergy >= 5) {
            return McUiPalette.INK_DEEP_AMBER;
        }
        if (synergy >= 4) {
            return McUiPalette.INK_DARK_AMBER;
        }
        return McUiPalette.INK_PRIMARY;
    }

    /** Bright synergy-star color for dark micro-tag pills ({@link McUiPalette#MICRO_TAG_BG}). */
    public static int synergyColorOnDark(int synergy) {
        return synergy >= 4 ? McUiPalette.DARK_GOLD : McUiPalette.DARK_TEXT_PRIMARY;
    }

    public static String normalizeTone(String raw) {
        return CookingSnapshot.normalizeNoticeTone(raw);
    }

    public static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return CookingSnapshot.TAB_CLASSIC;
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        return CookingSnapshot.VALID_TABS.contains(low) ? low : CookingSnapshot.TAB_CLASSIC;
    }

    private static Rect pillRowOf(Rect cw) {
        int pad = wellPad(cw);
        int innerW = Math.max(60, cw.width() - pad * 2);
        int pillH = cw.height() >= 165 ? 14 : 12;
        return new Rect(cw.x() + pad, cw.y() + pad, innerW, pillH);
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

    /** Estimated rendered width of a tab label: full-width characters 9px, ASCII 6px. */
    private static int estimatedTextWidth(String label) {
        int width = 0;
        for (int i = 0; i < label.length(); ) {
            int cp = label.codePointAt(i);
            width += cp < 0x80 ? 6 : 9;
            i += Character.charCount(cp);
        }
        return width;
    }

    private static int[] tabWeightsFor(String[] labels) {
        int[] weights = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            // Text width plus a 10px minimum side padding budget per tab.
            weights[i] = estimatedTextWidth(labels[i]) + 10;
        }
        return weights;
    }

    /**
     * Splits {@code row} proportionally to {@code weights} (largest-remainder rounding, so the
     * widths plus gaps always sum exactly to the row width and no tab escapes the row).
     */
    private static List<Rect> splitRowWeighted(Rect row, int gap, int[] weights) {
        int count = Math.max(1, weights.length);
        int totalWeight = 0;
        for (int weight : weights) {
            totalWeight += Math.max(1, weight);
        }
        int avail = Math.max(1, row.width() - gap * (count - 1));
        int[] widths = new int[count];
        int[] remainders = new int[count];
        int used = 0;
        for (int i = 0; i < count; i++) {
            long numerator = (long) avail * Math.max(1, weights[i]);
            widths[i] = (int) (numerator / totalWeight);
            remainders[i] = (int) (numerator % totalWeight);
            used += widths[i];
        }
        boolean[] bumped = new boolean[count];
        for (int k = 0; k < avail - used; k++) {
            int best = -1;
            for (int i = 0; i < count; i++) {
                if (bumped[i]) {
                    continue;
                }
                if (best < 0
                        || remainders[i] > remainders[best]
                        || (remainders[i] == remainders[best] && weights[i] > weights[best])) {
                    best = i;
                }
            }
            if (best < 0) {
                break;
            }
            widths[best]++;
            bumped[best] = true;
        }
        // Pathological tiny rows only: never emit a zero-width tab while a wider tab can spare 1px.
        for (int i = 0; i < count; i++) {
            if (widths[i] > 0) {
                continue;
            }
            int donor = -1;
            for (int j = 0; j < count; j++) {
                if (widths[j] > 1 && (donor < 0 || widths[j] > widths[donor])) {
                    donor = j;
                }
            }
            if (donor < 0) {
                break;
            }
            widths[donor]--;
            widths[i] = 1;
        }
        List<Rect> out = new ArrayList<>(count);
        int x = row.x();
        for (int i = 0; i < count; i++) {
            out.add(new Rect(x, row.y(), widths[i], row.height()));
            x += widths[i] + gap;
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

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
