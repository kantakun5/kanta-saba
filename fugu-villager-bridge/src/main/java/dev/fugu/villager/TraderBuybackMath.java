package dev.fugu.villager;

/** Buyback math: Oracle/listed sell spread + enchant bonus (major × 10^scale). */
public final class TraderBuybackMath {
    private TraderBuybackMath() {}

    /**
     * Per enchantment {@code round(baseMajor * sqrt(level))}, summed, then capped at {@code
     * capMajor} coins. Both are ふぐコイン (major).
     */
    public static long enchantBonusMinor(int[] levels, int baseMajor, int capMajor, int scale) {
        if (levels == null || baseMajor <= 0 || scale < 0) {
            return 0L;
        }
        long major = 0L;
        for (int level : levels) {
            if (level <= 0) {
                continue;
            }
            major = Math.addExact(major, Math.round(baseMajor * Math.sqrt(level)));
        }
        if (capMajor >= 0 && major > capMajor) {
            major = capMajor;
        }
        if (major <= 0L) {
            return 0L;
        }
        return Math.multiplyExact(major, pow10(scale));
    }

    /** Listed shop price (e.g. empty backpack): sell is {@code sellBps} of buy, strictly less. */
    public static long listedSellMinor(long buyMinor, int sellBps) {
        if (buyMinor <= 1L) {
            return 0L;
        }
        int bps = Math.max(0, Math.min(10_000, sellBps));
        long sell = Math.multiplyExact(buyMinor, (long) bps) / 10_000L;
        if (sell >= buyMinor) {
            sell = buyMinor - 1L;
        }
        return Math.max(1L, sell);
    }

    /** Unit sell + per-item enchant bonus, times stack amount. */
    public static long totalSellMinor(long unitSellMinor, int amount, long bonusPerItemMinor) {
        if (amount < 1) {
            return 0L;
        }
        long each = Math.addExact(Math.max(0L, unitSellMinor), Math.max(0L, bonusPerItemMinor));
        if (each < 1L) {
            return 0L;
        }
        return Math.multiplyExact(each, (long) amount);
    }

    static long pow10(int n) {
        long v = 1L;
        for (int i = 0; i < n; i++) {
            v *= 10L;
        }
        return v;
    }
}
