package dev.fugu.fishing;

/**
 * Pure-Java fresh-fish sell bonus (B-245b Slice 4).
 *
 * <p>The bonus applies only to fish caught by the seller themselves. Level 1 grants +5.00%
 * (500 bps) and level 100 grants +20.00% (2000 bps), linearly interpolated with integer
 * truncation.
 */
public final class FishingSellBonus {
    public static final int MIN_BONUS_BPS = 500;
    public static final int MAX_BONUS_BPS = 2000;

    private FishingSellBonus() {}

    public static int sellBonusBps(int level) {
        int clamped = Math.max(1, Math.min(100, level));
        return 500 + (1500 * (clamped - 1)) / 99;
    }

    public static long bonusCoins(long baseUnitCoins, int bonusBps) {
        if (baseUnitCoins <= 0L || bonusBps <= 0) {
            return 0L;
        }
        return Math.multiplyExact(baseUnitCoins, (long) bonusBps) / 10_000L;
    }

    public static long unitSellCoins(long baseUnitCoins, boolean selfCaught, int bonusBps) {
        long base = Math.max(0L, baseUnitCoins);
        if (!selfCaught) {
            return base;
        }
        return Math.addExact(base, bonusCoins(base, bonusBps));
    }
}
