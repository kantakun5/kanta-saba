package dev.fugu.life.activity;

import java.util.Locale;
import java.util.Set;

/**
 * Pure equipment/tool classification for blacksmith crafting rewards
 * (B-245b Slice 3). Only the craft result decides: material blocks such as
 * metal blocks, ingredients and intermediates never match an equipment
 * suffix/special, so they are excluded naturally.
 */
public final class LifeBlacksmithRules {

    /** Equipment crafting tiers (frozen amounts live in {@link LifeOtherJobsPricing}). */
    public enum Tier {
        BASIC, MID, HIGH
    }

    /** Maximum credited crafted items per crafting event (shift-click included). */
    public static final int MAX_CRAFT_COUNT = 16;

    public static final String ACTION_BASIC = "craft_equipment_basic";
    public static final String ACTION_MID = "craft_equipment_mid";
    public static final String ACTION_HIGH = "craft_equipment_high";

    private static final String[] EQUIPMENT_SUFFIXES = {
            "_SWORD", "_AXE", "_PICKAXE", "_SHOVEL", "_HOE",
            "_HELMET", "_CHESTPLATE", "_LEGGINGS", "_BOOTS"
    };

    private static final Set<String> EQUIPMENT_SPECIALS = Set.of(
            "SHIELD", "BOW", "CROSSBOW", "FISHING_ROD", "SHEARS", "FLINT_AND_STEEL",
            "CARROT_ON_A_STICK", "WARPED_FUNGUS_ON_A_STICK", "MACE", "TURTLE_HELMET");

    private LifeBlacksmithRules() {
    }

    private static String normalize(String value) {
        return value == null ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    /** Whether {@code resultMaterialName} is equipment / a tool. */
    public static boolean isEquipment(String resultMaterialName) {
        String normalized = normalize(resultMaterialName);
        if (normalized == null || normalized.isEmpty()) {
            return false;
        }
        if (EQUIPMENT_SPECIALS.contains(normalized)) {
            return true;
        }
        for (String suffix : EQUIPMENT_SUFFIXES) {
            if (normalized.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tier for an equipment result: {@code DIAMOND_}/{@code NETHERITE_}
     * prefixes are HIGH, {@code COPPER_}/{@code IRON_}/{@code GOLDEN_}/
     * {@code CHAINMAIL_} are MID, everything else equipment is BASIC.
     * Returns {@code null} for non-equipment.
     */
    public static Tier tierFor(String resultMaterialName) {
        String normalized = normalize(resultMaterialName);
        if (normalized == null || !isEquipment(normalized)) {
            return null;
        }
        if (normalized.startsWith("DIAMOND_") || normalized.startsWith("NETHERITE_")) {
            return Tier.HIGH;
        }
        if (normalized.startsWith("COPPER_") || normalized.startsWith("IRON_")
                || normalized.startsWith("GOLDEN_") || normalized.startsWith("CHAINMAIL_")) {
            return Tier.MID;
        }
        return Tier.BASIC;
    }

    /** Frozen action key for an equipment result, or {@code null} when not rewardable. */
    public static String actionKeyFor(String resultMaterialName) {
        Tier tier = tierFor(resultMaterialName);
        if (tier == null) {
            return null;
        }
        return switch (tier) {
            case BASIC -> ACTION_BASIC;
            case MID -> ACTION_MID;
            case HIGH -> ACTION_HIGH;
        };
    }

    /** Normal-click credited count: the result amount clamped to {@code 0..16}. */
    public static int normalCraftCount(int resultAmount) {
        if (resultAmount <= 0) {
            return 0;
        }
        return Math.min(resultAmount, MAX_CRAFT_COUNT);
    }

    /**
     * Shift-click credited count, bounded by both the crafting matrix and
     * the space available for the result in the inventory.
     * {@code matrixNonEmptyAmounts} holds the amounts of the non-empty
     * matrix stacks only; {@code freeCapacityItems} is the total number of
     * result items that fit (empty slots plus the free space in existing
     * stacks of the same material). The credited actions are
     * {@code min(minStack, freeCapacityItems / resultAmount)} and the count
     * is {@code min(16, actions * resultAmount)}. A null/empty matrix, any
     * non-positive matrix amount, a non-positive result amount or a
     * non-positive free capacity credits 0.
     */
    public static int shiftCraftCount(int[] matrixNonEmptyAmounts, int resultAmount,
                                      int freeCapacityItems) {
        if (matrixNonEmptyAmounts == null || matrixNonEmptyAmounts.length == 0
                || resultAmount <= 0 || freeCapacityItems <= 0) {
            return 0;
        }
        int minStack = Integer.MAX_VALUE;
        for (int amount : matrixNonEmptyAmounts) {
            if (amount <= 0) {
                return 0;
            }
            if (amount < minStack) {
                minStack = amount;
            }
        }
        int actions = Math.min(minStack, freeCapacityItems / resultAmount);
        if (actions <= 0) {
            return 0;
        }
        long crafted = (long) actions * (long) resultAmount;
        return (int) Math.min(crafted, (long) MAX_CRAFT_COUNT);
    }
}
