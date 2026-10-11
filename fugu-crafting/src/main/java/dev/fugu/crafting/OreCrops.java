package dev.fugu.crafting;

import java.util.Locale;
import java.util.Set;

final class OreCrops {
    private static final Set<String> ORES =
            Set.of(
                    "COAL_ORE",
                    "DEEPSLATE_COAL_ORE",
                    "IRON_ORE",
                    "DEEPSLATE_IRON_ORE",
                    "COPPER_ORE",
                    "DEEPSLATE_COPPER_ORE",
                    "GOLD_ORE",
                    "DEEPSLATE_GOLD_ORE",
                    "REDSTONE_ORE",
                    "DEEPSLATE_REDSTONE_ORE",
                    "EMERALD_ORE",
                    "DEEPSLATE_EMERALD_ORE",
                    "LAPIS_ORE",
                    "DEEPSLATE_LAPIS_ORE",
                    "DIAMOND_ORE",
                    "DEEPSLATE_DIAMOND_ORE",
                    "NETHER_GOLD_ORE",
                    "NETHER_QUARTZ_ORE");

    private static final Set<String> CROPS =
            Set.of(
                    "WHEAT",
                    "CARROTS",
                    "POTATOES",
                    "BEETROOTS",
                    "NETHER_WART",
                    "COCOA",
                    "SWEET_BERRY_BUSH",
                    "MELON",
                    "PUMPKIN",
                    "TORCHFLOWER_CROP",
                    "PITCHER_CROP");

    private OreCrops() {}

    static boolean isOre(String block) {
        return ORES.contains(normalize(block));
    }

    static boolean isCrop(String block) {
        return CROPS.contains(normalize(block));
    }

    static boolean luckTarget(String block) {
        return isOre(block) || isCrop(block);
    }

    static boolean same(String left, String right) {
        return normalize(left).equals(normalize(right));
    }

    static String normalize(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        int colon = name.lastIndexOf(':');
        String bare = colon >= 0 ? name.substring(colon + 1) : name;
        return bare.trim().toUpperCase(Locale.ROOT);
    }
}
