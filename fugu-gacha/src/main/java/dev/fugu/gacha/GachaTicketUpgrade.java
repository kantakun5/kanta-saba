package dev.fugu.gacha;

import java.util.Optional;
import org.bukkit.inventory.ItemStack;

/**
 * Craft 9 same-rarity tickets → 1 next tier (crafting table 3×3). Ladder matches fishing /
 * level bands: Dirt → Poteto → Common → … → かんたもりもり (no further).
 */
public final class GachaTicketUpgrade {
    public static final int INPUT_COUNT = 9;

    private GachaTicketUpgrade() {}

    /** Previous rarity before {@code from}, or empty at the bottom (DIRT). */
    public static Optional<GachaTicketItems.Rarity> previous(GachaTicketItems.Rarity from) {
        if (from == null) {
            return Optional.empty();
        }
        return switch (from) {
            case DIRT -> Optional.empty();
            case POTETO -> Optional.of(GachaTicketItems.Rarity.DIRT);
            case COMMON -> Optional.of(GachaTicketItems.Rarity.POTETO);
            case UNCOMMON -> Optional.of(GachaTicketItems.Rarity.COMMON);
            case RARE -> Optional.of(GachaTicketItems.Rarity.UNCOMMON);
            case EPIC -> Optional.of(GachaTicketItems.Rarity.RARE);
            case ULTIMATE -> Optional.of(GachaTicketItems.Rarity.EPIC);
            case LEGENDARY -> Optional.of(GachaTicketItems.Rarity.ULTIMATE);
            case GODLIKE -> Optional.of(GachaTicketItems.Rarity.LEGENDARY);
            case MORIMORI -> Optional.of(GachaTicketItems.Rarity.GODLIKE);
            case GOKUJO -> Optional.of(GachaTicketItems.Rarity.MORIMORI);
        };
    }

    /**
     * If the matrix holds exactly one ticket and that tier has a lower step, returns that lower
     * rarity (craft 1 → 9). Mixed / empty / dirt → empty.
     */
    public static Optional<GachaTicketItems.Rarity> downgradeFromMatrix(ItemStack[] matrix) {
        return singleInputRarity(matrix).flatMap(GachaTicketUpgrade::previous);
    }

    /** Exactly one gacha ticket in the 3×3 grid (any slot). */
    public static Optional<GachaTicketItems.Rarity> singleInputRarity(ItemStack[] matrix) {
        if (matrix == null) {
            return Optional.empty();
        }
        GachaTicketItems.Rarity found = null;
        int count = 0;
        for (ItemStack stack : matrix) {
            if (stack == null || GachaTicketPdc.isAirType(stack.getType()) || stack.getAmount() < 1) {
                continue;
            }
            count++;
            if (count > 1) {
                return Optional.empty();
            }
            Optional<GachaTicketItems.Rarity> rarity =
                    GachaTicketPdc.readRarityName(stack).flatMap(GachaTicketItems.Rarity::parse);
            if (rarity.isEmpty()) {
                return Optional.empty();
            }
            found = rarity.get();
        }
        if (count != 1) {
            return Optional.empty();
        }
        return Optional.ofNullable(found);
    }

    /** Next rarity after {@code from}, or empty at the top (GOKUJO). */
    public static Optional<GachaTicketItems.Rarity> next(GachaTicketItems.Rarity from) {
        if (from == null) {
            return Optional.empty();
        }
        return switch (from) {
            case DIRT -> Optional.of(GachaTicketItems.Rarity.POTETO);
            case POTETO -> Optional.of(GachaTicketItems.Rarity.COMMON);
            case COMMON -> Optional.of(GachaTicketItems.Rarity.UNCOMMON);
            case UNCOMMON -> Optional.of(GachaTicketItems.Rarity.RARE);
            case RARE -> Optional.of(GachaTicketItems.Rarity.EPIC);
            case EPIC -> Optional.of(GachaTicketItems.Rarity.ULTIMATE);
            case ULTIMATE -> Optional.of(GachaTicketItems.Rarity.LEGENDARY);
            case LEGENDARY -> Optional.of(GachaTicketItems.Rarity.GODLIKE);
            case GODLIKE -> Optional.of(GachaTicketItems.Rarity.MORIMORI);
            case MORIMORI -> Optional.of(GachaTicketItems.Rarity.GOKUJO);
            case GOKUJO -> Optional.empty();
        };
    }

