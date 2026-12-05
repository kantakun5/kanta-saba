package dev.fugu.villager;

import java.util.Locale;

/** Rules for extreme FuguPotions sold by the potion trader (buy-only, FuguPotions price sync). */
public final class TraderPotionRules {
    public static final int DEFAULT_STOCK = 64;
    public static final boolean DEFAULT_BASIC = true;
    public static final int MIN_TIER = 0;

    private TraderPotionRules() {}

    public static boolean showPotions(boolean includeFuguPotions, boolean serviceAvailable, int pricedKindCount) {
        return includeFuguPotions && serviceAvailable && pricedKindCount > 0;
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

    public static long baseBuyMinor(long priceCoins, int currencyScale) {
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

    public static long discountedBuyMinor(long priceCoins, int currencyScale, int discountBps) {
        long base = baseBuyMinor(priceCoins, currencyScale);
        if (base < 1L) {
            return 0L;
        }
        return TraderCatalog.priceMinor(0L, 1.0, base, discountBps);
    }

    public static boolean priceMatches(long stampedBuyMinor, long currentBuyMinor) {
        return currentBuyMinor > 0L && stampedBuyMinor == currentBuyMinor;
    }

    public static String itemKey(String kindId) {
        return "FUGU_POTION:" + (kindId == null ? "" : kindId.trim().toLowerCase(Locale.ROOT));
    }
}
