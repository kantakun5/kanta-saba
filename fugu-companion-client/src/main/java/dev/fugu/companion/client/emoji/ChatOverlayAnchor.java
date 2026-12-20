package dev.fugu.companion.client.emoji;

/**
 * Pure anchor arithmetic for chat overlays (B-296 contract §6 / §12.3).
 *
 * <p>The usable band is {@code y ∈ [TOP_MARGIN, anchorBottom]} where
 * {@code anchorBottom = min(inputTopY - INPUT_GAP, max(0, screenHeight - VANILLA_HUD_BAND))}.
 * {@code VANILLA_HUD_BAND} is the fixed contract line {@code screenHeight - 40}; it is not
 * claimed to be the physical occupation boundary of any additional HUD elements.
 *
 * <p>Safety rule for degenerate geometry: {@link #availableHeight(int, int)} is clamped to
 * {@code >= 0}. When it is {@code 0} (i.e. {@code anchorBottom <= TOP_MARGIN}, including
 * zero/negative screen sizes), {@link #panelTop(int, int, int)} still returns the raw
 * formula value {@code >= TOP_MARGIN}, which may be {@code >= anchorBottom}. Callers must
 * therefore gate on {@link #fits(int, int, int)} / available height before drawing or hit
 * testing; a panel with {@code 0 < panelHeight <= availableHeight} always satisfies
 * {@code TOP_MARGIN <= panelTop < anchorBottom}.
 */
public final class ChatOverlayAnchor {
    public static final int VANILLA_HUD_BAND = 40;
    public static final int INPUT_GAP = 2;
    public static final int TOP_MARGIN = 4;

    private ChatOverlayAnchor() {}

    /** Bottom edge (exclusive) of the usable overlay band. Safe for negative/zero inputs. */
    public static int anchorBottom(int inputTopY, int screenHeight) {
        long hudTop = Math.max(0L, (long) screenHeight - VANILLA_HUD_BAND);
        long candidate = (long) inputTopY - INPUT_GAP;
        long result = Math.min(candidate, hudTop);
        if (result < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (result > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) result;
    }

    /** Usable height {@code anchorBottom - TOP_MARGIN}, clamped to {@code >= 0}. */
    public static int availableHeight(int inputTopY, int screenHeight) {
        long available = (long) anchorBottom(inputTopY, screenHeight) - TOP_MARGIN;
        if (available <= 0) {
            return 0;
        }
        return (int) Math.min(available, Integer.MAX_VALUE);
    }

    /** Top edge of a panel of the given height sitting directly above the anchor bottom. */
    public static int panelTop(int panelHeight, int inputTopY, int screenHeight) {
        long top = (long) anchorBottom(inputTopY, screenHeight) - Math.max(0, panelHeight);
        long clamped = Math.max((long) TOP_MARGIN, top);
        return (int) Math.min(clamped, Integer.MAX_VALUE);
    }

    /** True when a non-negative panel height fits inside the usable band. */
    public static boolean fits(int panelHeight, int inputTopY, int screenHeight) {
        return Math.max(0, panelHeight) <= availableHeight(inputTopY, screenHeight);
    }
}
