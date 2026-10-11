package dev.fugu.rpg.catchup;

/**
 * Catch-up curve (I-063 / D-052). Expected lifetime XP grows with the operating day. The bonus is
 * linear in the gap and is zero at or above the curve.
 */
public final class CatchUpMath {
    /** D-052 hard cap. Config may be lower; it cannot be higher. */
    public static final int HARD_CAP_PERCENT = 25;

    private CatchUpMath() {}

    /**
     * Expected lifetime XP. Days {@code 1..graceDays} expect 0. Later days add {@code xpPerServerDay}
     * once per day past the grace window.
     */
    public static long expectedXp(int serverDay, int graceDays, long xpPerServerDay) {
        if (xpPerServerDay <= 0) {
            return 0L;
        }
        int day = Math.max(1, serverDay);
        int grace = Math.max(0, graceDays);
        long spanned = (long) day - grace;
        if (spanned <= 0) {
            return 0L;
        }
        if (xpPerServerDay > Long.MAX_VALUE / spanned) {
            return Long.MAX_VALUE;
        }
        return xpPerServerDay * spanned;
    }

    /** Progress used for the gap. Neither input can pull the other backwards. */
    public static long progress(long lifetimeXp, long killCreditXp) {
        return Math.max(0L, Math.max(lifetimeXp, killCreditXp));
    }

    /**
     * Fraction in {@code [0, cap/100]}. Zero when there is no curve yet, or the player is already on
     * it. {@code capPercent} above {@link #HARD_CAP_PERCENT} is clamped.
     */
    public static double bonusFraction(long progressXp, long expectedXp, int capPercent) {
        int cap = Math.max(0, Math.min(HARD_CAP_PERCENT, capPercent));
        if (cap == 0 || expectedXp <= 0) {
            return 0d;
        }
        long xp = Math.max(0L, progressXp);
        if (xp >= expectedXp) {
            return 0d;
        }
        double gap = 1.0d - (xp / (double) expectedXp);
        if (gap <= 0d) {
            return 0d;
        }
        return (cap / 100.0d) * gap;
    }

    /**
     * Whole extra items or XP so the expected value is {@code amount * fraction}. {@code roll} is in
     * {@code [0, 1)}. An exact integer product does not use the roll.
     */
    public static int extraCount(int amount, double fraction, double roll) {
        if (amount <= 0 || !(fraction > 0d) || Double.isNaN(fraction)) {
            return 0;
        }
        if (fraction > 1d) {
            fraction = 1d;
        }
        double raw = amount * fraction;
        if (raw >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        int whole = (int) Math.floor(raw + 1e-10d);
        double rem = raw - whole;
        if (rem < 1e-9d) {
            return whole;
        }
        if (roll < rem) {
            whole++;
        }
        return whole;
    }
}
