package dev.fugu.companion.client.shop;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure layout geometry for the Plan C compact 2-container {@code TraderShopScreen} (slim 3D
 * trader dock + {@code /menu}-faithful chest tray with top-attached Creative tabs and dense 5x4
 * slot grid), plus compact price formatting.
 */
public final class ShopLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int PANEL_GAP = 4;
    public static final int INNER_PAD = 6;
    public static final int SECTION_GAP = 3;
    public static final int GRID_GAP = 3;
    public static final int WELL_PAD = 4;
    public static final int DEFAULT_SLOT_CELL_HEIGHT = 40;
    public static final int DEFAULT_ITEM_CELL_HEIGHT = DEFAULT_SLOT_CELL_HEIGHT;
    public static final int DEFAULT_HUB_CELL_HEIGHT = 56;

    private ShopLayoutMath() {}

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
            Rect previewHeader,
            Rect modelPreview,
            Rect moodArea,
            Rect speechBox,
            Rect quickChips,
            Rect inputBox,
            Rect sendButton,
            Rect dockHint,
            Rect rightPane,
            Rect tabBar,
            Rect rightHeader,
            Rect searchRow,
            Rect itemGrid,
            Rect footer,
            int columns,
            int hubColumns,
            int rows,
            int itemsPerPage) {

        public Rect gridCell(int indexInPage, int cellHeight) {
            int wellInnerX = itemGrid.x() + WELL_PAD;
            int wellInnerY = itemGrid.y() + WELL_PAD;
            int wellInnerW = Math.max(16, itemGrid.width() - WELL_PAD * 2);
            int cols = Math.max(1, columns);
            int ch = Math.max(20, cellHeight);
            int row = indexInPage / cols;
            int col = indexInPage % cols;
            int totalGapW = GRID_GAP * Math.max(0, cols - 1);
            int cellW = Math.max(16, (wellInnerW - totalGapW) / cols);
            int extraX = Math.max(0, (wellInnerW - (cellW * cols + totalGapW)) / 2);
            int cx = wellInnerX + extraX + col * (cellW + GRID_GAP);
            int cy = wellInnerY + row * (ch + GRID_GAP);
            return new Rect(cx, cy, cellW, ch);
        }

        public List<Rect> gridCells(int count, int cellHeight) {
            int safeCount = Math.max(0, count);
            int maxBottom = itemGrid.bottom() - WELL_PAD;
            List<Rect> out = new ArrayList<>(safeCount);
            for (int i = 0; i < safeCount; i++) {
                Rect r = gridCell(i, cellHeight);
                if (r.bottom() <= maxBottom) {
                    out.add(r);
                }
            }
            return List.copyOf(out);
        }

        public Rect hubCell(int index) {
            int wellInnerX = itemGrid.x() + WELL_PAD;
            int wellInnerY = itemGrid.y() + WELL_PAD;
            int wellInnerW = Math.max(16, itemGrid.width() - WELL_PAD * 2);
            int wellInnerH = Math.max(16, itemGrid.height() - WELL_PAD * 2);
            int cols = Math.max(1, hubColumns);
            int rowCount = Math.max(1, (9 + cols - 1) / cols);
            int totalGapH = GRID_GAP * Math.max(0, rowCount - 1);
            int ch = Math.max(24, Math.min(DEFAULT_HUB_CELL_HEIGHT, (wellInnerH - totalGapH) / rowCount));
            int row = index / cols;
            int col = index % cols;
            int totalGapW = GRID_GAP * Math.max(0, cols - 1);
            int cellW = Math.max(24, (wellInnerW - totalGapW) / cols);
            int extraX = Math.max(0, (wellInnerW - (cellW * cols + totalGapW)) / 2);
            int cx = wellInnerX + extraX + col * (cellW + GRID_GAP);
            int cy = wellInnerY + row * (ch + GRID_GAP);
            return new Rect(cx, cy, cellW, ch);
        }

        public List<Rect> hubCells(int count) {
            int safeCount = Math.max(0, count);
            int maxBottom = itemGrid.bottom() - WELL_PAD;
            List<Rect> out = new ArrayList<>(safeCount);
            for (int i = 0; i < safeCount; i++) {
                Rect r = hubCell(i);
                if (r.bottom() <= maxBottom) {
                    out.add(r);
                }
            }
            return List.copyOf(out);
        }
    }

    public static Layout compute(int screenW, int screenH) {
        int sw = Math.max(120, screenW);
        int sh = Math.max(100, screenH);
        int outerPadX = sw >= 600 ? 16 : 6;
        int outerPadY = sh >= 360 ? 14 : 6;
        int tabH = sh >= 280 ? TAB_STRIP_HEIGHT : 15;

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(100, sw - outerPadX * 2));
        int availPanelH = Math.max(88, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_HEIGHT, availPanelH);
        int panelX = (sw - panelW) / 2;
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int dockW = clamp((int) Math.round(panelW * 0.325), 112, 144);
        if (dockW > panelW - PANEL_GAP - 60) {
            dockW = Math.max(40, (panelW - PANEL_GAP) / 3);
        }
        int trayW = Math.max(40, panelW - dockW - PANEL_GAP);
        Rect leftPane = new Rect(panelX, panelY, dockW, panelH);
        Rect rightPane = new Rect(panelX + dockW + PANEL_GAP, panelY, trayW, panelH);
        Rect tabBar = new Rect(
                rightPane.x() + INNER_PAD,
                rightPane.y() - tabH,
                Math.max(20, rightPane.width() - INNER_PAD * 2),
                tabH);

        // Left slim dock vertical stack (inset by INNER_PAD = 6)
        int lx = leftPane.x() + INNER_PAD;
        int lyTop = leftPane.y() + INNER_PAD;
        int lw = Math.max(20, leftPane.width() - INNER_PAD * 2);
        int lInnerH = Math.max(40, leftPane.height() - INNER_PAD * 2);
        int lBottom = lyTop + lInnerH;

        int previewHeaderH = sh >= 280 ? 16 : 14;
        int moodAreaH = sh >= 280 ? 16 : 13;
        int quickChipsH = sh >= 280 ? 15 : 13;
        int inputRowH = sh >= 280 ? 15 : 14;
        int dockHintH = sh >= 300 ? 9 : 0;
        int leftGaps = dockHintH > 0 ? SECTION_GAP * 6 : SECTION_GAP * 5;
        int fixedLeftH = previewHeaderH + moodAreaH + quickChipsH + inputRowH + dockHintH + leftGaps;
        int flexLeftH = Math.max(24, lInnerH - fixedLeftH);
        int speechH = flexLeftH >= 58
                ? clamp((int) Math.round(flexLeftH * 0.34), 26, Math.min(42, flexLeftH - 32))
                : Math.max(12, Math.min(42, (int) Math.round(flexLeftH * 0.34)));
        int modelH = Math.max(12, flexLeftH - speechH);

        int ly = lyTop;
        Rect previewHeader = new Rect(lx, ly, lw, previewHeaderH);
        ly += previewHeaderH + SECTION_GAP;
        Rect modelPreview = new Rect(lx, ly, lw, modelH);
        ly += modelH + SECTION_GAP;
        Rect moodArea = new Rect(lx, ly, lw, moodAreaH);
        ly += moodAreaH + SECTION_GAP;
        Rect speechBox = new Rect(lx, ly, lw, speechH);
        ly += speechH + SECTION_GAP;
        Rect quickChips = new Rect(lx, ly, lw, quickChipsH);
        ly += quickChipsH + SECTION_GAP;
        int inputTop = Math.min(ly, lBottom - inputRowH - (dockHintH > 0 ? dockHintH + SECTION_GAP : 0));
        int sendW = clamp(lw / 4, 26, 34);
        int inputW = Math.max(20, lw - sendW - SECTION_GAP);
        Rect inputBox = new Rect(lx, inputTop, inputW, inputRowH);
        Rect sendButton = new Rect(
                inputBox.right() + SECTION_GAP,
                inputTop,
                Math.max(1, lx + lw - (inputBox.right() + SECTION_GAP)),
                inputRowH);
        Rect dockHint = dockHintH > 0
                ? new Rect(lx, inputTop + inputRowH + SECTION_GAP, lw, Math.max(1, lBottom - (inputTop + inputRowH + SECTION_GAP)))
                : new Rect(lx, lBottom, lw, 0);

        // Right chest tray vertical stack (inset by INNER_PAD = 6)
        int rx = rightPane.x() + INNER_PAD;
        int ryTop = rightPane.y() + INNER_PAD;
        int rw = Math.max(20, rightPane.width() - INNER_PAD * 2);
        int rInnerH = Math.max(40, rightPane.height() - INNER_PAD * 2);
        int rBottom = ryTop + rInnerH;

        int rightHeaderH = sh >= 280 ? 15 : 14;
        int searchRowH = sh >= 280 ? 15 : 14;
        int footerH = sh >= 280 ? 15 : 14;
        int fixedRightH = rightHeaderH + searchRowH + footerH + SECTION_GAP * 3;
        int gridH = Math.max(24, rInnerH - fixedRightH);

        int ry = ryTop;
        Rect rightHeader = new Rect(rx, ry, rw, rightHeaderH);
        ry += rightHeaderH + SECTION_GAP;
        Rect searchRow = new Rect(rx, ry, rw, searchRowH);
        ry += searchRowH + SECTION_GAP;
        Rect itemGrid = new Rect(rx, ry, rw, gridH);
        ry += gridH + SECTION_GAP;
        int footerTop = Math.min(ry, rBottom - footerH);
        Rect footer = new Rect(rx, footerTop, rw, Math.max(1, rBottom - footerTop));

        int wellInnerW = Math.max(16, itemGrid.width() - WELL_PAD * 2);
        int wellInnerH = Math.max(16, itemGrid.height() - WELL_PAD * 2);
        int columns = responsiveColumns(wellInnerW);
        int hubColumns = wellInnerW >= 180 ? 3 : (wellInnerW >= 115 ? 2 : 1);
        int rows = Math.max(1, (wellInnerH + GRID_GAP) / (DEFAULT_SLOT_CELL_HEIGHT + GRID_GAP));
        int itemsPerPage = Math.max(1, columns * rows);

        return new Layout(
                panel,
                leftPane,
                previewHeader,
                modelPreview,
                moodArea,
                speechBox,
                quickChips,
                inputBox,
                sendButton,
                dockHint,
                rightPane,
                tabBar,
                rightHeader,
                searchRow,
                itemGrid,
                footer,
                columns,
                hubColumns,
                rows,
                itemsPerPage);
    }

    public record PaginationState(String label, boolean hasPrev, boolean hasNext, int clampedScrollIndex) {}

    public static PaginationState computePagination(
            int serverPage, int serverTotalPages, int localScrollIndex, int localItemCount, int perPage) {
        int safePerPage = Math.max(1, perPage);
        int safeServerTotal = Math.max(1, serverTotalPages);
        int safeServerPage = Math.max(0, Math.min(safeServerTotal - 1, serverPage));
        int safeItems = Math.max(0, localItemCount);
        int localTotalPages = Math.max(1, (safeItems + safePerPage - 1) / safePerPage);
        int localPage = Math.max(0, Math.min(localTotalPages - 1, Math.max(0, localScrollIndex) / safePerPage));
        int clampedScroll = localPage * safePerPage;
        boolean hasPrev = safeServerPage > 0 || localPage > 0;
        boolean hasNext = safeServerPage + 1 < safeServerTotal || (localPage + 1) < localTotalPages;
        String label;
        if (safeServerTotal <= 1) {
            label = (localPage + 1) + "/" + localTotalPages;
        } else if (localTotalPages <= 1) {
            label = (safeServerPage + 1) + "/" + safeServerTotal;
        } else {
            label = (safeServerPage + 1) + "." + (localPage + 1) + "/" + safeServerTotal;
        }
        return new PaginationState(label, hasPrev, hasNext, clampedScroll);
    }

    public static int responsiveColumns(int gridInnerWidth) {
        if (gridInnerWidth >= 235) {
            return 5;
        }
        if (gridInnerWidth >= 185) {
            return 4;
        }
        if (gridInnerWidth >= 135) {
            return 3;
        }
        if (gridInnerWidth >= 90) {
            return 2;
        }
        return 1;
    }

    /**
     * Formats a minor-unit price into a compact {@code /menu} slot tag (e.g. {@code ¥180},
     * {@code ¥1.4k}, {@code ¥24.3k}, {@code ¥250k}, {@code ¥2.5M}, or {@code 無料} when non-positive).
     */
    public static String formatCompactPrice(long minor, int scale) {
        if (minor <= 0L) {
            return "無料";
        }
        int safeScale = Math.max(0, Math.min(6, scale));
        double div = 1.0;
        for (int i = 0; i < safeScale; i++) {
            div *= 10.0;
        }
        double major = minor / div;
        if (major < 1000.0) {
            long whole = Math.max(1L, Math.round(major));
            if (whole < 1000L) {
                return "¥" + whole;
            }
        }
        if (major < 100_000.0) {
            long tenthsK = Math.round((major / 1000.0) * 10.0);
            if (tenthsK < 1000L) {
                return tenthsK % 10L == 0L
                        ? "¥" + (tenthsK / 10L) + "k"
                        : "¥" + (tenthsK / 10L) + "." + (tenthsK % 10L) + "k";
            }
        }
        if (major < 1_000_000.0) {
            long wholeK = Math.round(major / 1000.0);
            if (wholeK < 1000L) {
                return "¥" + wholeK + "k";
            }
        }
        long tenthsM = Math.round((major / 1_000_000.0) * 10.0);
        return tenthsM % 10L == 0L
                ? "¥" + (tenthsM / 10L) + "M"
                : "¥" + (tenthsM / 10L) + "." + (tenthsM % 10L) + "M";
    }

    /**
     * Formats a minor-unit sell price as a compact signed tag (e.g. {@code +¥300}, {@code +¥1.7k}).
     */
    public static String formatCompactSignedPrice(long minor, int scale) {
        if (minor <= 0L) {
            return "¥0";
        }
        return "+" + formatCompactPrice(minor, scale);
    }

    /** Formats basis points as an unsigned percentage string (e.g. {@code 0.5%}, {@code 1.25%}, {@code 2%}). */
    public static String formatBpsPercent(int bps) {
        int abs = Math.abs(bps);
        if (abs % 100 == 0) {
            return (abs / 100) + "%";
        }
        if (abs % 10 == 0) {
            return String.format(Locale.ROOT, "%.1f%%", abs / 100.0);
        }
        return String.format(Locale.ROOT, "%.2f%%", abs / 100.0);
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
