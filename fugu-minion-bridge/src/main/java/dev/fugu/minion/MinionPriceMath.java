package dev.fugu.minion;

/**
 * Unit sell price the server shop would pay for one plain stack: Oracle (or the shop fallback)
 * through {@link MinionSellSpread}, plus the shop's per-level enchant bonus.
 */
public final class MinionPriceMath {
    public record ShopRates(int scale, int buyBps, int sellBps, long fallbackMinor, int enchantMajorPerLevel) {}

    private MinionPriceMath() {}

    /** @return null when {@code scale} is outside 0..9 (refuse the batch) */
    public static ShopRates rates(int scale, int buyBps, int sellBps, long fallbackMinor, int enchantMajorPerLevel) {
        if (scale < 0 || scale > 9) {
            return null;
        }
        return new ShopRates(
                scale,
                Math.max(1, buyBps),
                Math.max(0, sellBps),
                Math.max(1L, fallbackMinor),
                Math.max(0, enchantMajorPerLevel));
    }

    /**
     * @param oracleMajor null when the oracle has no quote; the shop fallback minor is used instead
     * @return 0 when the shop would not pay
     */
    public static long unitSellMinor(ShopRates rates, Double oracleMajor, int enchantLevels) {
        long oracleMinor =
                oracleMajor == null ? rates.fallbackMinor() : majorToMinor(oracleMajor, rates.scale());
        long buy = MinionSellSpread.buyMinor(oracleMinor, rates.buyBps());
        long sell = MinionSellSpread.sellMinor(oracleMinor, rates.sellBps(), buy);
        long bonus = enchantBonusMinor(enchantLevels, rates.enchantMajorPerLevel(), rates.scale());
        try {
            long each = Math.addExact(Math.max(0L, sell), Math.max(0L, bonus));
            return each < 1L ? 0L : each;
        } catch (ArithmeticException ex) {
            return 0L;
        }
    }

    public static long enchantBonusMinor(int totalLevels, int majorPerLevel, int scale) {
        if (totalLevels <= 0 || majorPerLevel <= 0 || scale < 0) {
            return 0L;
        }
        long major = Math.multiplyExact((long) totalLevels, (long) majorPerLevel);
        return Math.multiplyExact(major, pow10(scale));
    }

    /** Daily cap in minor units. {@code coins} is ふぐコイン (major). */
    public static long capMinor(long coins, int scale) {
        if (coins < 1L || scale < 0) {
            return 0L;
        }
        long minor = coins;
        for (int i = 0; i < scale; i++) {
            minor = Math.multiplyExact(minor, 10L);
        }
        return minor;
    }

    public static String formatMinor(long amountMinor, int scale) {
        int safe = Math.max(0, scale);
        long div = pow10(safe);
        long whole = amountMinor / div;
        long frac = Math.abs(amountMinor % div);
        if (safe == 0) {
            return Long.toString(whole);
        }
        String fracStr = Long.toString(frac);
        while (fracStr.length() < safe) {
            fracStr = "0" + fracStr;
        }
        return whole + "." + fracStr;
    }

    static long majorToMinor(double major, int scale) {
        double mult = pow10(scale);
        return Math.max(1L, Math.round(major * mult));
    }

    private static long pow10(int n) {
        long value = 1L;
        for (int i = 0; i < n; i++) {
            value *= 10L;
        }
        return value;
    }
}
