package dev.fugu.companion.client.lounge;

import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java responsive layout geometry and 157-spot European Roulette felt hit-test + chip anchor
 * calculator for {@code FuguRouletteScreen}.
 */
public final class RouletteLayoutMath {
    public static final int PANEL_W = 540;
    public static final int PANEL_H = 312;
    public static final int CHIP_COUNT = 5;

    private RouletteLayoutMath() {}

    public record Point(int x, int y) {}

    public record RouletteLayout(
            Rect panel,
            Rect header,
            Rect closeButton,
            Rect settingsButton,
            Rect classicButton,
            Rect wheelArea,
            Rect historyBar,
            Rect boardArea,
            Rect zeroCell,
            Rect gridArea,
            int cellW,
            int cellH,
            Rect col3Rect,
            Rect col2Rect,
            Rect col1Rect,
            Rect doz1Rect,
            Rect doz2Rect,
            Rect doz3Rect,
            Rect lowRect,
            Rect evenRect,
            Rect redRect,
            Rect blackRect,
            Rect oddRect,
            Rect highRect,
            Rect seatStrip,
            Rect deckBar,
            Rect modeToggleRect,
            Rect practiceResetRect,
            List<Rect> chipButtons,
            Rect undoButton,
            Rect clearButton,
            Rect rebetButton,
            Rect doubleButton,
            Rect spinButton) {
        public RouletteLayout {
            chipButtons = chipButtons == null ? List.of() : List.copyOf(chipButtons);
        }
    }

    public static RouletteLayout computeLayout(int screenW, int screenH) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(150, screenH);
        int marginX = sw >= 540 ? 14 : (sw >= 400 ? 6 : 3);
        int marginY = sh >= 320 ? 12 : (sh >= 220 ? 6 : 3);
        int panelW = Math.min(PANEL_W, sw - marginX * 2);
        int panelH = Math.min(PANEL_H, sh - marginY * 2);
        int panelX = (sw - panelW) / 2;
        int panelY = (sh - panelH) / 2;
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int pad = panelW < 340 ? 4 : 6;
        int gap = panelW < 340 ? 3 : 4;
        int innerX = panelX + pad;
        int innerW = Math.max(180, panelW - pad * 2);
        int innerTop = panelY + pad;
        int innerBottom = panel.bottom() - pad;

        // Header
        int headerH = panelH >= 220 ? 18 : 14;
        Rect header = new Rect(innerX, innerTop, innerW, headerH);
        int btnGap = 3;
        int closeW = panelW < 340 ? 28 : 38;
        int classicW = panelW < 340 ? 38 : 48;
        int settingsW = panelW < 340 ? 34 : 44;
        Rect closeButton = new Rect(header.right() - closeW, header.y(), closeW, headerH);
        Rect classicButton =
                new Rect(closeButton.x() - btnGap - classicW, header.y(), classicW, headerH);
        Rect settingsButton =
                new Rect(classicButton.x() - btnGap - settingsW, header.y(), settingsW, headerH);

        // Bottom control deck
        int deckH = panelH >= 240 ? 24 : (panelH >= 200 ? 20 : 16);
        Rect deckBar = new Rect(innerX, innerBottom - deckH, innerW, deckH);

        int bodyTop = header.bottom() + gap;
        int bodyBottom = deckBar.y() - gap;
        int bodyH = Math.max(80, bodyBottom - bodyTop);

        // Two columns: Left ~31% (Wheel + History), Right ~67% (Board + Seats)
        int leftW = clamp((int) Math.round(innerW * 0.31), 76, 172);
        int rightX = innerX + leftW + gap;
        int rightW = Math.max(120, innerX + innerW - rightX);

        int historyH = panelH >= 240 ? 34 : (panelH >= 200 ? 28 : 22);
        int wheelH = Math.max(48, bodyH - historyH - gap);
        Rect wheelArea = new Rect(innerX, bodyTop, leftW, wheelH);
        Rect historyBar = new Rect(innerX, wheelArea.bottom() + gap, leftW, bodyH - wheelH - gap);

