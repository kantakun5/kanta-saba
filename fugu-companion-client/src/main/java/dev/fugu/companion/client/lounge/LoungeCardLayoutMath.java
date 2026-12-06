package dev.fugu.companion.client.lounge;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Pure-Java responsive layout geometry for {@code FuguLoungeScreen} and
 * {@code FuguCardTableScreen}.
 */
public final class LoungeCardLayoutMath {
    public static final int LAUNCHER_W = 442;
    public static final int LAUNCHER_H = 256;
    public static final int TABLE_W = 460;
    public static final int TABLE_H = 268;
    public static final int MAX_OPPONENTS = 5;
    public static final int HOVER_LIFT_PX = 10;
    public static final int SELECTED_LIFT_PX = 14;

    private LoungeCardLayoutMath() {}

    public record Rect(int x, int y, int w, int h) {
        public int right() {
            return x + w;
        }

        public int bottom() {
            return y + h;
        }

        public float centerX() {
            return x + w * 0.5f;
        }

        public float centerY() {
            return y + h * 0.5f;
        }

        public boolean isEmpty() {
            return w <= 0 || h <= 0;
        }

        public boolean contains(double mx, double my) {
            return !isEmpty() && mx >= x && mx < right() && my >= y && my < bottom();
        }

        public boolean intersects(Rect other) {
            if (other == null || isEmpty() || other.isEmpty()) {
                return false;
            }
            return x < other.right()
                    && right() > other.x()
                    && y < other.bottom()
                    && bottom() > other.y();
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

    public record CardSlot(
            int index,
            int x,
            int y,
            int w,
            int h,
            float angleDeg,
            boolean hovered,
            boolean selected) {
        public Rect rect() {
            return new Rect(x, y, w, h);
        }

        public boolean contains(double mx, double my) {
            return w > 0 && h > 0 && mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    public record LauncherLayout(
            Rect panel,
            Rect header,
            Rect balanceBadge,
            Rect classicButton,
            Rect closeButton,
            Rect tabBar,
            Rect tabPlay,
            Rect tabCustom,
            Rect tabStats,
            Rect leftDeck,
            Rect rightColumn,
            Rect previewArea,
            Rect lobbyArea,
            Rect primaryActionButton,
            Rect secondaryActionButton,
            Rect footer) {

        public List<Rect> leftDeckRows(int count) {
            int n = Math.max(0, count);
            if (n == 0 || leftDeck.isEmpty()) {
                return List.of();
            }
            int pad = 4;
            int gap = 3;
            int innerX = leftDeck.x() + pad;
            int innerW = Math.max(20, leftDeck.w() - pad * 2);
            int innerY = leftDeck.y() + pad;
            int innerH = Math.max(16, leftDeck.h() - pad * 2);
            int rowH = Math.max(12, Math.min(26, (innerH - gap * Math.max(0, n - 1)) / n));
            List<Rect> rows = new ArrayList<>(n);
            int y = innerY;
            for (int i = 0; i < n; i++) {
                if (y + rowH > leftDeck.bottom() - pad) {
                    break;
                }
                rows.add(new Rect(innerX, y, innerW, rowH));
                y += rowH + gap;
            }
            return List.copyOf(rows);
        }
    }

    public record TableLayout(
            Rect panel,
            Rect header,
            Rect statusStrip,
            Rect classicButton,
            Rect closeButton,
            Rect tableFrame,
            Rect feltArea,
            List<Rect> opponentSeats,
            Rect centerFelt,
            Rect drawPileRect,
            Rect discardPileRect,
            Rect potArea,
            Rect communityCardsArea,
            Rect sevensBoardArea,
            Rect speedPileLeft,
            Rect speedPileRight,
            Rect handArea,
            Rect actionBar,
            List<CardSlot> handCards) {}

    public static LauncherLayout computeLauncherLayout(int screenW, int screenH) {
        int sw = Math.max(200, screenW);
        int sh = Math.max(140, screenH);
        int marginX = sw >= 480 ? 14 : 4;
        int marginY = sh >= 280 ? 12 : 4;
        int panelW = Math.min(LAUNCHER_W, sw - marginX * 2);
        int panelH = Math.min(LAUNCHER_H, sh - marginY * 2);
        int panelX = (sw - panelW) / 2;
        int panelY = (sh - panelH) / 2;
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int pad = panelW < 340 ? 4 : 6;
        int gap = 4;
        int innerX = panelX + pad;
        int innerW = Math.max(80, panelW - pad * 2);
        int innerTop = panelY + pad;
        int innerBottom = panel.bottom() - pad;

        int headerH = panelH >= 200 ? 18 : 15;
        int tabH = panelH >= 200 ? 18 : 15;
        int footerH = panelH >= 200 ? 16 : 13;

        Rect header = new Rect(innerX, innerTop, innerW, headerH);
        int closeW = panelW < 320 ? 34 : 42;
        int classicW = panelW < 320 ? 44 : 52;
        int badgeW = panelW < 320 ? 64 : 84;
        Rect closeButton = new Rect(header.right() - closeW, header.y(), closeW, headerH);
        Rect classicButton =
                new Rect(closeButton.x() - 3 - classicW, header.y(), classicW, headerH);
        Rect balanceBadge =
                new Rect(classicButton.x() - 3 - badgeW, header.y(), badgeW, headerH);

        int tabY = header.bottom() + gap;
        Rect tabBar = new Rect(innerX, tabY, innerW, tabH);
        int tabGap = 4;
        int singleTabW = Math.max(24, (innerW - tabGap * 2) / 3);
        Rect tabPlay = new Rect(tabBar.x(), tabY, singleTabW, tabH);
        Rect tabCustom = new Rect(tabPlay.right() + tabGap, tabY, singleTabW, tabH);
        Rect tabStats =
                new Rect(tabCustom.right() + tabGap, tabY, tabBar.right() - (tabCustom.right() + tabGap), tabH);

        Rect footer = new Rect(innerX, innerBottom - footerH, innerW, footerH);
        int bodyY = tabBar.bottom() + gap;
        int bodyH = Math.max(40, footer.y() - gap - bodyY);

        int leftW = clamp((int) Math.round(innerW * 0.46), 88, 204);
        int rightX = innerX + leftW + gap;
        int rightW = Math.max(60, innerX + innerW - rightX);
        Rect leftDeck = new Rect(innerX, bodyY, leftW, bodyH);
        Rect rightColumn = new Rect(rightX, bodyY, rightW, bodyH);

        int actionBtnH = panelH >= 200 ? 20 : 16;
        int rightInnerH = Math.max(30, bodyH - actionBtnH - gap * 2);
        int previewH = clamp((int) Math.round(rightInnerH * 0.48), 24, 92);
        int lobbyH = Math.max(16, rightInnerH - previewH);
        Rect previewArea = new Rect(rightColumn.x(), rightColumn.y(), rightW, previewH);
        Rect lobbyArea = new Rect(rightColumn.x(), previewArea.bottom() + gap, rightW, lobbyH);
        int btnY = rightColumn.bottom() - actionBtnH;
        int halfBtnW = Math.max(24, (rightW - gap) / 2);
        Rect primaryActionButton = new Rect(rightColumn.x(), btnY, halfBtnW, actionBtnH);
        Rect secondaryActionButton =
                new Rect(
                        primaryActionButton.right() + gap,
                        btnY,
                        rightColumn.right() - (primaryActionButton.right() + gap),
                        actionBtnH);

        return new LauncherLayout(
                panel,
                header,
                balanceBadge,
                classicButton,
                closeButton,
                tabBar,
                tabPlay,
                tabCustom,
                tabStats,
                leftDeck,
                rightColumn,
                previewArea,
                lobbyArea,
                primaryActionButton,
                secondaryActionButton,
                footer);
    }

    public static TableLayout computeTableLayout(
            int screenW,
            int screenH,
            int opponentCount,
            int handCount,
            int hoveredHandIdx,
            Set<Integer> selectedHandIndices) {
        int sw = Math.max(220, screenW);
        int sh = Math.max(150, screenH);
        int marginX = sw >= 490 ? 12 : 4;
        int marginY = sh >= 290 ? 10 : 4;
        int panelW = Math.min(TABLE_W, sw - marginX * 2);
        int panelH = Math.min(TABLE_H, sh - marginY * 2);
        int panelX = (sw - panelW) / 2;
        int panelY = (sh - panelH) / 2;
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int pad = panelW < 340 ? 4 : 6;
        int gap = 4;
        int innerX = panelX + pad;
        int innerW = Math.max(120, panelW - pad * 2);
        int innerTop = panelY + pad;
        int innerBottom = panel.bottom() - pad;

        int headerH = panelH >= 220 ? 18 : 15;
        Rect header = new Rect(innerX, innerTop, innerW, headerH);
        int closeW = panelW < 340 ? 34 : 42;
        int classicW = panelW < 340 ? 44 : 52;
        Rect closeButton = new Rect(header.right() - closeW, header.y(), closeW, headerH);
        Rect classicButton =
                new Rect(closeButton.x() - 3 - classicW, header.y(), classicW, headerH);
        int statusW = Math.max(40, classicButton.x() - 4 - header.x());
        Rect statusStrip = new Rect(header.x(), header.y(), statusW, headerH);

        int frameTop = header.bottom() + gap;
        int bottomRowH = panelH >= 220 ? 54 : 40;
        int frameH = Math.max(60, innerBottom - bottomRowH - gap - frameTop);
        Rect tableFrame = new Rect(innerX, frameTop, innerW, frameH);

        int frameInset = panelW < 340 ? 4 : 6;
        Rect feltArea =
                new Rect(
                        tableFrame.x() + frameInset,
                        tableFrame.y() + frameInset,
                        Math.max(80, tableFrame.w() - frameInset * 2),
                        Math.max(40, tableFrame.h() - frameInset * 2));

        int oppCount = clamp(opponentCount, 0, MAX_OPPONENTS);
        int seatBandH = oppCount == 0 ? 0 : (panelH >= 220 ? 38 : 26);
        List<Rect> opponentSeats = computeOpponentSeats(feltArea, oppCount, seatBandH, panelH >= 220);

        int centerTop = oppCount == 0 ? feltArea.y() : feltArea.y() + seatBandH + gap;
        int centerH = Math.max(24, feltArea.bottom() - centerTop);
        Rect centerFelt = new Rect(feltArea.x(), centerTop, feltArea.w(), centerH);

        // Game-specific zones strictly contained within centerFelt
        int pileW = clamp(centerFelt.w() / 9, 20, 36);
        int pileH = clamp(centerFelt.h() - 8, 24, 48);
        int pileY = centerFelt.y() + Math.max(0, (centerFelt.h() - pileH) / 2);
        int centerMidX = centerFelt.x() + centerFelt.w() / 2;
        Rect drawPileRect = new Rect(centerMidX - pileW - 8, pileY, pileW, pileH);
        Rect discardPileRect = new Rect(centerMidX + 8, pileY, pileW, pileH);
        Rect speedPileLeft = new Rect(centerMidX - pileW - 10, pileY, pileW, pileH);
        Rect speedPileRight = new Rect(centerMidX + 10, pileY, pileW, pileH);

        int potH = Math.min(18, Math.max(12, centerFelt.h() / 4));
        int potW = clamp(centerFelt.w() / 3, 60, 140);
        Rect potArea = new Rect(centerMidX - potW / 2, centerFelt.y() + 2, potW, potH);
        int commY = potArea.bottom() + 3;
        int commH = Math.max(18, centerFelt.bottom() - commY - 2);
        int commW = clamp(centerFelt.w() - 16, 80, 230);
        Rect communityCardsArea = new Rect(centerMidX - commW / 2, commY, commW, commH);
        Rect sevensBoardArea =
                new Rect(
                        centerFelt.x() + 4,
                        centerFelt.y() + 2,
                        Math.max(60, centerFelt.w() - 8),
                        Math.max(20, centerFelt.h() - 4));

        int bottomY = tableFrame.bottom() + gap;
        int actionBarW = clamp((int) Math.round(innerW * 0.30), 82, 136);
        int handW = Math.max(60, innerW - actionBarW - gap);
        Rect handArea = new Rect(innerX, bottomY, handW, bottomRowH);
        Rect actionBar = new Rect(handArea.right() + gap, bottomY, innerW - handW - gap, bottomRowH);

        List<CardSlot> handCards =
                computeHandSlots(
                        handArea,
                        handCount,
                        hoveredHandIdx,
                        selectedHandIndices == null ? Set.of() : selectedHandIndices,
                        panelH >= 220);

        return new TableLayout(
                panel,
                header,
                statusStrip,
                classicButton,
                closeButton,
                tableFrame,
                feltArea,
                opponentSeats,
                centerFelt,
                drawPileRect,
                discardPileRect,
                potArea,
                communityCardsArea,
                sevensBoardArea,
                speedPileLeft,
                speedPileRight,
                handArea,
                actionBar,
                handCards);
    }

    /** Iterates right-to-left so the topmost drawn card in an overlapping fan wins hit-testing. */
    public static int hitTestHandCard(List<CardSlot> slots, double mx, double my) {
        if (slots == null || slots.isEmpty()) {
            return -1;
        }
        for (int i = slots.size() - 1; i >= 0; i--) {
            CardSlot slot = slots.get(i);
            if (slot != null && slot.contains(mx, my)) {
                return slot.index();
            }
        }
        return -1;
    }

    /**
     * Iterates right-to-left over hand slots, extending each slot's hit height down to
     * {@code handArea.bottom()} so hovering/lifting never oscillates in the bottom lift gap.
     */
    public static int hitTestHandCardInArea(
            List<CardSlot> slots, Rect handArea, double mx, double my) {
        if (slots == null || slots.isEmpty()) {
            return -1;
        }
        int areaBottom = (handArea == null || handArea.isEmpty()) ? Integer.MAX_VALUE : handArea.bottom();
        for (int i = slots.size() - 1; i >= 0; i--) {
            CardSlot slot = slots.get(i);
            if (slot == null || slot.w() <= 0 || slot.h() <= 0) {
                continue;
            }
            int bottom = Math.max(slot.y() + slot.h(), areaBottom);
            if (mx >= slot.x() && mx < slot.x() + slot.w() && my >= slot.y() && my < bottom) {
                return slot.index();
            }
        }
        return -1;
    }

    /**
     * Computes proportional non-overflowing button row rectangles inside {@code ab} for
     * 1..N action rows (including compact 40px action bars).
     */
    public static List<Rect> computeActionBarRows(Rect ab, int rowCount) {
        if (ab == null || ab.isEmpty() || rowCount <= 0) {
            return List.of();
        }
        int n = rowCount;
        int padX = Math.min(4, Math.max(1, ab.w() / 10));
        int rx = ab.x() + padX;
        int rw = Math.max(8, ab.w() - padX * 2);
        int padY = ab.h() <= 44 ? 2 : 3;
        int gapY = n <= 1 ? 0 : (ab.h() <= 44 ? 2 : 3);
        int availH = Math.max(1, ab.h() - padY * 2);
        while (gapY > 1 && availH - gapY * (n - 1) < n * 8) {
            gapY--;
        }
        int totalGap = gapY * (n - 1);
        int usableH = Math.max(n, availH - totalGap);
        int baseH = usableH / n;
        int rem = usableH % n;
        if (n == 1 && baseH > 26) {
            int singleH = 26;
            int sy = ab.y() + Math.max(padY, (ab.h() - singleH) / 2);
            return List.of(new Rect(rx, sy, rw, singleH));
        }
        List<Rect> rows = new ArrayList<>(n);
        int curY = ab.y() + padY;
        for (int i = 0; i < n; i++) {
            int rh = baseH + (i < rem ? 1 : 0);
            int maxH = Math.max(1, ab.bottom() - padY - curY);
            rh = Math.min(rh, maxH);
            rows.add(new Rect(rx, curY, rw, rh));
            curY += rh + gapY;
        }
        return List.copyOf(rows);
    }

    private static List<Rect> computeOpponentSeats(
            Rect feltArea, int oppCount, int seatBandH, boolean roomy) {
        if (oppCount <= 0 || seatBandH <= 0) {
            return List.of();
        }
        int seatGap = 4;
        int availW = feltArea.w();
        int seatW = clamp((availW - seatGap * (oppCount - 1)) / oppCount, 38, 96);
        int totalW = seatW * oppCount + seatGap * (oppCount - 1);
        int startX = feltArea.x() + Math.max(0, (availW - totalW) / 2);
        int arcBudget = roomy ? 4 : 0;
        int seatH = Math.max(18, seatBandH - arcBudget);
        float mid = (oppCount - 1) * 0.5f;

        List<Rect> seats = new ArrayList<>(oppCount);
        for (int i = 0; i < oppCount; i++) {
            int x = startX + i * (seatW + seatGap);
            float norm = mid <= 0f ? 0f : Math.abs(i - mid) / mid;
            int arcDrop = Math.round(norm * norm * arcBudget);
            int y = feltArea.y() + arcDrop;
            seats.add(new Rect(x, y, seatW, seatH));
        }
        return List.copyOf(seats);
    }

    private static List<CardSlot> computeHandSlots(
            Rect handArea,
            int handCount,
            int hoveredIdx,
            Set<Integer> selectedIndices,
            boolean roomy) {
        int n = Math.max(0, handCount);
        if (n == 0 || handArea.isEmpty()) {
            return List.of();
        }
        int cardH = roomy ? clamp(handArea.h() - 16, 28, 38) : clamp(handArea.h() - 14, 22, 26);
        int maxCardW = roomy ? 30 : 24;
        int minCardW = roomy ? 20 : 16;
        int cardW = clamp(handArea.w() / Math.max(4, Math.min(n, 9)), minCardW, maxCardW);

        int maxSpan = Math.max(cardW, handArea.w() - 6);
        float maxFitStep = n <= 1 ? 0f : (float) Math.max(0, maxSpan - cardW) / (n - 1);
        float step = Math.min(cardW + 2f, maxFitStep);
        int totalW = Math.round(cardW + step * Math.max(0, n - 1));
        int startX = handArea.x() + Math.max(2, (handArea.w() - totalW) / 2);
        int minCx = handArea.x() + 1;
        int maxCx = Math.max(minCx, handArea.right() - cardW - 1);
        int baseY = handArea.bottom() - cardH;

        float mid = (n - 1) * 0.5f;
        float maxAngle = n <= 1 ? 0f : Math.min(11f, n * 1.15f);
        int maxDroop = roomy ? 2 : 0;

        List<CardSlot> slots = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int cx = clamp(startX + Math.round(i * step), minCx, maxCx);
            float norm = mid <= 0f ? 0f : (i - mid) / mid;
            float angle = norm * maxAngle;
            int droop = Math.round(Math.abs(norm) * maxDroop);
            boolean hovered = (i == hoveredIdx);
            boolean selected = selectedIndices.contains(i);
            int lift = selected ? SELECTED_LIFT_PX : (hovered ? HOVER_LIFT_PX : 0);
            int cy = Math.max(handArea.y(), Math.min(baseY, baseY + droop - lift));
            slots.add(new CardSlot(i, cx, cy, cardW, cardH, angle, hovered, selected));
        }
        return List.copyOf(slots);
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
