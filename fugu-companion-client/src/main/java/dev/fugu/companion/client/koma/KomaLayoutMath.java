package dev.fugu.companion.client.koma;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java responsive layout math for {@code FuguKomaBattleScreen}.
 * Computes non-overlapping panel, header, footer, selection card + avatar zone,
 * battle stadium + sidebar, and result list rectangles.
 */
public final class KomaLayoutMath {
    public static final int MIN_PANEL_W = 380;
    public static final int MAX_PANEL_W = 464;
    public static final int MIN_PANEL_H = 236;
    public static final int MAX_PANEL_H = 268;
    public static final int INNER_PAD = 6;
    public static final int SECTION_GAP = 4;
    public static final int CARD_GAP = 4;
    public static final int MAX_CARDS_PER_PAGE = 9;

    private KomaLayoutMath() {}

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

    public record SelectionCardLayout(
            int index, Rect outerRect, Rect cardRect, Rect avatarZoneRect) {}

    public record Layout(
            Rect panel,
            Rect header,
            Rect body,
            Rect footer,
            Rect footerStatusRect,
            Rect prevPageButton,
            Rect nextPageButton,
            Rect cancelButton,
            Rect classicButton,
            Rect closeButton,
            Rect selectionGrid,
            Rect battleStadiumArea,
            Rect battleStadiumSquare,
            float stadiumCenterX,
            float stadiumCenterY,
            float stadiumRadiusPx,
            Rect battleSidebar,
            Rect battleEntryShowcase,
            Rect battleRosterArea,
            Rect resultSummaryBanner,
            Rect resultListArea) {

        public List<SelectionCardLayout> selectionCards(int count) {
            int visible = Math.min(MAX_CARDS_PER_PAGE, Math.max(0, count));
            if (visible == 0) {
                return List.of();
            }
            int cols;
            int rows;
            if (visible == 1) {
                cols = 1;
                rows = 1;
            } else if (visible == 2) {
                cols = 2;
                rows = 1;
            } else if (visible == 3) {
                cols = 3;
                rows = 1;
            } else if (visible == 4) {
                cols = 2;
                rows = 2;
            } else if (visible <= 6) {
                cols = 3;
                rows = 2;
            } else if (visible <= 8) {
                cols = 4;
                rows = 2;
            } else {
                cols = 3;
                rows = 3;
            }
            int availW = selectionGrid.width();
            int availH = selectionGrid.height();
            int totalGapW = CARD_GAP * Math.max(0, cols - 1);
            int totalGapH = CARD_GAP * Math.max(0, rows - 1);
            int cellW = Math.max(40, (availW - totalGapW) / cols);
            if (visible == 1) {
                cellW = Math.min(cellW, 240);
            }
            int cellH = Math.max(40, (availH - totalGapH) / rows);
            if (rows == 1) {
                cellH = Math.min(cellH, 166);
            }
            int usedW = cellW * cols + totalGapW;
            int startX = selectionGrid.x() + Math.max(0, (availW - usedW) / 2);
            int startY = selectionGrid.y();

            List<SelectionCardLayout> out = new ArrayList<>(visible);
            for (int i = 0; i < visible; i++) {
                int r = i / cols;
                int c = i % cols;
                int rowItems = (r == rows - 1) ? (visible - r * cols) : cols;
                int rowW = rowItems * cellW + CARD_GAP * Math.max(0, rowItems - 1);
                int rowStartX = selectionGrid.x() + Math.max(0, (availW - rowW) / 2);
                int x = (rows == 1 ? startX : rowStartX) + c * (cellW + CARD_GAP);
                int y = startY + r * (cellH + CARD_GAP);
                Rect outer = new Rect(x, y, cellW, cellH);
                int avatarH = rows == 1
                        ? clamp(cellH / 4, 24, 36)
                        : (rows == 2 ? clamp(cellH / 4, 18, 24) : clamp(cellH / 4, 14, 18));
                int gapBetween = 2;
                Rect card = new Rect(x, y, cellW, Math.max(20, cellH - avatarH - gapBetween));
                Rect avatars = new Rect(x, card.bottom() + gapBetween, cellW, Math.max(10, outer.bottom() - (card.bottom() + gapBetween)));
                out.add(new SelectionCardLayout(i, outer, card, avatars));
            }
            return List.copyOf(out);
        }

        public Rect calloutBannerRect() {
            return new Rect(
                    battleStadiumArea.x() + 4,
                    battleStadiumArea.y() + 2,
                    Math.max(40, battleStadiumArea.width() - 8),
                    20);
        }

        public List<Rect> resultRows(int count) {
            int safeCount = Math.max(0, count);
            if (safeCount == 0 || resultListArea.isEmpty()) {
                return List.of();
            }
            int rowGap = 2;
            int rowH = 22;
            List<Rect> out = new ArrayList<>(safeCount);
            int y = resultListArea.y();
            for (int i = 0; i < safeCount; i++) {
                if (y + rowH > resultListArea.bottom()) {
                    break;
                }
                out.add(new Rect(resultListArea.x(), y, resultListArea.width(), rowH));
                y += rowH + rowGap;
            }
            return List.copyOf(out);
        }
    }

