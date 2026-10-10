package dev.fugu.servershop;

/** Buyback math: Oracle sell spread + enchant bonus (major × 10^scale). */
public final class ShopBuyback {
    private ShopBuyback() {}

    /**
     * Extra payout for enchantments. {@code majorPerLevel} is ふぐコイン (major units), e.g. 20.
     */
    public static long enchantBonusMinor(int totalLevels, int majorPerLevel, int scale) {
        if (totalLevels <= 0 || majorPerLevel <= 0 || scale < 0) {
            return 0L;
        }
        long major = Math.multiplyExact((long) totalLevels, (long) majorPerLevel);
        return Math.multiplyExact(major, pow10(scale));
    }

    /** Unit Oracle sell + per-item enchant bonus, times stack amount. */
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
