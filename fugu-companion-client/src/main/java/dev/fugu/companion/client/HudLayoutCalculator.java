package dev.fugu.companion.client;

/**
 * Pure-Java left-side HUD layout solver preventing overlap between
 * {@code JukeboxNowPlayingHud}, its transient toast, and {@code SlotOddsHudOverlay}.
 */
public final class HudLayoutCalculator {
    public static final int CARD_X = 8;
    public static final int CARD_W = 194;
    public static final int NORMAL_CARD_H = 88;
    public static final int COMPACT_CARD_H = 22;
    public static final int TOAST_H = 20;
    public static final int GAP = 6;
    public static final int MIN_SLOT_Y = 36;
    public static final int SLOT_X = 6;
    private static final int EDGE_MARGIN = 4;

    public record Rect(int x, int y, int width, int height) {
        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean overlaps(Rect other) {
            if (other == null || isEmpty() || other.isEmpty()) {
                return false;
            }
            return x < other.right() && right() > other.x && y < other.bottom() && bottom() > other.y;
        }
    }

    public record Layout(Rect jukebox, boolean jukeboxCompact, Rect toast, Rect slotOdds) {}

    private HudLayoutCalculator() {}

    public static Layout compute(
            int screenWidth,
            int screenHeight,
            boolean jukeboxVisible,
            boolean toastVisible,
            boolean slotOddsVisible,
            int slotPanelWidth,
            int slotPanelHeight) {
        int sw = Math.max(1, screenWidth);
        int sh = Math.max(1, screenHeight);
        int jbW = Math.min(CARD_W, Math.max(64, sw - CARD_X * 2));

        if (slotOddsVisible) {
            int slotW = Math.max(1, slotPanelWidth);
            int slotH = Math.max(1, slotPanelHeight);
            int slotY = Math.max(MIN_SLOT_Y, (sh - slotH) / 2);
            Rect slotOdds = new Rect(SLOT_X, slotY, slotW, slotH);

            Rect jukebox = jukeboxVisible
                    ? new Rect(CARD_X, 8, jbW, COMPACT_CARD_H)
                    : new Rect(CARD_X, 8, 0, 0);

            Rect toast;
            if (!toastVisible) {
                toast = new Rect(CARD_X, 8, 0, 0);
            } else if (!jukeboxVisible) {
                // Compact space above slotOdds (y: [8, 28) vs slotOdds y >= 36)
                toast = new Rect(CARD_X, 8, jbW, TOAST_H);
            } else if (slotY >= jukebox.bottom() + 4 + TOAST_H + 2) {
                // Fits cleanly between compact Jukebox bar and SlotOdds panel
                toast = new Rect(CARD_X, jukebox.bottom() + 4, jbW, TOAST_H);
            } else if (slotOdds.bottom() + GAP + TOAST_H <= sh - EDGE_MARGIN) {
                // Place below SlotOdds panel
                toast = new Rect(CARD_X, slotOdds.bottom() + GAP, jbW, TOAST_H);
            } else {
                // Tight vertical space (e.g. 320x240 with tall slot panel): place right of SlotOdds, below Jukebox
                int tx = Math.max(CARD_X, slotOdds.right() + GAP);
                int tw = Math.min(CARD_W, Math.max(40, sw - tx - 8));
                toast = new Rect(tx, MIN_SLOT_Y, tw, TOAST_H);
            }
            return new Layout(jukebox, true, toast, slotOdds);
        }

        Rect slotOdds = new Rect(SLOT_X, 0, 0, 0);
        int cardY = Math.max(8, sh / 2 - NORMAL_CARD_H / 2);
        boolean compact = false;
        Rect jukebox = jukeboxVisible
                ? new Rect(CARD_X, cardY, jbW, NORMAL_CARD_H)
                : new Rect(CARD_X, cardY, 0, 0);

        Rect toast;
        if (!toastVisible) {
            toast = new Rect(CARD_X, cardY, 0, 0);
        } else if (jukeboxVisible) {
            int belowY = jukebox.bottom() + GAP;
            int rightX = CARD_X + jbW + GAP;
            if (belowY + TOAST_H <= sh - EDGE_MARGIN) {
                toast = new Rect(CARD_X, belowY, jbW, TOAST_H);
            } else if (cardY - GAP - TOAST_H >= 8) {
                toast = new Rect(CARD_X, cardY - GAP - TOAST_H, jbW, TOAST_H);
            } else if (rightX + 40 <= sw - 8) {
                int tw = Math.min(CARD_W, sw - rightX - 8);
                toast = new Rect(rightX, cardY, tw, TOAST_H);
            } else {
                // Low-resolution fallback (e.g. 240x120): compact 1-line Jukebox + stacked toast.
                compact = true;
                int stackH = COMPACT_CARD_H + GAP + TOAST_H;
                int compactY = Math.max(8, (sh - stackH) / 2);
                jukebox = new Rect(CARD_X, compactY, jbW, COMPACT_CARD_H);
                toast = new Rect(CARD_X, jukebox.bottom() + GAP, jbW, TOAST_H);
            }
        } else {
            toast = new Rect(CARD_X, Math.max(8, sh / 2 - TOAST_H / 2), jbW, TOAST_H);
        }
        return new Layout(jukebox, compact, toast, slotOdds);
    }
}
