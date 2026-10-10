package dev.fugu.enchant;

/** Multishot arrow count scales to {@code arrowsAtMax} at soft-cap (default 64 at 2048). */
public final class MultishotBridge {
    private MultishotBridge() {}

    /** Total projectiles including the primary shot. */
    public static int totalArrows(int soft, int softCap, int arrowsAtMax) {
        if (soft <= 0 || arrowsAtMax <= 0) {
            return 0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int total = (int) Math.round(arrowsAtMax * (soft / (double) cap));
        return Math.max(1, Math.min(arrowsAtMax, total));
    }
}
