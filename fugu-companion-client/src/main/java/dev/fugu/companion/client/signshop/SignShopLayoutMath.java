package dev.fugu.companion.client.signshop;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java Plan C {@code 442x256} 2-container layout geometry and coin formatting for
 * {@code SignShopScreen} (Browse 5x4 dense shelf, My Shops Manage editor, and Quick Create mode).
 */
public final class SignShopLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int PANEL_GAP = 4;
    public static final int INNER_PAD = 6;
    public static final int LEFT_WIDTH_DEFAULT = 148;
    public static final int GRID_COLS = 5;
    public static final int GRID_ROWS = 4;
    public static final int PAGE_SIZE = GRID_COLS * GRID_ROWS; // 20

    private SignShopLayoutMath() {}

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

    public record Layout(
            Rect panel,
            Rect leftPane,
            Rect leftHeader,
            Rect inspectCard,
            Rect leftPrimaryBtn,
            Rect leftSecondaryBtn,
            Rect leftLocateBtn,
            Rect leftFooter,
            Rect rightPane,
            Rect tabBar,
            Rect rightHeader,
            Rect balancePill,
            Rect toolbarRow,
            Rect searchBox,
            Rect filterBtn,
            Rect sortBtn,
            Rect shelfWell,
            List<Rect> shelfSlots,
            Rect rightFooter,
            Rect prevPageBtn,
            Rect nextPageBtn,
            Rect classicBtn,
            Rect editorPreviewBox,
            Rect editorPriceBox,
            Rect editorDeltaRow,
            Rect editorPresetRow,
            Rect editorActionRow,
            Rect salesListWell) {

        public Rect tabRect(int index, int tabCount) {
            int count = Math.max(2, Math.min(3, tabCount));
            int safeIdx = Math.max(0, Math.min(count - 1, index));
            int gap = 2;
            int tabW = (tabBar.width() - gap * (count - 1)) / count;
            int tx = tabBar.x() + safeIdx * (tabW + gap);
            int w = safeIdx == count - 1 ? (tabBar.right() - tx) : tabW;
            return new Rect(tx, tabBar.y(), Math.max(40, w), tabBar.height());
        }

        public Rect myShopRow(int index, int visibleRows) {
            int rows = Math.max(1, visibleRows);
            int gap = 2;
            int innerH = Math.max(24, inspectCard.height() - 4);
            int rowH = Math.max(18, (innerH - gap * Math.max(0, rows - 1)) / rows);
            int y = inspectCard.y() + 2 + index * (rowH + gap);
            return new Rect(inspectCard.x() + 2, y, Math.max(24, inspectCard.width() - 4), rowH);
        }
    }

    public static Layout compute(int screenW, int screenH) {
        int sw = Math.max(280, screenW);
        int sh = Math.max(200, screenH);
        int outerPadX = sw >= 560 ? 16 : 6;
        int outerPadY = sh >= 320 ? 12 : 6;
        int tabH = sh >= 280 ? TAB_STRIP_HEIGHT : 15;

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(260, sw - outerPadX * 2));
        int availPanelH = Math.max(180, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_HEIGHT, availPanelH);
        int panelX = (sw - panelW) / 2;
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }

        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int leftW = Math.min(LEFT_WIDTH_DEFAULT, Math.max(116, (panelW - PANEL_GAP) * 34 / 100));
        int rightW = panelW - PANEL_GAP - leftW;

        Rect leftPane = new Rect(panelX, panelY, leftW, panelH);
        Rect rightPane = new Rect(leftPane.right() + PANEL_GAP, panelY, rightW, panelH);
        Rect tabBar = new Rect(rightPane.x() + 4, rightPane.y() - tabH, rightPane.width() - 8, tabH);

        // Left pane interior
        int lx = leftPane.x() + INNER_PAD;
        int lw = leftPane.width() - INNER_PAD * 2;
        Rect leftHeader = new Rect(lx, leftPane.y() + INNER_PAD, lw, 18);
        int footerH = 14;
        Rect leftFooter = new Rect(lx, leftPane.bottom() - INNER_PAD - footerH, lw, footerH);

        int btnH = 16;
        int btnGap = 3;
        Rect leftLocateBtn = new Rect(lx, leftFooter.y() - 3 - btnH, lw, btnH);
        int halfW = (lw - btnGap) / 2;
        Rect leftPrimaryBtn = new Rect(lx, leftLocateBtn.y() - btnGap - btnH, halfW, btnH);
        Rect leftSecondaryBtn =
                new Rect(leftPrimaryBtn.right() + btnGap, leftPrimaryBtn.y(), lw - halfW - btnGap, btnH);

        int inspectTop = leftHeader.bottom() + 4;
        int inspectH = Math.max(60, leftPrimaryBtn.y() - 4 - inspectTop);
        Rect inspectCard = new Rect(lx, inspectTop, lw, inspectH);

        // Right pane interior
        int rx = rightPane.x() + INNER_PAD;
        int rw = rightPane.width() - INNER_PAD * 2;
        Rect rightHeader = new Rect(rx, rightPane.y() + INNER_PAD, rw, 18);
        int balW = Math.min(104, Math.max(76, rw * 36 / 100));
        Rect balancePill = new Rect(rightHeader.right() - balW - 2, rightHeader.y() + 2, balW, 14);

        // Browse toolbar (search + filter + sort)
        int tbY = rightHeader.bottom() + 4;
        int tbH = 16;
        Rect toolbarRow = new Rect(rx, tbY, rw, tbH);
        int filterW = Math.min(62, Math.max(48, rw * 22 / 100));
        int sortW = Math.min(54, Math.max(44, rw * 19 / 100));
        int searchW = Math.max(60, rw - filterW - sortW - 6);
        Rect searchBox = new Rect(rx, tbY, searchW, tbH);
        Rect filterBtn = new Rect(searchBox.right() + 3, tbY, filterW, tbH);
        Rect sortBtn = new Rect(filterBtn.right() + 3, tbY, rw - searchW - filterW - 6, tbH);

        // Right footer (pagination + classic button)
        int rFooterH = 16;
        Rect rightFooter = new Rect(rx, rightPane.bottom() - INNER_PAD - rFooterH, rw, rFooterH);
        int navW = 22;
        int pageLabelW = Math.min(82, Math.max(48, rw - navW * 2 - 54));
        Rect prevPageBtn = new Rect(rx, rightFooter.y(), navW, rFooterH);
        Rect nextPageBtn = new Rect(prevPageBtn.right() + pageLabelW, rightFooter.y(), navW, rFooterH);
        int classicW = 48;
        Rect classicBtn = new Rect(rightFooter.right() - classicW, rightFooter.y(), classicW, rFooterH);

        // Dense 5x4 shelf well for BROWSE tab
        int shelfTop = toolbarRow.bottom() + 4;
        int shelfH = Math.max(88, rightFooter.y() - 4 - shelfTop);
        Rect shelfWell = new Rect(rx, shelfTop, rw, shelfH);
        List<Rect> shelfSlots = computeGridSlots(shelfWell, GRID_COLS, GRID_ROWS, 3, 3);

        // Manage / Quick Create editor geometry inside rightPane (below rightHeader, above rightFooter)
        int edTop = rightHeader.bottom() + 4;
        int edAvailH = Math.max(120, rightFooter.y() - 4 - edTop);
        Rect editorPreviewBox = new Rect(rx, edTop, rw, 44);
        Rect editorPriceBox = new Rect(rx, editorPreviewBox.bottom() + 4, rw, 22);
        Rect editorDeltaRow = new Rect(rx, editorPriceBox.bottom() + 3, rw, 16);
        Rect editorPresetRow = new Rect(rx, editorDeltaRow.bottom() + 3, rw, 16);
        Rect editorActionRow = new Rect(rx, editorPresetRow.bottom() + 4, rw, 18);
        int salesTop = editorActionRow.bottom() + 4;
        int salesH = Math.max(24, (edTop + edAvailH) - salesTop);
        Rect salesListWell = new Rect(rx, salesTop, rw, salesH);

        return new Layout(
                panel,
                leftPane,
                leftHeader,
                inspectCard,
                leftPrimaryBtn,
                leftSecondaryBtn,
                leftLocateBtn,
                leftFooter,
                rightPane,
                tabBar,
                rightHeader,
                balancePill,
                toolbarRow,
                searchBox,
                filterBtn,
                sortBtn,
                shelfWell,
                shelfSlots,
                rightFooter,
                prevPageBtn,
                nextPageBtn,
                classicBtn,
                editorPreviewBox,
                editorPriceBox,
                editorDeltaRow,
                editorPresetRow,
                editorActionRow,
                salesListWell);
    }

    private static List<Rect> computeGridSlots(
            Rect well, int cols, int rows, int pad, int gap) {
        int innerX = well.x() + pad;
        int innerY = well.y() + pad;
        int innerW = Math.max(cols * 20, well.width() - pad * 2);
        int innerH = Math.max(rows * 20, well.height() - pad * 2);
        int cellW = (innerW - gap * (cols - 1)) / cols;
        int cellH = (innerH - gap * (rows - 1)) / rows;
        int usedW = cellW * cols + gap * (cols - 1);
        int usedH = cellH * rows + gap * (rows - 1);
        int startX = innerX + Math.max(0, (innerW - usedW) / 2);
        int startY = innerY + Math.max(0, (innerH - usedH) / 2);

        List<Rect> out = new ArrayList<>(cols * rows);
        for (int r = 0; r < rows; r++) {
            int cy = startY + r * (cellH + gap);
            for (int c = 0; c < cols; c++) {
                int cx = startX + c * (cellW + gap);
                out.add(new Rect(cx, cy, cellW, cellH));
            }
        }
        return List.copyOf(out);
    }

    public static String formatCoins(long minor, int scale) {
        int safeScale = Math.max(0, Math.min(6, scale));
        BigDecimal bd = BigDecimal.valueOf(minor).movePointLeft(safeScale);
        if (bd.stripTrailingZeros().scale() <= 0) {
            return new DecimalFormat("#,##0").format(bd.setScale(0, RoundingMode.DOWN));
        }
        return new DecimalFormat("#,##0.##").format(bd.stripTrailingZeros());
    }

    public static String formatCompactPrice(long minor, int scale) {
        int safeScale = Math.max(0, Math.min(6, scale));
        double major = minor / Math.pow(10.0, safeScale);
        if (major >= 1_000_000.0) {
            return String.format(Locale.ROOT, "%.1fM", major / 1_000_000.0);
        }
        if (major >= 10_000.0) {
            return String.format(Locale.ROOT, "%.1fk", major / 1_000.0);
        }
        if (major >= 100.0) {
            return new DecimalFormat("#,##0").format(Math.round(major));
        }
        if (major >= 10.0 && Math.abs(major - Math.rint(major)) > 1e-6) {
            return String.format(Locale.ROOT, "%.1f", major);
        }
        return formatCoins(minor, safeScale);
    }

    public static String formatPlainInput(long minor, int scale) {
        int safeScale = Math.max(0, Math.min(6, scale));
        BigDecimal bd = BigDecimal.valueOf(Math.max(0L, minor)).movePointLeft(safeScale);
        if (bd.stripTrailingZeros().scale() <= 0) {
            return bd.setScale(0, RoundingMode.DOWN).toPlainString();
        }
        return bd.stripTrailingZeros().toPlainString();
    }

    public static long parseMajorToMinor(String text, int scale, long maxMinor) {
        if (text == null || text.isBlank()) {
            return -1L;
        }
        String cleaned = text.trim().replace(",", "").replace(" ", "");
        try {
            BigDecimal bd = new BigDecimal(cleaned);
            if (bd.signum() <= 0) {
                return -1L;
            }
            BigDecimal scaled = bd.movePointRight(Math.max(0, Math.min(6, scale)));
            if (scaled.stripTrailingZeros().scale() > 0) {
                return -1L;
            }
            long val = scaled.longValueExact();
            if (val <= 0L || (maxMinor > 0L && val > maxMinor)) {
                return -1L;
            }
            return val;
        } catch (RuntimeException ex) {
            return -1L;
        }
    }

    public static String filterLabel(String filterMode) {
        return switch (SignShopSnapshot.normalizeFilter(filterMode)) {
            case SignShopSnapshot.FILTER_SELL -> "販売のみ";
            case SignShopSnapshot.FILTER_BUY -> "買取のみ";
            case SignShopSnapshot.FILTER_IN_STOCK -> "在庫あり";
            default -> "すべて";
        };
    }

    public static String nextFilter(String filterMode) {
        return switch (SignShopSnapshot.normalizeFilter(filterMode)) {
            case SignShopSnapshot.FILTER_ALL -> SignShopSnapshot.FILTER_SELL;
            case SignShopSnapshot.FILTER_SELL -> SignShopSnapshot.FILTER_BUY;
            case SignShopSnapshot.FILTER_BUY -> SignShopSnapshot.FILTER_IN_STOCK;
            default -> SignShopSnapshot.FILTER_ALL;
        };
    }

    public static String sortLabel(String sortMode) {
        return switch (SignShopSnapshot.normalizeSort(sortMode)) {
            case SignShopSnapshot.SORT_PRICE_ASC -> "安い順";
            case SignShopSnapshot.SORT_PRICE_DESC -> "高い順";
            default -> "登録順";
        };
    }

    public static String nextSort(String sortMode) {
        return switch (SignShopSnapshot.normalizeSort(sortMode)) {
            case SignShopSnapshot.SORT_DEFAULT -> SignShopSnapshot.SORT_PRICE_ASC;
            case SignShopSnapshot.SORT_PRICE_ASC -> SignShopSnapshot.SORT_PRICE_DESC;
            default -> SignShopSnapshot.SORT_DEFAULT;
        };
    }
}
