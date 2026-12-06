package dev.fugu.minion;

/**
 * Unit sell price the server shop would pay: Oracle through {@link MinionSellSpread}, plus the
 * shop's per-enchantment bonus. Items with no oracle price are not sold.
 */
public final class MinionPriceMath {
    public record ShopRates(
            int scale, int buyBps, int sellBps, long fallbackMinor, int enchantBase, int enchantCapMajor) {}

    private MinionPriceMath() {}

    /** @return null when {@code scale} is outside 0..9 (refuse the batch) */
    public static ShopRates rates(
            int scale, int buyBps, int sellBps, long fallbackMinor, int enchantBase, int enchantCapMajor) {
        if (scale < 0 || scale > 9) {
            return null;
        }
        return new ShopRates(
                scale,
                Math.max(1, buyBps),
                Math.max(0, sellBps),
                Math.max(1L, fallbackMinor),
                Math.max(0, enchantBase),
                Math.max(0, enchantCapMajor));
    }

    /**
     * @param oracleMajor null when the oracle has no quote; the item is not sold
     * @return 0 when the shop would not pay
     */
    public static long unitSellMinor(ShopRates rates, Double oracleMajor, int[] enchantLevels) {
        return unitSellMinor(rates, oracleMajor, enchantLevels, false);
    }

    public static long unitSellMinor(
            ShopRates rates, Double oracleMajor, int[] enchantLevels, boolean zeroEnchantBonus) {
        if (oracleMajor == null || !Double.isFinite(oracleMajor) || oracleMajor <= 0.0d) {
            return 0L;
        }
        long oracleMinor = majorToMinor(oracleMajor, rates.scale());
        long buy = MinionSellSpread.buyMinor(oracleMinor, rates.buyBps());
        long sell = MinionSellSpread.sellMinor(oracleMinor, rates.sellBps(), buy);
        long bonus =
                zeroEnchantBonus
                        ? 0L
                        : enchantBonusMinor(
                                enchantLevels,
                                rates.enchantBase(),
                                rates.enchantCapMajor(),
                                rates.scale());
        try {
            long each = Math.addExact(Math.max(0L, sell), Math.max(0L, bonus));
            return each < 1L ? 0L : each;
        } catch (ArithmeticException ex) {
            return 0L;
        }
    }

    /** Same formula as the server shop: round(base * sqrt(level)) per enchantment, then the cap. */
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

    /** {@code capCoins <= 0} means no daily cap. */
    public static long roomMinor(long capCoins, int scale, long spent, long reserved) {
        if (capCoins <= 0L) {
            return Long.MAX_VALUE;
        }
        long cap = capMinor(capCoins, scale);
        long used = Math.max(0L, spent);
        long hold = Math.max(0L, reserved);
        if (used >= cap || hold >= cap - used) {
            return 0L;
        }
        return cap - used - hold;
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