    /**
     * If the first 9 matrix slots are all tickets of the same rarity and that rarity has a next
     * tier, returns that next rarity. Otherwise empty (plain paper, mixed, incomplete, top tier).
     */
    public static Optional<GachaTicketItems.Rarity> resultFromMatrix(ItemStack[] matrix) {
        return uniformInputRarity(matrix).flatMap(GachaTicketUpgrade::next);
    }

    /** Same-rarity ticket in all 9 slots, or empty. */
    public static Optional<GachaTicketItems.Rarity> uniformInputRarity(ItemStack[] matrix) {
        if (matrix == null || matrix.length < INPUT_COUNT) {
            return Optional.empty();
        }
        GachaTicketItems.Rarity found = null;
        for (int i = 0; i < INPUT_COUNT; i++) {
            ItemStack stack = matrix[i];
            if (stack == null || GachaTicketPdc.isAirType(stack.getType()) || stack.getAmount() < 1) {
                return Optional.empty();
            }
            Optional<GachaTicketItems.Rarity> rarity =
                    GachaTicketPdc.readRarityName(stack).flatMap(GachaTicketItems.Rarity::parse);
            if (rarity.isEmpty()) {
                return Optional.empty();
            }
            if (found == null) {
                found = rarity.get();
            } else if (found != rarity.get()) {
                return Optional.empty();
            }
        }
        return Optional.ofNullable(found);
    }

    /** Minimum stack count across all 9 upgrade inputs, or 0 if matrix is invalid. */
    public static int maxUpgradeCrafts(ItemStack[] matrix) {
        if (resultFromMatrix(matrix).isEmpty()) {
            return 0;
        }
        int[] counts = new int[INPUT_COUNT];
        for (int i = 0; i < INPUT_COUNT; i++) {
            counts[i] = matrix[i].getAmount();
        }
        return maxUniformCrafts(counts);
    }

    /** Input stack count for the single downgrade input, or 0 if matrix is invalid. */
    public static int maxDowngradeCrafts(ItemStack[] matrix) {
        if (downgradeFromMatrix(matrix).isEmpty() || matrix == null) {
            return 0;
        }
        for (ItemStack stack : matrix) {
            if (stack != null && !stack.getType().isAir() && stack.getAmount() >= 1) {
                return stack.getAmount();
            }
        }
        return 0;
    }

    static int maxUniformCrafts(int[] slotAmounts) {
        if (slotAmounts == null || slotAmounts.length < INPUT_COUNT) {
            return 0;
        }
        int min = Integer.MAX_VALUE;
        for (int i = 0; i < INPUT_COUNT; i++) {
            if (slotAmounts[i] <= 0) {
                return 0;
            }
            if (slotAmounts[i] < min) {
                min = slotAmounts[i];
            }
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    /**
     * Computes actual craft operations completed by Bukkit for this click.
     * Returns 0 when shift-click inventory space is insufficient or single-click target is blocked.
     */
    static int actualCraftCount(
            int maxMatrixCrafts,
            int outputPerCraft,
            int availableInventoryCapacity,
            boolean shiftClick,
            boolean canSingleOutput) {
        if (maxMatrixCrafts <= 0 || outputPerCraft <= 0) {
            return 0;
        }
        if (shiftClick) {
            int capacityCrafts = Math.max(0, availableInventoryCapacity) / outputPerCraft;
            return Math.min(maxMatrixCrafts, capacityCrafts);
        }
        return canSingleOutput ? 1 : 0;
    }
}
