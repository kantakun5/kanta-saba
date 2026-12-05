package dev.fugu.enchant;

/** Piercing scales to {@code metersAtMax} blocks at soft-cap (default 16 at 2048). */
public final class PiercingBridge {
    private PiercingBridge() {}

    public static double meters(int soft, int softCap, double metersAtMax) {
        if (soft <= 0 || metersAtMax <= 0) {
            return 0.0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int clamped = Math.min(soft, cap);
        return metersAtMax * (clamped / (double) cap);
    }

    /** Entity pierce count for arrows (Paper API max 127). */
    public static int entityPierceLevel(double meters) {
        if (meters <= 0) {
            return 0;
        }
        return Math.min(127, Math.max(1, (int) Math.round(meters)));
    }
}
