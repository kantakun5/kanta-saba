package dev.fugu.companion.client.shop;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure layout geometry for the 2-pane {@code TraderShopScreen}, guaranteed zero overlap across
 * desktop and compact Minecraft GUI scales.
 */
public final class ShopLayoutMath {
    public static final int MAX_PANEL_WIDTH = 860;
    public static final int MAX_PANEL_HEIGHT = 480;
    public static final int PANEL_GAP = 8;
    public static final int INNER_PAD = 8;
    public static final int SECTION_GAP = 4;
    public static final int GRID_GAP = 4;
    public static final int DEFAULT_ITEM_CELL_HEIGHT = 46;
    public static final int DEFAULT_HUB_CELL_HEIGHT = 58;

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
            Rect speechBox,
            Rect quickChips,
            Rect inputBox,
            Rect sendButton,
            Rect rightPane,
            Rect rightHeader,
            Rect tabBar,
            Rect itemGrid,
            Rect footer,
            int columns,
            int hubColumns,
            int rows,
            int itemsPerPage) {

        public Rect gridCell(int indexInPage, int cellHeight) {
            int cols = Math.max(1, columns);
            int ch = Math.max(20, cellHeight);
            int row = indexInPage / cols;
            int col = indexInPage % cols;
            int totalGapW = GRID_GAP * Math.max(0, cols - 1);
            int cellW = Math.max(16, (itemGrid.width() - totalGapW) / cols);
            int cx = itemGrid.x() + col * (cellW + GRID_GAP);
            int cy = itemGrid.y() + row * (ch + GRID_GAP);
            return new Rect(cx, cy, cellW, ch);
        }

        public List<Rect> gridCells(int count, int cellHeight) {
            int safeCount = Math.max(0, count);
            List<Rect> out = new ArrayList<>(safeCount);
            for (int i = 0; i < safeCount; i++) {
                Rect r = gridCell(i, cellHeight);
                if (r.bottom() <= itemGrid.bottom()) {
                    out.add(r);
                }
            }
            return List.copyOf(out);
        }

        public Rect hubCell(int index) {
            int cols = Math.max(1, hubColumns);
            int rowCount = Math.max(1, (9 + cols - 1) / cols);
            int totalGapH = GRID_GAP * Math.max(0, rowCount - 1);
            int ch = Math.max(24, Math.min(DEFAULT_HUB_CELL_HEIGHT, (itemGrid.height() - totalGapH) / rowCount));
            int row = index / cols;
            int col = index % cols;
            int totalGapW = GRID_GAP * Math.max(0, cols - 1);
            int cellW = Math.max(24, (itemGrid.width() - totalGapW) / cols);
            int cx = itemGrid.x() + col * (cellW + GRID_GAP);
            int cy = itemGrid.y() + row * (ch + GRID_GAP);
            return new Rect(cx, cy, cellW, ch);
        }

        public List<Rect> hubCells(int count) {
            int safeCount = Math.max(0, count);
            List<Rect> out = new ArrayList<>(safeCount);
            for (int i = 0; i < safeCount; i++) {
                Rect r = hubCell(i);
                if (r.bottom() <= itemGrid.bottom()) {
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

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(100, sw - outerPadX * 2));
        int panelH = Math.min(MAX_PANEL_HEIGHT, Math.max(88, sh - outerPadY * 2));
        int panelX = (sw - panelW) / 2;
        int panelY = (sh - panelH) / 2;
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int innerX = panelX + INNER_PAD;
        int innerY = panelY + INNER_PAD;
        int innerW = Math.max(60, panelW - INNER_PAD * 2);
        int innerH = Math.max(60, panelH - INNER_PAD * 2);

        int leftW = clamp((int) Math.round(innerW * 0.35), 110, Math.min(290, innerW - 120));
        if (leftW >= innerW - PANEL_GAP) {
            leftW = Math.max(40, (innerW - PANEL_GAP) / 3);
        }
        int rightW = Math.max(40, innerW - leftW - PANEL_GAP);
        Rect leftPane = new Rect(innerX, innerY, leftW, innerH);
        Rect rightPane = new Rect(innerX + leftW + PANEL_GAP, innerY, rightW, innerH);

        // Left pane vertical stack: previewHeader -> modelPreview -> speechBox -> quickChips -> inputRow
        int previewHeaderH = sh >= 300 ? 24 : 18;
        int quickChipsH = sh >= 300 ? 18 : 14;
        int inputRowH = sh >= 300 ? 20 : 18;
        int fixedLeftH = previewHeaderH + quickChipsH + inputRowH + SECTION_GAP * 4;
        int flexLeftH = Math.max(16, innerH - fixedLeftH);
        int speechH = flexLeftH >= 72
                ? clamp((int) Math.round(flexLeftH * 0.36), 36, flexLeftH - 36)
                : Math.max(8, (int) Math.round(flexLeftH * 0.40));
        int modelH = Math.max(8, flexLeftH - speechH);

        int ly = innerY;
        Rect previewHeader = new Rect(leftPane.x(), ly, leftPane.width(), previewHeaderH);
        ly += previewHeaderH + SECTION_GAP;
        Rect modelPreview = new Rect(leftPane.x(), ly, leftPane.width(), modelH);
        ly += modelH + SECTION_GAP;
        Rect speechBox = new Rect(leftPane.x(), ly, leftPane.width(), speechH);
        ly += speechH + SECTION_GAP;
        Rect quickChips = new Rect(leftPane.x(), ly, leftPane.width(), quickChipsH);
        ly += quickChipsH + SECTION_GAP;
        int inputRowTop = Math.min(ly, leftPane.bottom() - inputRowH);
        int sendW = clamp(leftPane.width() / 4, 30, 48);
        int inputW = Math.max(20, leftPane.width() - sendW - SECTION_GAP);
        Rect inputBox = new Rect(leftPane.x(), inputRowTop, inputW, Math.max(1, leftPane.bottom() - inputRowTop));
        Rect sendButton =
                new Rect(
                        inputBox.right() + SECTION_GAP,
                        inputRowTop,
                        Math.max(1, leftPane.right() - (inputBox.right() + SECTION_GAP)),
                        inputBox.height());

        // Right pane vertical stack: rightHeader -> tabBar -> itemGrid -> footer
        int rightHeaderH = sh >= 300 ? 24 : 18;
        int tabBarH = sh >= 300 ? 22 : 18;
        int footerH = sh >= 300 ? 20 : 16;
        int fixedRightH = rightHeaderH + tabBarH + footerH + SECTION_GAP * 3;
        int gridH = Math.max(24, innerH - fixedRightH);

        int ry = innerY;
        Rect rightHeader = new Rect(rightPane.x(), ry, rightPane.width(), rightHeaderH);
        ry += rightHeaderH + SECTION_GAP;
        Rect tabBar = new Rect(rightPane.x(), ry, rightPane.width(), tabBarH);
        ry += tabBarH + SECTION_GAP;
        Rect itemGrid = new Rect(rightPane.x(), ry, rightPane.width(), gridH);
        ry += gridH + SECTION_GAP;
        int footerTop = Math.min(ry, rightPane.bottom() - footerH);
        Rect footer = new Rect(rightPane.x(), footerTop, rightPane.width(), Math.max(1, rightPane.bottom() - footerTop));

        int columns = responsiveColumns(itemGrid.width());
        int hubColumns = itemGrid.width() >= 230 ? 3 : itemGrid.width() >= 150 ? 2 : 1;
        int rows = Math.max(1, (itemGrid.height() + GRID_GAP) / (DEFAULT_ITEM_CELL_HEIGHT + GRID_GAP));
        int itemsPerPage = Math.max(1, columns * rows);

        return new Layout(
                panel,
                leftPane,
                previewHeader,
                modelPreview,
                speechBox,
                quickChips,
                inputBox,
                sendButton,
                rightPane,
                rightHeader,
                tabBar,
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
        int maxScroll = Math.max(0, safeItems - safePerPage);
        int clampedScroll = Math.max(0, Math.min(localScrollIndex, maxScroll));
        int localTotalPages = Math.max(1, (safeItems + safePerPage - 1) / safePerPage);
        int localPage = Math.min(localTotalPages - 1, (clampedScroll + safePerPage - 1) / safePerPage);
        boolean hasPrev = safeServerPage > 0 || clampedScroll > 0;
        boolean hasNext = safeServerPage + 1 < safeServerTotal || (clampedScroll + safePerPage) < safeItems;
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

    public static int responsiveColumns(int gridWidth) {
        if (gridWidth >= 480) {
            return 4;
        }
        if (gridWidth >= 320) {
            return 3;
        }
        if (gridWidth >= 190) {
            return 2;
        }
        return 1;
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
