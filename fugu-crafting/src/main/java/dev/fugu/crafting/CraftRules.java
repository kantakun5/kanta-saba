package dev.fugu.crafting;

import java.util.List;
import java.util.Locale;

/** Pure recipe classification and click-outcome checks for crafting affixes and XP. */
final class CraftRules {
    enum SpecialRecipe {
        NONE,
        LEATHER_DYE,
        REPAIR
    }

    record MatrixInput(String material, AffixRecord affix) {}

    record SpecialDecision(SpecialRecipe kind, AffixRecord preservedAffix) {}

    record SlotState(String type, int amount) {
        boolean isEmpty() {
            return type == null || type.isBlank() || "AIR".equalsIgnoreCase(type) || amount <= 0;
        }
    }

    private CraftRules() {}

    static SpecialDecision classifyRecipe(String resultMaterial, List<MatrixInput> matrix) {
        String result = normalizeMaterial(resultMaterial);
        if (result.isEmpty() || matrix == null || matrix.isEmpty()) {
            return new SpecialDecision(SpecialRecipe.NONE, null);
        }
        int nonEmptyCount = 0;
        int matchingCount = 0;
        int dyeCount = 0;
        int otherCount = 0;
        AffixRecord firstMatchingAffix = null;
        AffixRecord secondMatchingAffix = null;
        for (MatrixInput input : matrix) {
            if (input == null) {
                continue;
            }
            String mat = normalizeMaterial(input.material());
            if (mat.isEmpty() || "AIR".equals(mat)) {
                continue;
            }
            nonEmptyCount++;
            if (mat.equals(result)) {
                matchingCount++;
                if (matchingCount == 1) {
                    firstMatchingAffix = input.affix();
                } else if (matchingCount == 2) {
                    secondMatchingAffix = input.affix();
                }
            } else if (mat.endsWith("_DYE")) {
                dyeCount++;
            } else {
                otherCount++;
            }
        }
        if (isLeatherArmor(result) && matchingCount == 1 && dyeCount >= 1 && otherCount == 0) {
            return new SpecialDecision(SpecialRecipe.LEATHER_DYE, firstMatchingAffix);
        }
        if (GearKind.fromMaterialName(result).craftTarget() && nonEmptyCount == 2 && matchingCount == 2) {
            return new SpecialDecision(
                    SpecialRecipe.REPAIR,
                    PreserveChoice.bestForRepair(firstMatchingAffix, secondMatchingAffix));
        }
        return new SpecialDecision(SpecialRecipe.NONE, null);
    }

    static int craftedCount(
            boolean cancelled,
            String clickType,
            String inventoryAction,
            String resultType,
            int resultAmount,
            int resultMaxStackSize,
            SlotState cursor,
            SlotState targetSlot,
            int emptyStorageSlots,
            int possibleCrafts) {
        if (cancelled || possibleCrafts <= 0 || resultAmount <= 0 || resultMaxStackSize <= 0) {
            return 0;
        }
        String normalizedResult = normalizeMaterial(resultType);
        if (normalizedResult.isEmpty() || "AIR".equals(normalizedResult)) {
            return 0;
        }
        String action = normalizeToken(inventoryAction);
        if ("NOTHING".equals(action) || "COLLECT_TO_CURSOR".equals(action)) {
            return 0;
        }
        String click = normalizeToken(clickType);
        if ("DOUBLE_CLICK".equals(click)) {
            return 0;
        }
        if ("SHIFT_LEFT".equals(click) || "SHIFT_RIGHT".equals(click)) {
            int actions = ShiftCraft.actionsThatFit(possibleCrafts, resultAmount, emptyStorageSlots);
            return actions * resultAmount;
        }
        if ("LEFT".equals(click) || "RIGHT".equals(click)) {
            if (cursor == null || cursor.isEmpty()) {
                return resultAmount;
            }
            if (resultMaxStackSize <= 1) {
                return 0;
            }
            if (normalizeMaterial(cursor.type()).equals(normalizedResult)
                    && cursor.amount() + resultAmount <= resultMaxStackSize) {
                return resultAmount;
            }
            return 0;
        }
        if ("NUMBER_KEY".equals(click) || "SWAP_OFFHAND".equals(click)) {
            return (targetSlot == null || targetSlot.isEmpty()) ? resultAmount : 0;
        }
        if ("DROP".equals(click) || "CONTROL_DROP".equals(click)) {
            return (cursor == null || cursor.isEmpty()) ? resultAmount : 0;
        }
        return 0;
    }

    private static boolean isLeatherArmor(String material) {
        return "LEATHER_HELMET".equals(material)
                || "LEATHER_CHESTPLATE".equals(material)
                || "LEATHER_LEGGINGS".equals(material)
                || "LEATHER_BOOTS".equals(material)
                || "LEATHER_HORSE_ARMOR".equals(material);
    }

    private static String normalizeMaterial(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        int colon = raw.lastIndexOf(':');
        String bare = colon >= 0 ? raw.substring(colon + 1) : raw;
        return bare.trim().toUpperCase(Locale.ROOT);
    }

    private static String normalizeToken(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }
}
