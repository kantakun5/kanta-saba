package dev.fugu.servershop;

/** Potion category is buy-only. Prices are whole coins from FuguPotions, converted with the shop scale. */
public final class ShopPotionRules {
    public static final String CATEGORY_ID = "potions";

    private ShopPotionRules() {}

    public static boolean showCategory(boolean serviceAvailable, int pricedKindCount) {
        return serviceAvailable && pricedKindCount > 0;
    }

    public static boolean allowsSell() {
        return false;
    }

    public static boolean refusesSell(boolean fuguPotion) {
        return fuguPotion;
    }

    public static long sellMinor() {
        return 0L;
    }

    /** Whole coins to minor units. Same scale loop as {@link ShopBagCatalog#majorToMinor}. */
    public static long buyMinor(long priceCoins, int currencyScale) {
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
}
