package dev.fugu.fishing;

import java.util.Locale;
import org.bukkit.World;

/**
 * Ecological habitat buckets resolved from dimension, biome, altitude, and sky light.
 */
public enum FishHabitat {
    RIVER("川・水辺"),
    OCEAN("海"),
    WARM_OCEAN("暖かい海"),
    COLD_OCEAN("冷たい海"),
    SWAMP("沼地"),
    JUNGLE("ジャングル"),
    FROZEN("氷原"),
    CAVE("洞窟・地底"),
    NETHER_LAVA("ネザー溶岩"),
    END_WATER("エンド水辺");

    private final String jaLabel;

    FishHabitat(String jaLabel) {
        this.jaLabel = jaLabel;
    }

    public String jaLabel() {
        return jaLabel;
    }

    /**
     * Resolves habitat with priority: Nether -> End -> Cave -> Biome mapping -> River fallback.
     */
    public static FishHabitat resolve(
            World.Environment environment, String biomeName, int blockY, int skyLight) {
        if (environment == World.Environment.NETHER) {
            return NETHER_LAVA;
        }
        if (environment == World.Environment.THE_END) {
            return END_WATER;
        }

        String biome = normalizeBiome(biomeName);
        if ((blockY <= 48 && skyLight <= 2)
                || biome.equals("LUSH_CAVES")
                || biome.equals("DRIPSTONE_CAVES")
                || biome.equals("DEEP_DARK")) {
            return CAVE;
        }

        if (biome.equals("WARM_OCEAN")
                || biome.equals("LUKEWARM_OCEAN")
                || biome.equals("DEEP_LUKEWARM_OCEAN")) {
            return WARM_OCEAN;
        }
        if (biome.equals("COLD_OCEAN")
                || biome.equals("DEEP_COLD_OCEAN")
                || biome.equals("FROZEN_OCEAN")
                || biome.equals("DEEP_FROZEN_OCEAN")) {
            return COLD_OCEAN;
        }
        if (biome.equals("SWAMP") || biome.equals("MANGROVE_SWAMP")) {
            return SWAMP;
        }
        if (biome.equals("JUNGLE")
                || biome.equals("BAMBOO_JUNGLE")
                || biome.equals("SPARSE_JUNGLE")) {
            return JUNGLE;
        }
        if (biome.startsWith("SNOWY_")
                || biome.startsWith("ICE_")
                || biome.equals("FROZEN_RIVER")
                || biome.equals("FROZEN_PEAKS")
                || biome.equals("GROVE")
                || biome.equals("JAGGED_PEAKS")) {
            return FROZEN;
        }
        if (biome.equals("RIVER")) {
            return RIVER;
        }
        if (biome.contains("OCEAN") || biome.equals("BEACH")) {
            return OCEAN;
        }
        return RIVER;
    }

    private static String normalizeBiome(String biomeName) {
        if (biomeName == null || biomeName.isBlank()) {
            return "";
        }
        String s = biomeName.trim().toUpperCase(Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        return s.replace('-', '_');
    }
}
