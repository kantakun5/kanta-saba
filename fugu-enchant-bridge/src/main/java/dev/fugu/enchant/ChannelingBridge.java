package dev.fugu.enchant;

/** Channeling bolt count scales to {@code boltsAtMax} at soft-cap (default 64 at 2048). */
public final class ChannelingBridge {
    private ChannelingBridge() {}

    public static int bolts(int soft, int softCap, int boltsAtMax) {
        if (soft <= 0 || boltsAtMax <= 0) {
            return 0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int n = (int) Math.round(boltsAtMax * (soft / (double) cap));
        return Math.max(1, Math.min(boltsAtMax, n));
    }
}