        int seatH = panelH >= 240 ? 24 : (panelH >= 200 ? 20 : 16);
        int boardH = Math.max(60, bodyH - seatH - gap);
        Rect boardArea = new Rect(rightX, bodyTop, rightW, boardH);
        Rect seatStrip = new Rect(rightX, boardArea.bottom() + gap, rightW, bodyH - boardH - gap);

        // Felt layout inside boardArea
        int bPad = boardArea.w() < 220 ? 3 : 5;
        int availW = Math.max(96, boardArea.w() - bPad * 2);
        int availH = Math.max(54, boardArea.h() - bPad * 2);
        int zeroW = clamp(availW / 12, 11, 24);
        int colW = clamp(availW / 10, 14, 28);
        int colGap = availW < 146 ? 1 : 2;
        int gridAvailW = Math.max(84, availW - zeroW - colW - colGap);
        int cellW = Math.max(7, gridAvailW / 12);
        if (zeroW + 12 * cellW + colGap + colW > availW) {
            cellW = Math.max(7, (availW - zeroW - colW - colGap) / 12);
        }
        if (zeroW + 12 * cellW + colGap + colW > availW) {
            int extra = (zeroW + 12 * cellW + colGap + colW) - availW;
            int takeCol = Math.min(extra, Math.max(0, colW - 10));
            colW -= takeCol;
            extra -= takeCol;
            int takeZero = Math.min(extra, Math.max(0, zeroW - 9));
            zeroW -= takeZero;
        }

        int dozH = clamp(availH / 6, 12, 22);
        int evenH = dozH;
        int evenGap = panelH >= 240 ? 3 : 2;
        int estEdge = edgeMargin(cellW, Math.max(12, cellW));
        int dozGap = Math.max(5, estEdge + 2);
        int maxCellH = Math.max(16, (availH - dozH - evenH - evenGap - dozGap) / 3);
        int aspectCap = Math.max(18, (int) Math.round(cellW * 1.45));
        int cellH = Math.max(12, Math.min(maxCellH, aspectCap));

        int edge = edgeMargin(cellW, cellH);
        dozGap = Math.max(dozGap, edge + 2);
        if (cellH * 3 + dozGap + dozH + evenGap + evenH > availH) {
            cellH = Math.max(11, (availH - dozGap - dozH - evenGap - evenH) / 3);
            edge = edgeMargin(cellW, cellH);
            dozGap = Math.max(edge + 2, 5);
        }

        int totalFeltW = zeroW + 12 * cellW + colGap + colW;
        int totalFeltH = 3 * cellH + dozGap + dozH + evenGap + evenH;
        int feltX = boardArea.x() + Math.max(bPad, (boardArea.w() - totalFeltW) / 2);
        int feltY = boardArea.y() + Math.max(bPad, (boardArea.h() - totalFeltH) / 2);

        int gx = feltX + zeroW;
        int gy = feltY;
        int gw = 12 * cellW;
        int gh = 3 * cellH;

        Rect zeroCell = new Rect(feltX, gy, zeroW, gh);
        Rect gridArea = new Rect(gx, gy, gw, gh);

        int colX = gridArea.right() + colGap;
        Rect col3Rect = new Rect(colX, gy, colW, cellH);
        Rect col2Rect = new Rect(colX, gy + cellH, colW, cellH);
        Rect col1Rect = new Rect(colX, gy + cellH * 2, colW, cellH);

        int dozY = gridArea.bottom() + dozGap;
        int dozW = 4 * cellW;
        Rect doz1Rect = new Rect(gx, dozY, dozW, dozH);
        Rect doz2Rect = new Rect(gx + dozW, dozY, dozW, dozH);
        Rect doz3Rect = new Rect(gx + dozW * 2, dozY, dozW, dozH);

        int evenY = dozY + dozH + evenGap;
        int evenW = 2 * cellW;
        Rect lowRect = new Rect(gx, evenY, evenW, evenH);
        Rect evenRect = new Rect(gx + evenW, evenY, evenW, evenH);
        Rect redRect = new Rect(gx + evenW * 2, evenY, evenW, evenH);
        Rect blackRect = new Rect(gx + evenW * 3, evenY, evenW, evenH);
        Rect oddRect = new Rect(gx + evenW * 4, evenY, evenW, evenH);
        Rect highRect = new Rect(gx + evenW * 5, evenY, evenW, evenH);

