package dev.fugu.companion.client.gacha;

import java.util.List;

/**
 * Pure responsive geometry for {@code FuguGachaScreen} (B-248 contract 6). The outer-frame
 * formulas are the pre-existing ones; the tab row and the compact stage-interior clamps are the
 * B-248 changed formulas. {@code compute(360,226,true)} yields stage {@code 212x124} with
 * {@code tabY=panelY+23, stageY=panelY+39}; {@code compute(448,256,true)} yields stage
 * {@code 280x149} with {@code tabY=panelY+24, stageY=panelY+40}; without tabs the legacy
 * {@code stageY=panelY+24/25, stageH=139/164} is preserved.
 */
public final class GachaLayoutMath {
    public static final int PANEL_GAP = 4;
    public static final int TAB_H = 14;
    public static final int TAB_GAP = 4;

    private GachaLayoutMath() {}

    public record Rect(int x, int y, int w, int h) {
        public int right() {
            return x + w;
        }

        public int bottom() {
            return y + h;
        }

        public boolean contains(Rect other) {
            return other.x >= x && other.y >= y && other.right() <= right() && other.bottom() <= bottom();
        }

        /** Intersection area (0 when merely touching edges). */
        public int overlapArea(Rect other) {
            int ow = Math.min(right(), other.right()) - Math.max(x, other.x);
            int oh = Math.min(bottom(), other.bottom()) - Math.max(y, other.y);
            return (ow <= 0 || oh <= 0) ? 0 : ow * oh;
        }
    }

    public record Layout(
            int width,
            int height,
            int totalW,
            int panelH,
            int leftX,
            int panelY,
            int leftW,
            int rightX,
            int rightW,
            boolean compact,
            int headerH,
            int primaryH,
            int primaryY,
            int rerollH,
            int rerollY,
            int noticeH,
            int noticeY,
            boolean tabPresent,
            int tabY,
            int stageX,
            int stageY,
            int stageW,
            int stageH,
            int rx,
            int rw) {

        public Rect stageRect() {
            return new Rect(stageX, stageY, stageW, stageH);
        }

        /** Existing hardware scissor: {@code [stageX+1, stageY+1, stageX+stageW-1, stageY+stageH-1]}. */
        public Rect scissorRect() {
            return new Rect(stageX + 1, stageY + 1, stageW - 2, stageH - 2);
        }

        /** B-248 safe inner rect {@code S_safe} (subset of the scissor). */
        public Rect safeRect() {
            return new Rect(stageX + 4, stageY + 3, stageW - 8, stageH - 6);
        }

        public Rect gachaTabRect() {
            int tabW = (rw - TAB_GAP) / 2;
            return new Rect(rx, tabY, tabW, TAB_H);
        }

        public Rect dropPityTabRect() {
            int tabW = (rw - TAB_GAP) / 2;
            int tabW2 = rw - tabW - TAB_GAP;
            return new Rect(rx + tabW + TAB_GAP, tabY, tabW2, TAB_H);
        }

        /** Main action row: one confirm button while a Companion session is unconfirmed. */
        public List<Rect> primaryRects(boolean hasActiveSession) {
            if (hasActiveSession) {
                return List.of(confirmSessionRect());
            }
            int gap = 4;
            int pBtnW = (rw - gap * 2) / 3;
            int pBtnWLast = rw - pBtnW * 2 - gap * 2;
            return List.of(
                    new Rect(rx, primaryY, pBtnW, primaryH),
                    new Rect(rx + pBtnW + gap, primaryY, pBtnW, primaryH),
                    new Rect(rx + (pBtnW + gap) * 2, primaryY, pBtnWLast, primaryH));
        }

        public Rect confirmSessionRect() {
            return new Rect(rx, primaryY, rw, primaryH);
        }

        /**
         * Reroll row. {@code fourButtons} (new server, {@code rerollFullCostMinor >= 0}) splits
         * into four equal cells with {@code rGap=3}; legacy keeps the existing 3-button split.
         */
        public List<Rect> rerollRects(boolean fourButtons) {
            if (!fourButtons) {
                int gap = 4;
                int pBtnW = (rw - gap * 2) / 3;
                int pBtnWLast = rw - pBtnW * 2 - gap * 2;
                return List.of(
                        new Rect(rx, rerollY, pBtnW, rerollH),
                        new Rect(rx + pBtnW + gap, rerollY, pBtnW, rerollH),
                        new Rect(rx + (pBtnW + gap) * 2, rerollY, pBtnWLast, rerollH));
            }
            int gap = 3;
            int rBtnW = (rw - 9) / 4;
            int rBtnWLast = rw - 3 * rBtnW - 9;
            return List.of(
                    new Rect(rx, rerollY, rBtnW, rerollH),
                    new Rect(rx + rBtnW + gap, rerollY, rBtnW, rerollH),
                    new Rect(rx + (rBtnW + gap) * 2, rerollY, rBtnW, rerollH),
                    new Rect(rx + (rBtnW + gap) * 3, rerollY, rBtnWLast, rerollH));
        }

        public Rect noticeRect() {
            return new Rect(rx, noticeY, rw, noticeH);
        }
    }

