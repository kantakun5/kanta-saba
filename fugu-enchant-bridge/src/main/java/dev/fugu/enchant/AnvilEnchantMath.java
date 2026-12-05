package dev.fugu.enchant;

import org.bukkit.GameMode;

/** Pure offline-testable math for anvil level merging and repair-cost relaxation. */
final class AnvilEnchantMath {
    static final int MAX_REPAIR_COST = 39;
    static final int VANILLA_TOO_EXPENSIVE = 40;

    private AnvilEnchantMath() {}

    static int mergeAnvilLevel(int vanillaResultLv, int firstTrueLv, int secondTrueLv) {
        return Math.max(
                Math.max(0, vanillaResultLv),
                Math.max(Math.max(0, firstTrueLv), Math.max(0, secondTrueLv)));
    }

    static int relaxedRepairCost(int cost) {
        if (cost <= 0) {
            return cost;
        }
        return Math.min(MAX_REPAIR_COST, Math.max(1, cost));
    }

    static int combineBindingRemaining(int firstRemaining, int secondRemaining, int resultRequired) {
        int best = Math.max(Math.max(0, firstRemaining), Math.max(0, secondRemaining));
        if (resultRequired <= 0) {
            return best;
        }
        return Math.min(best, resultRequired);
    }

    static int combineInfinityUsed(int firstUsed, int secondUsed) {
        return Math.max(Math.max(0, firstUsed), Math.max(0, secondUsed));
    }

    /** Enforces vanilla's >=40 level cap when neither input has over-vanilla/true-level enchants. */
    static boolean shouldEnforceVanillaCap(
            boolean hasHighEnchant, int repairCost, GameMode gameMode) {
        return !hasHighEnchant
                && repairCost >= VANILLA_TOO_EXPENSIVE
                && gameMode != GameMode.CREATIVE;
    }
}