        // Deck bar buttons (12 non-overlapping items)
        int dPadX = 3;
        int dPadY = 2;
        int dGap = panelW < 340 ? 2 : 3;
        int btnH = Math.max(10, deckBar.h() - dPadY * 2);
        int btnY = deckBar.y() + dPadY;
        double[] weights = {2.2, 1.6, 1.3, 1.3, 1.3, 1.3, 1.3, 1.5, 1.5, 1.5, 1.5, 2.8};
        double totalWeight = 0.0;
        for (double w : weights) {
            totalWeight += w;
        }
        int deckAvailW = Math.max(100, deckBar.w() - dPadX * 2 - dGap * (weights.length - 1));
        List<Rect> deckRects = new ArrayList<>(weights.length);
        int curX = deckBar.x() + dPadX;
        for (int i = 0; i < weights.length; i++) {
            int w;
            if (i == weights.length - 1) {
                w = Math.max(16, deckBar.right() - dPadX - curX);
            } else {
                w = Math.max(10, (int) Math.floor(deckAvailW * (weights[i] / totalWeight)));
            }
            deckRects.add(new Rect(curX, btnY, w, btnH));
            curX += w + dGap;
        }

        Rect modeToggleRect = deckRects.get(0);
        Rect practiceResetRect = deckRects.get(1);
        List<Rect> chipButtons = deckRects.subList(2, 7);
        Rect undoButton = deckRects.get(7);
        Rect clearButton = deckRects.get(8);
        Rect rebetButton = deckRects.get(9);
        Rect doubleButton = deckRects.get(10);
        Rect spinButton = deckRects.get(11);