    public static Layout compute(int screenW, int screenH) {
        int sw = Math.max(200, screenW);
        int sh = Math.max(160, screenH);
        int panelW = sw < MIN_PANEL_W ? Math.max(200, sw - 8) : clamp(sw - 20, MIN_PANEL_W, MAX_PANEL_W);
        int panelH = sh < 240 ? Math.max(160, sh - 4) : clamp(sh - 18, MIN_PANEL_H, MAX_PANEL_H);
        int panelX = Math.max(0, (sw - panelW) / 2);
        int panelY = Math.max(0, (sh - panelH) / 2);
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int innerX = panelX + INNER_PAD;
        int innerY = panelY + INNER_PAD;
        int innerW = Math.max(80, panelW - INNER_PAD * 2);
        int innerBottom = panel.bottom() - INNER_PAD;

        int headerH = panelH >= 252 ? 24 : 22;
        int footerH = panelH >= 252 ? 20 : 18;
        Rect header = new Rect(innerX, innerY, innerW, headerH);
        Rect footer = new Rect(innerX, innerBottom - footerH, innerW, footerH);
        int bodyY = header.bottom() + SECTION_GAP;
        int bodyH = Math.max(60, footer.y() - SECTION_GAP - bodyY);
        Rect body = new Rect(innerX, bodyY, innerW, bodyH);

        // Footer buttons packed cleanly from right edge
        int btnGap = 3;
        int closeW = 44;
        int classicW = 54;
        int cancelW = 50;
        int pageBtnW = 18;
        int pageLabelGap = 22;
        int closeX = footer.right() - closeW;
        int classicX = closeX - btnGap - classicW;
        int cancelX = classicX - btnGap - cancelW;
        int nextX = cancelX - btnGap - pageBtnW;
        int prevX = nextX - pageLabelGap - pageBtnW;
        int statusW = Math.max(40, prevX - btnGap - footer.x());
        Rect footerStatusRect = new Rect(footer.x(), footer.y(), statusW, footerH);
        Rect prevPageButton = new Rect(prevX, footer.y(), pageBtnW, footerH);
        Rect nextPageButton = new Rect(nextX, footer.y(), pageBtnW, footerH);
        Rect cancelButton = new Rect(cancelX, footer.y(), cancelW, footerH);
        Rect classicButton = new Rect(classicX, footer.y(), classicW, footerH);
        Rect closeButton = new Rect(closeX, footer.y(), closeW, footerH);

        int selGridY = header.bottom() + 8;
        Rect selectionGrid = new Rect(innerX, selGridY, innerW, Math.max(60, footer.y() - SECTION_GAP - selGridY));

        int stadiumAreaW = clamp((int) Math.round(body.width() * 0.54), 160, 232);
        Rect battleStadiumArea = new Rect(body.x(), body.y(), stadiumAreaW, body.height());
        int topCalloutClearance = 26; // 20px top callout band + >=6px gap above wooden stadium rim
        int bottomRimPad = 3;
        int availDishW = Math.max(48, battleStadiumArea.width() - 4);
        int availDishH = Math.max(48, battleStadiumArea.height() - topCalloutClearance - bottomRimPad);
        int squareSide = Math.min(availDishW, availDishH);
        Rect battleStadiumSquare = new Rect(
                battleStadiumArea.x() + (battleStadiumArea.width() - squareSide) / 2,
                battleStadiumArea.y() + topCalloutClearance + (availDishH - squareSide) / 2,
                squareSide,
                squareSide);
        float stadiumCenterX = battleStadiumSquare.x() + battleStadiumSquare.width() * 0.5f;
        float stadiumCenterY = battleStadiumSquare.y() + battleStadiumSquare.height() * 0.5f;
        float stadiumRadiusPx = Math.max(24.0f, (squareSide - 10) * 0.5f);

        int sidebarX = battleStadiumArea.right() + SECTION_GAP;
        int sidebarW = Math.max(80, body.right() - sidebarX);
        Rect battleSidebar = new Rect(sidebarX, body.y(), sidebarW, body.height());
        int showcaseH = clamp((int) Math.round(battleSidebar.height() * 0.42), 68, 92);
        Rect battleEntryShowcase = new Rect(sidebarX, body.y(), sidebarW, showcaseH);
        int rosterY = battleEntryShowcase.bottom() + SECTION_GAP;
        Rect battleRosterArea = new Rect(sidebarX, rosterY, sidebarW, Math.max(40, battleSidebar.bottom() - rosterY));

        int summaryH = panelH >= 252 ? 36 : 32;
        Rect resultSummaryBanner = new Rect(body.x(), body.y(), body.width(), summaryH);
        int resultListY = resultSummaryBanner.bottom() + SECTION_GAP;
        Rect resultListArea = new Rect(body.x(), resultListY, body.width(), Math.max(40, body.bottom() - resultListY));

        return new Layout(
                panel,
                header,
                body,
                footer,
                footerStatusRect,
                prevPageButton,
                nextPageButton,
                cancelButton,
                classicButton,
                closeButton,
                selectionGrid,
                battleStadiumArea,
                battleStadiumSquare,
                stadiumCenterX,
                stadiumCenterY,
                stadiumRadiusPx,
                battleSidebar,
                battleEntryShowcase,
                battleRosterArea,
                resultSummaryBanner,
                resultListArea);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
