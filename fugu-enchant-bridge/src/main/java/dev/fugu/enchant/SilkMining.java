package dev.fugu.enchant;

import java.util.EnumSet;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;

/** Silk Touch Bridge helpers: chest-loot proc chance and eligible natural block rules. */
public final class SilkMining {
    private static final Set<Material> DISALLOWED_CHEST_PROC_BLOCKS =
            EnumSet.of(
                    Material.WATER,
                    Material.LAVA,
                    Material.BEDROCK,
                    Material.BARRIER,
                    Material.FROSTED_ICE,
                    Material.SNOW,
                    Material.POWDER_SNOW,
                    Material.BAMBOO,
                    Material.BAMBOO_SAPLING,
                    Material.CACTUS,
                    Material.SUGAR_CANE,
                    Material.KELP,
                    Material.KELP_PLANT,
                    Material.CHORUS_PLANT,
                    Material.CHORUS_FLOWER,
                    Material.NETHER_WART,
                    Material.WHEAT,
                    Material.CARROTS,
                    Material.POTATOES,
                    Material.BEETROOTS,
                    Material.COCOA,
                    Material.SWEET_BERRY_BUSH,
                    Material.SEA_PICKLE,
                    Material.MELON_STEM,
                    Material.PUMPKIN_STEM,
                    Material.ATTACHED_MELON_STEM,
                    Material.ATTACHED_PUMPKIN_STEM,
                    Material.TORCHFLOWER_CROP,
                    Material.PITCHER_CROP,
                    Material.GLOW_LICHEN,
                    Material.VINE,
                    Material.TWISTING_VINES,
                    Material.WEEPING_VINES,
                    Material.CAVE_VINES,
                    Material.CAVE_VINES_PLANT,
                    Material.FIRE,
                    Material.SOUL_FIRE);

    private SilkMining() {}

    /**
     * Chance to run overworld chest ticket lottery. Linear: Lv100 → 0.01% ({@code 0.0001}), Lv2048
     * → 0.2048%.
     */
    public static double chestProcChance(int soft) {
        if (soft <= 0) {
            return 0.0;
        }
        return soft * 0.000001;
    }

    /** Same as {@link #chestProcChance(int)} in percent units (Lv100 → 0.01, Lv2048 → 0.2048). */
    public static double chestProcChancePercent(int soft) {
        return chestProcChance(soft) * 100.0;
    }

    /**
     * Natural blocks eligible for Silk Touch gacha chest rolls (never player-placed, never crops,
     * frosted ice, bedrock, or instant-break zero-hardness blocks).
     */
    public static boolean isEligibleChestProcBlock(
            Material type, BlockData data, boolean playerPlaced) {
        if (playerPlaced) {
            return false;
        }
        return isEligibleChestProcBlock(type, data instanceof Ageable);
    }

    static boolean isEligibleChestProcBlock(Material type, boolean isAgeableData) {
        if (FortuneRules.isAir(type)) {
            return false;
        }
        if (isAgeableData || DISALLOWED_CHEST_PROC_BLOCKS.contains(type)) {
            return false;
        }
        return safePositiveHardness(type);
    }

    private static boolean safePositiveHardness(Material type) {
        if (Bukkit.getServer() == null) {
            return true;
        }
        try {
            return type.getHardness() > 0.0f;
        } catch (Throwable ignored) {
            return true;
        }
    }
}
