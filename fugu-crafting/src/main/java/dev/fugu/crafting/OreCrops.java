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

    // MELON and PUMPKIN are excluded: single-block crops can be player-placed and broken
    // immediately (even after piston moves), so LUCK must not trigger on them (ECO-C06).
    private static final Set<String> CROPS =
            Set.of(
                    "WHEAT",
                    "CARROTS",
                    "POTATOES",
                    "BEETROOTS",
                    "NETHER_WART",
                    "COCOA",
                    "SWEET_BERRY_BUSH",
                    "TORCHFLOWER_CROP",
                    "PITCHER_CROP");

    // Ageable crops whose harvested item shares the block material name (safe because immature
    // stages are blocked before luckCandidates is evaluated).
    private static final Set<String> SAME_NAME_AGEABLE_CROPS =
            Set.of("WHEAT", "NETHER_WART");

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

    static boolean allowsSameDrop(String block) {
        return SAME_NAME_AGEABLE_CROPS.contains(normalize(block));
    }

    static boolean isMatureAge(int age, int maximumAge) {
        return maximumAge > 0 && age >= maximumAge;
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
