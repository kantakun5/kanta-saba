package dev.fugu.enchant;

/** Piercing scales to {@code metersAtMax} blocks at soft-cap (default 16 at 2048). */
public final class PiercingBridge {
    /** B-131: the existing configured value is also the hard ceiling. */
    static final double MAX_METERS = 16.0;

    private PiercingBridge() {}

    public static double meters(int soft, int softCap, double metersAtMax) {
        if (soft <= 0 || metersAtMax <= 0) {
            return 0.0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        double max = Math.min(MAX_METERS, metersAtMax);
        // The two-hand product can exceed softCap. Clamp the effect input so neither the reach
        // attribute nor getNearbyEntities can grow past the existing 16m ceiling.
        int clamped = Math.min(Math.max(0, soft), cap);
        return Math.min(max, max * (clamped / (double) cap));
    }

    /** Entity pierce count for arrows (Paper API max 127). */
    public static int entityPierceLevel(double meters) {
        if (meters <= 0) {
            return 0;
        }
        return Math.min(127, Math.max(1, (int) Math.round(meters)));
    }
}
