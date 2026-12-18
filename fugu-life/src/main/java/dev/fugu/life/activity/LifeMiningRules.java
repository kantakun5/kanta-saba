package dev.fugu.life.activity;

import java.util.Locale;
import java.util.Map;

/**
 * Pure Bukkit-independent material classification for miner activity recording
 * (B-245b Slice 1, frozen design section 3.2.2 amounts live in
 * {@link LifeMiningPricing}). Input is a Bukkit {@code Material} name such as
 * {@code "STONE"}; surrounding whitespace is trimmed and the name is normalised
 * to upper case before an exact-match lookup. Anything outside the frozen
 * mapping (including {@code null}) yields {@code null} and is never rewardable.
 */
public final class LifeMiningRules {

    private static final Map<String, String> ACTION_KEY_BY_MATERIAL = Map.ofEntries(
            Map.entry("STONE", "miner_stone"),
            Map.entry("DEEPSLATE", "miner_stone"),
            Map.entry("TUFF", "miner_stone"),
            Map.entry("BLACKSTONE", "miner_stone"),
            Map.entry("DIRT", "miner_dirt"),
            Map.entry("GRASS_BLOCK", "miner_dirt"),
            Map.entry("SAND", "miner_dirt"),
            Map.entry("GRAVEL", "miner_dirt"),
            Map.entry("CLAY", "miner_dirt"),
            Map.entry("COAL_ORE", "miner_ore_basic"),
            Map.entry("DEEPSLATE_COAL_ORE", "miner_ore_basic"),
            Map.entry("COPPER_ORE", "miner_ore_basic"),
            Map.entry("DEEPSLATE_COPPER_ORE", "miner_ore_basic"),
            Map.entry("IRON_ORE", "miner_ore_basic"),
            Map.entry("DEEPSLATE_IRON_ORE", "miner_ore_basic"),
            Map.entry("NETHER_QUARTZ_ORE", "miner_ore_basic"),
            Map.entry("GOLD_ORE", "miner_ore_mid"),
            Map.entry("DEEPSLATE_GOLD_ORE", "miner_ore_mid"),
            Map.entry("NETHER_GOLD_ORE", "miner_ore_mid"),
            Map.entry("REDSTONE_ORE", "miner_ore_mid"),
            Map.entry("DEEPSLATE_REDSTONE_ORE", "miner_ore_mid"),
            Map.entry("LAPIS_ORE", "miner_ore_mid"),
            Map.entry("DEEPSLATE_LAPIS_ORE", "miner_ore_mid"),
            Map.entry("DIAMOND_ORE", "miner_diamond"),
            Map.entry("DEEPSLATE_DIAMOND_ORE", "miner_diamond"),
            Map.entry("EMERALD_ORE", "miner_emerald"),
            Map.entry("DEEPSLATE_EMERALD_ORE", "miner_emerald"),
            Map.entry("ANCIENT_DEBRIS", "miner_ancient_debris"));

    private LifeMiningRules() {
    }

    /** Returns the frozen action key for {@code materialName}, or {@code null} when not rewardable. */
    public static String actionKeyFor(String materialName) {
        if (materialName == null) {
            return null;
        }
        String normalized = materialName.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return null;
        }
        return ACTION_KEY_BY_MATERIAL.get(normalized);
    }

    /** Whether {@code materialName} maps to a rewardable mining action key. */
    public static boolean isRewardable(String materialName) {
        return actionKeyFor(materialName) != null;
    }
}