    public static Layout compute(int width, int height, boolean dropPitiesPresent) {
        int totalW = Math.min(448, Math.max(360, width - 16));
        int panelH = Math.min(256, Math.max(226, height - 16));
        int leftW = totalW >= 430 ? 152 : Math.max(132, (totalW * 34) / 100);
        int rightW = totalW - leftW - PANEL_GAP;
        int leftX = (width - totalW) / 2;
        int panelY = (height - panelH) / 2;
        int rightX = leftX + leftW + PANEL_GAP;

        boolean compact = panelH < 244;
        int headerH = compact ? 15 : 16;
        int noticeH = 15;
        int rerollH = compact ? 14 : 16;
        int primaryH = compact ? 18 : 20;
        int primaryY = (panelY + panelH - 6) - noticeH - 3 - rerollH - 3 - primaryH;
        int rerollY = primaryY + 3 + primaryH;
        int noticeY = rerollY + 3 + rerollH;

        int tabY = panelY + 6 + headerH + 2;
        int stageY = dropPitiesPresent ? tabY + TAB_H + 2 : panelY + 6 + headerH + 3;

        int stageX = rightX + 6;
        int stageW = rightW - 12;
        int stageH = Math.max(100, primaryY - 4 - stageY);

        return new Layout(
                width, height, totalW, panelH, leftX, panelY, leftW, rightX, rightW, compact,
                headerH, primaryH, primaryY, rerollH, rerollY, noticeH, noticeY,
                dropPitiesPresent, tabY, stageX, stageY, stageW, stageH, rightX + 6, rightW - 12);
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** Horizontal clamp for every centered stage text: keeps text inside {@code S_safe}. */
    public static int clampCenterX(Layout layout, int rawCx, int textW) {
        int half = textW / 2;
        int min = layout.stageX() + 4 + half;
        int max = layout.stageX() + layout.stageW() - 4 - half;
        if (max < min) {
            return layout.stageX() + layout.stageW() / 2;
        }
        return clamp(rawCx, min, max);
    }

    // ---- IDLE stage rects ----

    public static int idleTopY(Layout layout, int sy) {
        return clamp(layout.stageY() + 5 + sy, layout.stageY() + 4, layout.stageY() + 10);
    }

    public static Rect idleItemRect(Layout layout, int sx, int sy) {
        int topY = idleTopY(layout, sy);
        int cx = clampCenterX(layout, layout.stageX() + layout.stageW() / 2 + sx, 60);
        return new Rect(cx - 30, topY + 11, 60, 34);
    }

    public static Rect idleInfoBoxRect(Layout layout, int sx, int sy) {
        Rect item = idleItemRect(layout, sx, sy);
        int plinthBottom = item.y() + item.h();
        int boxW = layout.stageW() - 20;
        int boxX =
                clamp(
                        layout.stageX() + 10 + sx,
                        layout.stageX() + 4,
                        layout.stageX() + layout.stageW() - 4 - boxW);
        int boxY = plinthBottom + 6;
        int boxH = (layout.stageY() + layout.stageH() - 4) - boxY;
        return new Rect(boxX, boxY, boxW, Math.max(0, boxH));
    }

    // ---- REEL stage rects ----

    public static int reelTopY(Layout layout, int sy) {
        return clamp(layout.stageY() + 8 + sy, layout.stageY() + 4, layout.stageY() + 16);
    }

    public static Rect reelRect(Layout layout, int sx, int sy) {
        int topY = reelTopY(layout, sy);
        int reelW = layout.stageW() - 20;
        int reelX =
                clamp(
                        layout.stageX() + 10 + sx,
                        layout.stageX() + 5,
                        layout.stageX() + layout.stageW() - 5 - reelW);
        int reelY =
                clamp(
                        layout.stageY() + (layout.stageH() - 54) / 2 - 2 + sy,
                        topY + 14,
                        layout.stageY() + layout.stageH() - 3 - 14 - 54);
        return new Rect(reelX, reelY, reelW, 54);
    }

    /** Parent rect including center pointers / upgrade outline: {@code [reelX-1, reelY-3, +2, +6]}. */
    public static Rect reelFrameRect(Layout layout, int sx, int sy) {
        Rect r = reelRect(layout, sx, sy);
        return new Rect(r.x() - 1, r.y() - 3, r.w() + 2, r.h() + 6);
    }

    public static int reelCaptionY(Layout layout, int sx, int sy) {
        return reelRect(layout, sx, sy).y() + 54 + 5;
    }

    // ---- SINGLE_REVEAL stage rects ----

    public static Rect singlePillRect(Layout layout, int pillW) {
        int h = layout.compact() ? 12 : 13;
        int cx = clampCenterX(layout, layout.stageX() + layout.stageW() / 2, pillW);
        return new Rect(cx - pillW / 2, layout.stageY() + 4, pillW, h);
    }

    public static Rect singleSpotRect(Layout layout) {
        int y = layout.stageY() + (layout.compact() ? 17 : 18);
        int h = layout.compact() ? 38 : 44;
        int cx = layout.stageX() + layout.stageW() / 2;
        return new Rect(cx - 24, y, 48, h);
    }

    public static Rect singlePlaqueRect(Layout layout) {
        Rect spot = singleSpotRect(layout);
        int y = spot.y() + spot.h() + 3;
        int h = (layout.stageY() + layout.stageH() - 4) - y;
        return new Rect(layout.stageX() + 8, y, layout.stageW() - 16, Math.max(0, h));
    }

    // ---- MULTI_REVEAL stage rects ----

    public static Rect multiHeaderRect(Layout layout) {
        return new Rect(layout.stageX() + 7, layout.stageY() + 4, layout.stageW() - 14, 10);
    }

    public static int multiFootY(Layout layout, int sy) {
        int base = layout.stageY() + (layout.compact() ? 106 : 128);
        return clamp(base + sy, layout.stageY() + 16 + 80, base);
    }

    public static Rect multiWellRect(Layout layout, int sx, int sy) {
        int wellW = layout.stageW() - 14;
        int wellX =
                clamp(
                        layout.stageX() + 7 + sx,
                        layout.stageX() + 4,
                        layout.stageX() + layout.stageW() - 4 - wellW);
        int wellY = layout.stageY() + 16;
        int footY = multiFootY(layout, sy);
        return new Rect(wellX, wellY, wellW, Math.max(0, footY - 4 - wellY));
    }

    public static Rect multiFootRect(Layout layout, int sx, int sy) {
        Rect well = multiWellRect(layout, sx, sy);
        int footH = layout.compact() ? 15 : 18;
        return new Rect(well.x(), multiFootY(layout, sy), well.w(), footH);
    }

    // ---- DROP_PITY stage rects ----

    public static final int DROP_PITY_ROW_STRIDE = 19;
    public static final int DROP_PITY_ROW_H = 16;

    public static Rect dropPityRowRect(Layout layout, int index) {
        return new Rect(
                layout.stageX() + 6,
                layout.stageY() + 6 + index * DROP_PITY_ROW_STRIDE,
                layout.stageW() - 12,
                DROP_PITY_ROW_H);
    }

    public static List<Rect> dropPityRowRects(Layout layout) {
        return List.of(
                dropPityRowRect(layout, 0),
                dropPityRowRect(layout, 1),
                dropPityRowRect(layout, 2),
                dropPityRowRect(layout, 3),
                dropPityRowRect(layout, 4));
    }

    public static Rect dropPityNoteRect(Layout layout) {
        return new Rect(layout.stageX() + 6, layout.stageY() + 103, layout.stageW() - 12, 11);
    }
}
