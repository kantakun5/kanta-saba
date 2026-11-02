package dev.fugu.combat.core;

/** P1 unique-effect tier math. Pure so the live behavior and tests share it. */
public final class HunterTiers {
    private HunterTiers() {}

    /** Mark damage bonus: base 15%, +5% at tier I, +5% at tier III. */
    public static double markBonusPercent(int tier) {
        return 15.0 + (tier >= 1 ? 5.0 : 0.0) + (tier >= 3 ? 5.0 : 0.0);
    }

    /** Ult range: +5m at tier II. */
    public static double ultRange(double base, int tier) {
        return base + (tier >= 2 ? 5.0 : 0.0);
    }

    /** Ult tier III: 10s per kill, capped at three kills (30s). */
    public static long ultCooldownReductionMillis(int tier, int kills) {
        if (tier < 3 || kills <= 0) {
            return 0L;
        }
        return Math.min(3, kills) * 10_000L;
    }

    /** Rain radius: +1m at tier I. */
    public static double rainRadius(double base, int tier) {
        return base + (tier >= 1 ? 1.0 : 0.0);
    }

    /** Rain duration: +2s at tier II. */
    public static long rainDurationMillis(long base, int tier) {
        return base + (tier >= 2 ? 2_000L : 0L);
    }

    /** Rain tier III adds slowness II. */
    public static boolean rainSlows(int tier) {
        return tier >= 3;
    }

    /** Backstep charges: 2 at tier III. */
    public static int backstepCharges(int tier) {
        return tier >= 3 ? 2 : 1;
    }

    /** Backstep next-hit bonus: 20%, +10% at tier I. */
    public static double backstepBonusPercent(int tier) {
        return 20.0 + (tier >= 1 ? 10.0 : 0.0);
    }

    /** Backstep tier II: 2s cooldown reduction. */
    public static long backstepCooldownReductionMillis(int tier) {
        return tier >= 2 ? 2_000L : 0L;
    }
}
