package dev.fugu.enchant;

import java.util.Locale;
import java.util.Map;

/** Pure merge/cap math for craft enchant transfer (max-level inheritance, no additive stacking). */
final class CraftEnchantMath {
    static final int MAX_TRANSFER_LEVEL = 1_000_000;

    private CraftEnchantMath() {}

    /**
     * Records the highest level seen for {@code key} across ingredients.
     * Same-enchant ingredients do not add together (prevents exponential craft amplification).
     */
    static void mergeMax(Map<String, Integer> levels, String key, int level) {
        if (levels == null || key == null || key.isBlank() || level <= 0) {
            return;
        }
        String canonical = key.toLowerCase(Locale.ROOT);
        int clamped = clampTransferLevel(level);
        levels.merge(canonical, clamped, Math::max);
    }

    /** @deprecated Use {@link #mergeMax(Map, String, int)}. Kept for call-site compatibility. */
    @Deprecated
    static void add(Map<String, Integer> levels, String key, int level) {
        mergeMax(levels, key, level);
    }

    /** Combines a base recipe enchant level with an ingredient enchant level via max, clamped. */
    static int combineLevel(int baseLevel, int ingredientLevel) {
        int safeBase = clampTransferLevel(baseLevel);
        int safeIng = clampTransferLevel(ingredientLevel);
        return Math.max(safeBase, safeIng);
    }

    static int clampTransferLevel(int level) {
        if (level <= 0) {
            return 0;
        }
        return Math.min(MAX_TRANSFER_LEVEL, level);
    }

    static int vanillaStore(int trueLevel) {
        return Math.max(1, Math.min(EnchantTrueLevels.VANILLA_STORE_CAP, trueLevel));
    }

    /**
     * Computes repaired remaining durability from two ingredients' real remaining durability pools,
     * adding vanilla's 5% base bonus and clamping to {@code targetMax}.
     */
    static int repairRemaining(int rem1, int rem2, int baseMax, int targetMax) {
        if (targetMax <= 0) {
            return 0;
        }
        int safeBase = Math.max(0, baseMax);
        int bonus = (int) Math.floor(safeBase * 0.05);
        long sum = (long) Math.max(0, rem1) + (long) Math.max(0, rem2) + (long) bonus;
        return (int) Math.min(targetMax, Math.max(0L, sum));
    }

    /** Combines Infinity used counts across repaired/crafted ingredients so uses cannot reset. */
    static int combineInfinityUsed(int used1, int used2) {
        long sum = (long) Math.max(0, used1) + (long) Math.max(0, used2);
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }
}
