package dev.fugu.villager;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Locale;
import org.bukkit.Material;

/** Buyback math: Oracle/listed sell spread + enchant/craft-affix bonus (major × 10^scale). */
public final class TraderBuybackMath {
    /** Default minimum unit base buyback price (major coins) eligible for craft-affix bonus. */
    public static final double DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR = 10.0;

    /** Default Craft Affix v2 buyback bonus rates (bps); Craft Lv5 E[affix] = 72,000 / 1,030,000 (~6.99%). */
    public static final int DEFAULT_CRAFT_AFFIX_BPS_COMMON = 0;
    public static final int DEFAULT_CRAFT_AFFIX_BPS_UNCOMMON = 400;
    public static final int DEFAULT_CRAFT_AFFIX_BPS_RARE = 1000;
    public static final int DEFAULT_CRAFT_AFFIX_BPS_EPIC = 2000;
    public static final int DEFAULT_CRAFT_AFFIX_BPS_LEGENDARY = 4000;

    /** Default Craft Affix v2 per-item bonus caps in major coins. */
    public static final int DEFAULT_CRAFT_AFFIX_CAP_COMMON = 0;
    public static final int DEFAULT_CRAFT_AFFIX_CAP_UNCOMMON = 40;
    public static final int DEFAULT_CRAFT_AFFIX_CAP_RARE = 150;
    public static final int DEFAULT_CRAFT_AFFIX_CAP_EPIC = 500;
    public static final int DEFAULT_CRAFT_AFFIX_CAP_LEGENDARY = 1200;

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

    /**
     * Converts a non-negative major-coin threshold into minor units (scale {@code 0..18}),
     * saturating to {@link Long#MAX_VALUE} on overflow.
     */
    public static long minBaseMajorToMinor(double minBaseMajor, int scale) {
        if (!Double.isFinite(minBaseMajor) || minBaseMajor <= 0.0 || scale < 0) {
            return 0L;
        }
        BigDecimal scaled =
                BigDecimal.valueOf(minBaseMajor)
                        .movePointRight(Math.min(scale, 18))
                        .setScale(0, RoundingMode.HALF_UP);
        if (scaled.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) >= 0) {
            return Long.MAX_VALUE;
        }
        return Math.max(0L, scaled.longValueExact());
    }

    /** Wooden, stone, and multi-step crossbow gear are always excluded from Craft Affix v2 buyback bonuses. */
    public static boolean isExcludedAffixMaterial(Material material) {
        return material != null && isExcludedAffixMaterialName(material.name());
    }

    public static boolean isExcludedAffixMaterialName(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return false;
        }
        String upper = materialName.trim().toUpperCase(Locale.ROOT);
        int colon = upper.lastIndexOf(':');
        if (colon >= 0) {
            upper = upper.substring(colon + 1);
        }
        return upper.startsWith("WOODEN_") || upper.startsWith("STONE_") || "CROSSBOW".equals(upper);
    }

    /**
     * Returns {@code true} when {@code material} and its unit base buyback price {@code
     * baseUnitMinor} qualify under default anti-arbitrage rules (scale=2, {@value
     * #DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR} coins floor, non-wooden/non-stone/non-crossbow).
     */
    public static boolean isEligibleForAffixBonus(Material material, long baseUnitMinor) {
        return isEligibleForAffixBonus(
                material,
                baseUnitMinor,
                minBaseMajorToMinor(DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR, 2));
    }

    /**
     * Returns {@code true} when {@code material} is not excluded ({@code WOODEN_*} / {@code
     * STONE_*} / {@code CROSSBOW}) and {@code baseUnitMinor >= minBaseMinor} (with {@code
     * baseUnitMinor > 0}).
     */
    public static boolean isEligibleForAffixBonus(
            Material material, long baseUnitMinor, long minBaseMinor) {
        if (baseUnitMinor <= 0L) {
            return false;
        }
        if (isExcludedAffixMaterial(material)) {
            return false;
        }
        return minBaseMinor <= 0L || baseUnitMinor >= minBaseMinor;
    }

    /**
     * Eligibility-checked Craft Affix v2 bonus: returns {@code 0L} for excluded
     * wooden/stone/crossbow gear or items whose unit base buyback falls below {@code minBaseMinor}.
     */
    public static long craftAffixBonusMinor(
            Material material,
            long unitBaseSellMinor,
            String rarity,
            int bonusBps,
            int capMajor,
            long minBaseMinor,
            int scale) {
        if (!isEligibleForAffixBonus(material, unitBaseSellMinor, minBaseMinor)) {
            return 0L;
        }
        return craftAffixBonusMinor(unitBaseSellMinor, rarity, bonusBps, capMajor, scale);
    }

    /**
     * Craft Affix v2 bonus in minor units: {@code floor(unitBaseSellMinor * min(10000, bonusBps) /
     * 10000)}, optionally clamped to {@code capMajor * 10^scale} when {@code capMajor >= 0}.
     */
    public static long craftAffixBonusMinor(
            long unitBaseSellMinor, String rarity, int bonusBps, int capMajor, int scale) {
        if (unitBaseSellMinor <= 0L
                || rarity == null
                || rarity.isBlank()
                || bonusBps <= 0
                || scale < 0) {
            return 0L;
        }
        int clampedBps = Math.min(10_000, bonusBps);
        long raw =
                BigInteger.valueOf(unitBaseSellMinor)
                        .multiply(BigInteger.valueOf(clampedBps))
                        .divide(BigInteger.valueOf(10_000L))
                        .longValueExact();
        if (capMajor >= 0) {
            long capMinor = Math.multiplyExact((long) capMajor, pow10(scale));
            if (raw > capMinor) {
                raw = capMinor;
            }
        }
        return Math.max(0L, raw);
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