        return new RouletteLayout(
                panel,
                header,
                closeButton,
                settingsButton,
                classicButton,
                wheelArea,
                historyBar,
                boardArea,
                zeroCell,
                gridArea,
                cellW,
                cellH,
                col3Rect,
                col2Rect,
                col1Rect,
                doz1Rect,
                doz2Rect,
                doz3Rect,
                lowRect,
                evenRect,
                redRect,
                blackRect,
                oddRect,
                highRect,
                seatStrip,
                deckBar,
                modeToggleRect,
                practiceResetRect,
                chipButtons,
                undoButton,
                clearButton,
                rebetButton,
                doubleButton,
                spinButton);
    }

    public static int edgeMargin(RouletteLayout layout) {
        if (layout == null) {
            return 3;
        }
        return edgeMargin(layout.cellW(), layout.cellH());
    }

    private static int edgeMargin(int cellW, int cellH) {
        int minDim = Math.min(cellW, cellH);
        int minEdge = minDim < 10 ? 2 : 3;
        return Math.max(minEdge, minDim * 24 / 100);
    }

    /**
     * Geometrically hit-tests all 157 European Roulette spots on the mat (Zero, Straights, Splits,
     * Streets/Trios, Corners/First Four, Six-Lines, Columns, Dozens, and Even-money boxes).
     */
    public static String hitTestSpot(RouletteLayout layout, int mouseX, int mouseY) {
        if (layout == null || layout.gridArea().isEmpty()) {
            return null;
        }
        Rect grid = layout.gridArea();
        int gx = grid.x();
        int gy = grid.y();
        int cw = layout.cellW();
        int ch = layout.cellH();
        int edge = edgeMargin(cw, ch);
        int gridRight = gx + 12 * cw;
        int gridBottom = gy + 3 * ch;

        // 1. Seam between Zero cell and column 0 (Splits, Trios, First Four)
        if (Math.abs(mouseX - gx) <= edge && mouseY >= gy && mouseY <= gridBottom + edge) {
            if (Math.abs(mouseY - gridBottom) <= edge) {
                return "C_0_1_2_3";
            }
            if (Math.abs(mouseY - (gy + ch)) <= edge) {
                return "ST_0_2_3";
            }
            if (Math.abs(mouseY - (gy + 2 * ch)) <= edge) {
                return "ST_0_1_2";
            }
            if (mouseY < gy + ch) {
                return "H_0_3";
            }
            if (mouseY < gy + 2 * ch) {
                return "H_0_2";
            }
            return "H_0_1";
        }

        // 2. Bottom edge of row 2: Six-Lines at column intersections, Streets at column centers
        if (mouseX > gx + edge && mouseX < gridRight && Math.abs(mouseY - gridBottom) <= edge) {
            for (int c = 0; c < 11; c++) {
                int bx = gx + (c + 1) * cw;
                if (Math.abs(mouseX - bx) <= edge) {
                    int start = 3 * c + 1;
                    int end = 3 * c + 6;
                    return "L_" + start + "_" + end;
                }
            }
            int col = clamp((mouseX - gx) / cw, 0, 11);
            int n1 = 3 * col + 1;
            return "ST_" + n1 + "_" + (n1 + 1) + "_" + (n1 + 2);
        }

        // 3. Interior 12x3 grid: Corners, Horizontal/Vertical Splits, and Straights
        if (mouseX > gx + edge && mouseX < gridRight && mouseY >= gy && mouseY < gridBottom - edge) {
            int colBoundary = -1;
            for (int c = 0; c < 11; c++) {
                int bx = gx + (c + 1) * cw;
                if (Math.abs(mouseX - bx) <= edge) {
                    colBoundary = c;
                    break;
                }
            }
            int rowBoundary = -1;
            for (int r = 0; r < 2; r++) {
                int by = gy + (r + 1) * ch;
                if (Math.abs(mouseY - by) <= edge) {
                    rowBoundary = r;
                    break;
                }
            }

            if (colBoundary >= 0 && rowBoundary >= 0) {
                if (rowBoundary == 0) {
                    int b2 = 3 * colBoundary + 2;
                    int b3 = 3 * colBoundary + 3;
                    int b5 = 3 * colBoundary + 5;
                    int b6 = 3 * colBoundary + 6;
                    return "C_" + b2 + "_" + b3 + "_" + b5 + "_" + b6;
                }
                int a1 = 3 * colBoundary + 1;
                int a2 = 3 * colBoundary + 2;
                int a4 = 3 * colBoundary + 4;
                int a5 = 3 * colBoundary + 5;
                return "C_" + a1 + "_" + a2 + "_" + a4 + "_" + a5;
            }
            if (colBoundary >= 0) {
                int r = clamp((mouseY - gy) / ch, 0, 2);
                int a = 3 * colBoundary + (3 - r);
                return "H_" + a + "_" + (a + 3);
            }
            if (rowBoundary >= 0) {
                int c = clamp((mouseX - gx) / cw, 0, 11);
                int a = rowBoundary == 0 ? (3 * c + 2) : (3 * c + 1);
                return "H_" + a + "_" + (a + 1);
            }
            int c = clamp((mouseX - gx) / cw, 0, 11);
            int r = clamp((mouseY - gy) / ch, 0, 2);
            int n = 3 * c + (3 - r);
            return "S_" + n;
        }

        // 4. Zero cell
        if (layout.zeroCell().contains(mouseX, mouseY)) {
            return "S_0";
        }

        // 5. Outside bets
        if (layout.col3Rect().contains(mouseX, mouseY)) {
            return "COL_3";
        }
        if (layout.col2Rect().contains(mouseX, mouseY)) {
            return "COL_2";
        }
        if (layout.col1Rect().contains(mouseX, mouseY)) {
            return "COL_1";
        }
        if (layout.doz1Rect().contains(mouseX, mouseY)) {
            return "DOZ_1";
        }
        if (layout.doz2Rect().contains(mouseX, mouseY)) {
            return "DOZ_2";
        }
        if (layout.doz3Rect().contains(mouseX, mouseY)) {
            return "DOZ_3";
        }
        if (layout.lowRect().contains(mouseX, mouseY)) {
            return "LOW";
        }
        if (layout.evenRect().contains(mouseX, mouseY)) {
            return "EVEN";
        }
        if (layout.redRect().contains(mouseX, mouseY)) {
            return "RED";
        }
        if (layout.blackRect().contains(mouseX, mouseY)) {
            return "BLACK";
        }
        if (layout.oddRect().contains(mouseX, mouseY)) {
            return "ODD";
        }
        if (layout.highRect().contains(mouseX, mouseY)) {
            return "HIGH";
        }
        return null;
    }

    /**
     * Returns the exact pixel anchor on the felt for any of the 157 canonical spot IDs.
     */
    public static Point spotAnchor(RouletteLayout layout, String spotId) {
        if (layout == null || spotId == null || spotId.isBlank()) {
            return null;
        }
        String id = spotId.trim().toUpperCase(Locale.ROOT);
        RouletteSpotCatalog.SpotInfo info = RouletteSpotCatalog.byId(id);
        if (info == null) {
            return null;
        }

        Rect grid = layout.gridArea();
        int gx = grid.x();
        int gy = grid.y();
        int cw = layout.cellW();
        int ch = layout.cellH();

        switch (id) {
            case "S_0":
                return centerOf(layout.zeroCell());
            case "H_0_1":
                return new Point(gx, gy + 2 * ch + ch / 2);
            case "H_0_2":
                return new Point(gx, gy + ch + ch / 2);
            case "H_0_3":
                return new Point(gx, gy + ch / 2);
            case "ST_0_1_2":
                return new Point(gx, gy + 2 * ch);
            case "ST_0_2_3":
                return new Point(gx, gy + ch);
            case "C_0_1_2_3":
                return new Point(gx, gy + 3 * ch);
            case "COL_3":
                return centerOf(layout.col3Rect());
            case "COL_2":
                return centerOf(layout.col2Rect());
            case "COL_1":
                return centerOf(layout.col1Rect());
            case "DOZ_1":
                return centerOf(layout.doz1Rect());
            case "DOZ_2":
                return centerOf(layout.doz2Rect());
            case "DOZ_3":
                return centerOf(layout.doz3Rect());
            case "LOW":
                return centerOf(layout.lowRect());
            case "EVEN":
                return centerOf(layout.evenRect());
            case "RED":
                return centerOf(layout.redRect());
            case "BLACK":
                return centerOf(layout.blackRect());
            case "ODD":
                return centerOf(layout.oddRect());
            case "HIGH":
                return centerOf(layout.highRect());
            default:
                break;
        }

        int[] nums = info.coveredNumbers();
        if (id.startsWith("S_")) {
            int n = nums[0];
            int c = (n - 1) / 3;
            int r = 2 - ((n - 1) % 3);
            return new Point(gx + c * cw + cw / 2, gy + r * ch + ch / 2);
        }
        if (id.startsWith("H_")) {
            int a = nums[0];
            int b = nums[1];
            int c = (a - 1) / 3;
            if (b == a + 1) {
                // Vertical split within column c
                int rowBoundary = (a % 3 == 2) ? 1 : 2;
                return new Point(gx + c * cw + cw / 2, gy + rowBoundary * ch);
            }
            // Horizontal split between column c and c+1
            int r = 2 - ((a - 1) % 3);
            return new Point(gx + (c + 1) * cw, gy + r * ch + ch / 2);
        }
        if (id.startsWith("ST_")) {
            int a = nums[0];
            int c = (a - 1) / 3;
            return new Point(gx + c * cw + cw / 2, gy + 3 * ch);
        }
        if (id.startsWith("C_")) {
            int a = nums[0];
            int c = (a - 1) / 3;
            int rowBoundary = (a % 3 == 2) ? 1 : 2;
            return new Point(gx + (c + 1) * cw, gy + rowBoundary * ch);
        }
        if (id.startsWith("L_")) {
            int a = nums[0];
            int c = (a - 1) / 3;
            return new Point(gx + (c + 1) * cw, gy + 3 * ch);
        }
        return null;
    }

    private static Point centerOf(Rect rect) {
        return new Point(rect.x() + rect.w() / 2, rect.y() + rect.h() / 2);
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
