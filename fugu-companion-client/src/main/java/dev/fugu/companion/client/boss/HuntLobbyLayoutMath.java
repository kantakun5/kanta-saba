package dev.fugu.companion.client.boss;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java layout calculator for the MC UI v2 stone-panel {@code /hunt} lobby screen.
 *
 * <p>Guarantees non-overlapping regions fully contained inside the viewport across resolutions
 * from 427x240 (1280x720 @ GUI Scale 3) through 640x360 (GUI Scale 2) and larger.
 */
public final class HuntLobbyLayoutMath {
    public static final int MAX_PANEL_WIDTH = 440;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int MIN_OUTER_MARGIN_X = 6;
    public static final int MIN_OUTER_MARGIN_Y = 6;
    public static final int INNER_PAD_X = 8;
    public static final int INNER_PAD_Y = 6;
    public static final int VERTICAL_GAP = 4;
    public static final int CARD_GAP = 4;
    public static final int BUTTON_GAP = 4;

    private HuntLobbyLayoutMath() {}

    public record Rect(int x, int y, int width, int height) {
        public static final Rect EMPTY = new Rect(0, 0, 0, 0);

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
            return width > 0 && height > 0 && mx >= x && mx < right() && my >= y && my < bottom();
        }

        public boolean intersects(Rect other) {
            if (other == null || isEmpty() || other.isEmpty()) {
                return false;
            }
            return x < other.right()
                    && right() > other.x
                    && y < other.bottom()
                    && bottom() > other.y;
        }
    }

    public record LobbyLayout(
            Rect panel,
            Rect header,
            Rect statusBar,
            List<Rect> bossCards,
            Rect detailWell,
            Rect btnBack,
            Rect btnJoin,
            Rect btnStart,
            Rect btnVote,
            Rect btnLeave,
            Rect btnStop) {
        public LobbyLayout {
            bossCards = bossCards == null ? List.of() : List.copyOf(bossCards);
        }
    }

    public static LobbyLayout compute(
            int screenWidth, int screenHeight, int bossCount, boolean isAdmin) {
        int safeW = Math.max(1, screenWidth);
        int safeH = Math.max(1, screenHeight);

        int marginX = safeW >= 300 ? MIN_OUTER_MARGIN_X : Math.max(0, (safeW - 200) / 2);
        int marginY = safeH >= 200 ? MIN_OUTER_MARGIN_Y : Math.max(0, (safeH - 160) / 2);

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(1, safeW - marginX * 2));
        int panelH = Math.min(MAX_PANEL_HEIGHT, Math.max(1, safeH - marginY * 2));
        int panelX = (safeW - panelW) / 2;
        int panelY = (safeH - panelH) / 2;
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int padX = Math.min(INNER_PAD_X, Math.max(2, panelW / 32));
        int padY = Math.min(INNER_PAD_Y, Math.max(2, panelH / 36));
        int innerX = panelX + padX;
        int innerY = panelY + padY;
        int innerW = Math.max(1, panelW - padX * 2);
        int innerH = Math.max(1, panelH - padY * 2);

        int gap = VERTICAL_GAP;
        boolean roomy = panelH >= 244;
        int headerH = roomy ? 24 : 22;
        int statusH = roomy ? 26 : 24;
        int cardH = roomy ? 62 : 56;
        int btnH = roomy ? 24 : 22;

        int fixedTotal = headerH + statusH + cardH + btnH + gap * 4;
        int detailH = innerH - fixedTotal;
        if (detailH < 48) {
            int deficit = 48 - detailH;
            int shrinkCard = Math.min(deficit, Math.max(0, cardH - 36));
            cardH -= shrinkCard;
            deficit -= shrinkCard;
            int shrinkStatus = Math.min(deficit, Math.max(0, statusH - 16));
            statusH -= shrinkStatus;
            deficit -= shrinkStatus;
            int shrinkHeader = Math.min(deficit, Math.max(0, headerH - 16));
            headerH -= shrinkHeader;
            deficit -= shrinkHeader;
            int shrinkBtn = Math.min(deficit, Math.max(0, btnH - 16));
            btnH -= shrinkBtn;
            detailH = Math.max(1, innerH - (headerH + statusH + cardH + btnH + gap * 4));
        }

        int cursorY = innerY;
        Rect header = new Rect(innerX, cursorY, innerW, headerH);
        cursorY = header.bottom() + gap;

        Rect statusBar = new Rect(innerX, cursorY, innerW, statusH);
        cursorY = statusBar.bottom() + gap;

        List<Rect> bossCards = computeBossCards(innerX, cursorY, innerW, cardH, bossCount);
        cursorY += cardH + gap;

        Rect detailWell = new Rect(innerX, cursorY, innerW, detailH);
        cursorY = detailWell.bottom() + gap;

        int btnY = cursorY;
        Rect[] buttons = computeButtons(innerX, btnY, innerW, btnH, isAdmin);

        return new LobbyLayout(
                panel,
                header,
                statusBar,
                bossCards,
                detailWell,
                buttons[0],
                buttons[1],
                buttons[2],
                buttons[3],
                buttons[4],
                buttons[5]);
    }

    private static List<Rect> computeBossCards(
            int innerX, int rowY, int innerW, int cardH, int bossCount) {
        if (bossCount <= 0) {
            return List.of();
        }
        int gap = CARD_GAP;
        int totalGaps = gap * Math.max(0, bossCount - 1);
        int usableW = Math.max(bossCount, innerW - totalGaps);
        int baseCardW = usableW / bossCount;
        int extra = usableW - baseCardW * bossCount;

        List<Rect> cards = new ArrayList<>(bossCount);
        int cursorX = innerX;
        for (int i = 0; i < bossCount; i++) {
            int w = baseCardW + (i < extra ? 1 : 0);
            cards.add(new Rect(cursorX, rowY, w, cardH));
            cursorX += w + gap;
        }
        return List.copyOf(cards);
    }

    private static Rect[] computeButtons(
            int innerX, int rowY, int innerW, int btnH, boolean isAdmin) {
        int[] weights =
                isAdmin
                        ? new int[] {12, 19, 21, 16, 16, 16}
                        : new int[] {14, 22, 24, 20, 20};
        int count = weights.length;
        int gap = BUTTON_GAP;
        int totalGaps = gap * (count - 1);
        int usableW = Math.max(count, innerW - totalGaps);
        int totalWeight = 0;
        for (int w : weights) {
            totalWeight += w;
        }

        Rect[] result = new Rect[6];
        int cursorX = innerX;
        int innerRight = innerX + innerW;
        for (int i = 0; i < count; i++) {
            int w =
                    (i == count - 1)
                            ? Math.max(1, innerRight - cursorX)
                            : Math.max(1, (usableW * weights[i]) / totalWeight);
            result[i] = new Rect(cursorX, rowY, w, btnH);
            cursorX = result[i].right() + gap;
        }
        if (!isAdmin) {
            result[5] = Rect.EMPTY;
        }
        return result;
    }
}
