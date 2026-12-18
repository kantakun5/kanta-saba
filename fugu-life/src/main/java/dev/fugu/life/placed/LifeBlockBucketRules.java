package dev.fugu.life.placed;

import java.util.Locale;
import java.util.Set;

/**
 * Bukkit-independent bucket/placement rules for placed-block anti-farm tracking
 * (B-245b Slice 2A, spec 3.10). Input is a Bukkit {@code Material} name such as
 * {@code "DIAMOND_ORE"}; surrounding whitespace is trimmed and the name is
 * normalised to upper case before classification.
 *
 * <p>High-value placements (ores, ancient debris, logs/wood/stems/hyphae and
 * suspicious sand/gravel) live in their own per-chunk bucket with its own cap;
 * every other non-empty name is general. A {@code null}/blank name is treated
 * as general here and rejected as untrackable by
 * {@link #isTrackablePlacement(String, boolean)}.
 */
public final class LifeBlockBucketRules {

    /** Per-chunk placement bucket (spec 3.10: high-value and general are capped separately). */
    public enum Bucket {
        HIGH_VALUE,
        GENERAL
    }

    private static final Set<String> AIR_NAMES = Set.of(
            "AIR", "CAVE_AIR", "VOID_AIR", "STRUCTURE_VOID", "LEGACY_AIR");

    private static final Set<String> AGEABLE_FARM_CROPS = Set.of(
            "WHEAT",
            "CARROTS",
            "POTATOES",
            "BEETROOTS",
            "NETHER_WART",
            "COCOA",
            "SWEET_BERRY_BUSH",
            "MELON_STEM",
            "PUMPKIN_STEM",
            "TORCHFLOWER_CROP",
            "PITCHER_CROP");

    private static final Set<String> FORMED_GENERATOR_BLOCKS = Set.of(
            "COBBLESTONE", "STONE", "OBSIDIAN", "BASALT", "COBBLED_DEEPSLATE", "DEEPSLATE");

    private LifeBlockBucketRules() {
    }

    /** Returns the bucket for {@code materialName}; {@code null}/blank names are general. */
    public static Bucket bucketFor(String materialName) {
        return isHighValue(materialName) ? Bucket.HIGH_VALUE : Bucket.GENERAL;
    }

    /**
     * Whether {@code materialName} is a high-value material: any {@code *_ORE},
     * {@code ANCIENT_DEBRIS}, log/wood/stem/hyphae materials (including
     * {@code MUSHROOM_STEM}) or suspicious sand/gravel. {@code null}/blank and
     * every other name are not high-value.
     */
    public static boolean isHighValue(String materialName) {
        String normalized = normalize(materialName);
        if (normalized == null) {
            return false;
        }
        if (normalized.equals("ANCIENT_DEBRIS")
                || normalized.equals("SUSPICIOUS_SAND")
                || normalized.equals("SUSPICIOUS_GRAVEL")
                || normalized.equals("MUSHROOM_STEM")) {
            return true;
        }
        return normalized.endsWith("_ORE")
                || normalized.endsWith("_LOG")
                || normalized.endsWith("_WOOD")
                || normalized.endsWith("_STEM")
                || normalized.endsWith("_HYPHAE");
    }

    /**
     * Whether a placement should be tracked, mirroring the enchant-bridge
     * {@code PlacedBlockTracker.shouldTrackPlacement} contract: air-like and
     * {@code null}/blank names are never tracked, and ageable farm crops are
     * excluded when the placed block data is ageable.
     */
    public static boolean isTrackablePlacement(String materialName, boolean isAgeableData) {
        String normalized = normalize(materialName);
        if (normalized == null || AIR_NAMES.contains(normalized)) {
            return false;
        }
        if (isAgeableData && AGEABLE_FARM_CROPS.contains(normalized)) {
            return false;
        }
        return true;
    }

    /** Whether {@code materialName} is a block formed by a generator (water/lava) interaction. */
    public static boolean isFormedGeneratorBlock(String materialName) {
        String normalized = normalize(materialName);
        return normalized != null && FORMED_GENERATOR_BLOCKS.contains(normalized);
    }

    /** Whether {@code materialName} is one of the ageable farm crops excluded from tracking. */
    public static boolean isAgeableFarmCrop(String materialName) {
        String normalized = normalize(materialName);
        return normalized != null && AGEABLE_FARM_CROPS.contains(normalized);
    }

    private static String normalize(String materialName) {
        if (materialName == null) {
            return null;
        }
        String normalized = materialName.trim().toUpperCase(Locale.ROOT);
        return normalized.isEmpty() ? null : normalized;
    }
}
