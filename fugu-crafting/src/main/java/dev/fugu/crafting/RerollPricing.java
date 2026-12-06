package dev.fugu.crafting;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/** Pure, overflow-safe reroll pricing and currency formatting helpers. */
public final class RerollPricing {
    private static final DecimalFormatSymbols US_SYMBOLS = DecimalFormatSymbols.getInstance(Locale.US);

    private RerollPricing() {}

    /** Computes reroll cost in whole coins, capped per mode and safe against large {@code rerollCount}. */
    public static long costCoins(RerollMode mode, Rarity currentRarity, int rerollCount, RerollConfig config) {
        RerollConfig effectiveConfig = config == null ? RerollConfig.defaults() : config;
        RerollMode effectiveMode = mode == null ? RerollMode.FULL : mode;
        Rarity effectiveRarity = currentRarity == null ? Rarity.COMMON : currentRarity;
        int n = Math.max(0, rerollCount);

        long base;
        long cap;
        if (effectiveMode == RerollMode.FULL) {
            base = effectiveConfig.fullBaseCoins();
            cap = Math.max(base, effectiveConfig.fullMaxCoins());
        } else {
            base = effectiveConfig.keepRarityBaseCoins(effectiveRarity);
            double rawCap = (double) base * effectiveConfig.keepRarityMaxMultiplier();
            cap = Math.max(base, Math.round(rawCap));
        }

        if (n == 0 || effectiveConfig.stepMultiplier() <= 1.0 || base >= cap) {
            return Math.min(cap, base);
        }

        double scaled = (double) base * Math.pow(effectiveConfig.stepMultiplier(), n);
        if (!Double.isFinite(scaled) || scaled >= (double) cap) {
            return cap;
        }
        return Math.min(cap, Math.round(scaled));
    }

    /** Computes reroll cost in minor currency units, saturating to {@link Long#MAX_VALUE} on overflow. */
    public static long costMinor(RerollMode mode, Rarity currentRarity, int rerollCount, RerollConfig config) {
        RerollConfig effectiveConfig = config == null ? RerollConfig.defaults() : config;
        long coins = costCoins(mode, currentRarity, rerollCount, effectiveConfig);
        long scaleFactor = pow10(effectiveConfig.currencyScale());
        try {
            return Math.multiplyExact(coins, scaleFactor);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    /** Formats minor units into display text (e.g. {@code 1,500 コイン} or {@code 1,500.25 コイン}). */
    public static String formatMinor(long minor, int scale) {
        int clampedScale = Math.max(0, Math.min(4, scale));
        if (clampedScale == 0) {
            return formatCoins(minor);
        }
        BigDecimal decimal = BigDecimal.valueOf(minor, clampedScale);
        String pattern = "#,##0." + "#".repeat(clampedScale);
        DecimalFormat format = new DecimalFormat(pattern, US_SYMBOLS);
        return format.format(decimal) + " コイン";
    }

    /** Formats whole coin amounts (e.g. {@code 1,500 コイン}). */
    public static String formatCoins(long coins) {
        return String.format(Locale.US, "%,d コイン", coins);
    }

    /** Returns true when full reroll would risk overwriting an EPIC or LEGENDARY item. */
    public static boolean requiresHighRarityConfirm(RerollMode mode, Rarity currentRarity) {
        return mode == RerollMode.FULL && (currentRarity == Rarity.EPIC || currentRarity == Rarity.LEGENDARY);
    }

    private static long pow10(int scale) {
        int clamped = Math.max(0, Math.min(4, scale));
        long factor = 1L;
        for (int i = 0; i < clamped; i++) {
            factor *= 10L;
        }
        return factor;
    }
}
