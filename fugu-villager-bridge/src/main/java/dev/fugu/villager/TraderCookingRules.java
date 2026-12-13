package dev.fugu.villager;

import java.util.Locale;

/**
 * Rules for the 5 placeable FuguCooking utensils sold by the food trader Maron (B-240).
 *
 * <p>Deliberately stricter than {@link TraderPotionRules}: prices are <b>fixed list price</b>.
 * There is intentionally no discounted-price helper — tier discounts and AI haggling are always
 * 0% here, so the {@code /shop} Maron shelf can never undercut the {@code /cook} shop price by
 * even 1 minor unit. Buy-only: resale is fully refused.
 */
public final class TraderCookingRules {
    public static final int DEFAULT_STOCK = 64;
    public static final boolean DEFAULT_BASIC = true;
    public static final int MIN_TIER = 0;

    private TraderCookingRules() {}

    public static boolean showCooking(boolean includeFuguCooking, boolean serviceAvailable, int utensilCount) {
        return includeFuguCooking && serviceAvailable && utensilCount > 0;
    }

    public static boolean allowsSell() {
        return false;
    }

    public static boolean refusesSell(boolean isCooking) {
        return isCooking;
    }

    public static long sellMinor() {
        return 0L;
    }

    /**
     * Fixed list price in minor units: {@code priceCoins * 10^scale}, overflow-safe. No tier or
     * haggle discount is ever applied by design.
     */
    public static long fixedBuyMinor(long priceCoins, int currencyScale) {
        if (priceCoins < 1L || currencyScale < 0) {
            return 0L;
        }
        try {
            long minor = priceCoins;
            for (int i = 0; i < currencyScale; i++) {
                minor = Math.multiplyExact(minor, 10L);
            }
            return minor;
        } catch (ArithmeticException ex) {
            return 0L;
        }
    }

    public static boolean priceMatches(long stampedBuyMinor, long currentBuyMinor) {
        return currentBuyMinor > 0L && stampedBuyMinor == currentBuyMinor;
    }

    public static String itemKey(String utensilId) {
        return "FUGU_COOKING:" + (utensilId == null ? "" : utensilId.trim().toLowerCase(Locale.ROOT));
    }
}
