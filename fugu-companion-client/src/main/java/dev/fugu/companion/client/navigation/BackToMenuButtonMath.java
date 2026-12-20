package dev.fugu.companion.client.navigation;

/**
 * Pure-Java layout math for the shared {@code ← メニュー} (back-to-menu) button placed above
 * Companion containers, inside headers, or in top bars.
 */
public final class BackToMenuButtonMath {
    public static final String LABEL_FULL = "← メニュー";
    public static final String LABEL_COMPACT = "←メニュー";
    public static final int DEFAULT_TAB_STRIP_HEIGHT = 18;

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
            return !isEmpty() && mx >= x && mx < right() && my >= y && my < bottom();
        }

        public boolean intersects(Rect other) {
            return other != null
                    && !isEmpty()
                    && !other.isEmpty()
                    && x < other.right()
                    && other.x() < right()
                    && y < other.bottom()
                    && other.y() < bottom();
        }
    }

    private BackToMenuButtonMath() {}

    /**
     * Places the button in the free band above a container (typically the top of a left dock or a
     * non-tab pane). Returns {@link Rect#EMPTY} when there is not enough vertical room.
     */
    public static Rect aboveContainer(
            int screenW, int screenH, int containerX, int containerY, int containerW, int tabStripH) {
        if (screenW <= 0 || screenH <= 0 || containerW < 44 || containerY < 15) {
            return Rect.EMPTY;
        }
        int effTabH = tabStripH > 0 ? tabStripH : DEFAULT_TAB_STRIP_HEIGHT;
        int h = clamp(effTabH - 2, 13, 16);
        int w = clamp(containerW - 8, 52, 74);
        int y = Math.max(2, containerY - h - 1);
        if (y + h > containerY) {
            y = Math.max(0, containerY - h);
            h = Math.min(h, containerY - y);
        }
        if (h < 12) {
            return Rect.EMPTY;
        }
        int x = clamp(containerX + 4, 2, Math.max(2, screenW - w - 2));
        return new Rect(x, y, w, h);
    }

    /**
     * Prefers {@link #aboveContainer}; when the panel top has less than 15px of headroom (short
     * screens), falls back to the header's right side, left of any right-reserved widgets
     * (legacy GUI / close / timers), keeping at least 24px for the title.
     */
    public static Rect floatingOrHeader(
            int screenW,
            int screenH,
            int anchorX,
            int anchorY,
            int anchorW,
            int tabStripH,
            int headerX,
            int headerY,
            int headerW,
            int headerH,
            int rightReservedW) {
        Rect above = aboveContainer(screenW, screenH, anchorX, anchorY, anchorW, tabStripH);
        if (!above.isEmpty()) {
            return above;
        }
        int rightLimit = headerX + headerW - Math.max(0, rightReservedW) - 3;
        int w = clamp(rightLimit - (headerX + 24), 0, 66);
        if (w < 48 || headerH < 12) {
            return Rect.EMPTY;
        }
        int h = clamp(headerH - 2, 12, 16);
        int y = headerY + (headerH - h) / 2;
        int x = rightLimit - w;
        return new Rect(x, y, w, h);
    }

    /** Places the button in the free gap of a top bar between already-used left/right regions. */
    public static Rect topBarBetween(int screenW, int leftUsedRight, int rightUsedLeft, int y, int h) {
        int avail = (rightUsedLeft - 4) - (leftUsedRight + 4);
        int w = clamp(avail, 0, 74);
        if (screenW <= 0 || h < 12 || avail < 48) {
            return Rect.EMPTY;
        }
        return new Rect(leftUsedRight + 4, y, w, h);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
