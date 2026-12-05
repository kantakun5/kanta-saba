package dev.fugu.enchant;

import java.util.EnumSet;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.Tag;

/** Blocks where vanilla/Bridge Fortune extra drops apply (SEA_PICKLE excluded). */
public final class VanillaFortuneBlocks {
    private static final Set<Material> BLOCKS =
            EnumSet.of(
                    Material.COAL_ORE,
                    Material.DEEPSLATE_COAL_ORE,
                    Material.DIAMOND_ORE,
                    Material.DEEPSLATE_DIAMOND_ORE,
                    Material.EMERALD_ORE,
                    Material.DEEPSLATE_EMERALD_ORE,
                    Material.LAPIS_ORE,
                    Material.DEEPSLATE_LAPIS_ORE,
                    Material.REDSTONE_ORE,
                    Material.DEEPSLATE_REDSTONE_ORE,
                    Material.COPPER_ORE,
                    Material.DEEPSLATE_COPPER_ORE,
                    Material.NETHER_GOLD_ORE,
                    Material.NETHER_QUARTZ_ORE,
                    Material.AMETHYST_CLUSTER,
                    Material.LARGE_AMETHYST_BUD,
                    Material.MEDIUM_AMETHYST_BUD,
                    Material.SMALL_AMETHYST_BUD,
                    Material.GLOWSTONE,
                    Material.MELON,
                    Material.SWEET_BERRY_BUSH,
                    Material.WHEAT,
                    Material.CARROTS,
                    Material.POTATOES,
                    Material.BEETROOTS,
                    Material.COCOA);

    private VanillaFortuneBlocks() {}

    public static boolean affects(Material type) {
        if (FortuneRules.isAir(type) || type == Material.SEA_PICKLE) {
            return false;
        }
        if (BLOCKS.contains(type)) {
            return true;
        }
        try {
            return Tag.LEAVES.isTagged(type);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
