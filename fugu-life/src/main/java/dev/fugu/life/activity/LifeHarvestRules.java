package dev.fugu.life.activity;

import java.util.Locale;
import java.util.Set;

/**
 * Pure Bukkit-independent classification for harvester/chef activity
 * recording (B-245b Slice 3). Material names are normalised with trim +
 * upper case before lookup; anything unlisted (including {@code null})
 * is never rewardable.
 */
public final class LifeHarvestRules {

    private static final Set<String> CROPS = Set.of(
            "WHEAT", "CARROTS", "POTATOES", "BEETROOTS", "NETHER_WART", "COCOA",
            "SWEET_BERRY_BUSH", "TORCHFLOWER_CROP", "PITCHER_CROP");

    private static final Set<String> MILKING_TARGETS = Set.of("COW", "MUSHROOM_COW");

    private static final Set<String> LIVESTOCK_KINDS = Set.of("breed", "shear", "milk");

    /**
     * Crop stems that end in {@code _STEM} but are not rewardable logs:
     * melon/pumpkin plant stems (incl. attached) and the big dripleaf stem.
     * Nether {@code CRIMSON_STEM}/{@code WARPED_STEM} (and stripped variants)
     * and {@code MUSHROOM_STEM} stay rewardable.
     */
    private static final Set<String> NON_LOG_STEMS = Set.of(
            "MELON_STEM", "PUMPKIN_STEM", "ATTACHED_MELON_STEM", "ATTACHED_PUMPKIN_STEM",
            "BIG_DRIPLEAF_STEM");

    private LifeHarvestRules() {
    }

    private static String normalize(String value) {
        return value == null ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    /** Whether {@code materialName} is a rewardable mature-crop block type. */
    public static boolean isCropMaterial(String materialName) {
        String normalized = normalize(materialName);
        return normalized != null && CROPS.contains(normalized);
    }

    /**
     * Whether {@code materialName} is a crop whose {@code age} reached
     * {@code maxAge}. A negative {@code maxAge} (not Ageable) is never mature.
     * Melon/pumpkin stems are deliberately not crops here.
     */
    public static boolean isMatureCrop(String materialName, int age, int maxAge) {
        return maxAge >= 0 && age >= maxAge && isCropMaterial(materialName);
    }

    /**
     * Whether {@code materialName} is a rewardable natural log / wood /
     * nether stem / hyphae (modern {@code *_LOG}, {@code *_WOOD},
     * {@code *_STEM} and {@code *_HYPHAE}, including stripped variants and
     * {@code MUSHROOM_STEM}). Crop stems ({@code MELON_STEM},
     * {@code PUMPKIN_STEM}, attached variants and {@code BIG_DRIPLEAF_STEM})
     * are denied first despite the {@code _STEM} suffix.
     */
    public static boolean isRewardableLog(String materialName) {
        String normalized = normalize(materialName);
        if (normalized == null || normalized.isEmpty() || NON_LOG_STEMS.contains(normalized)) {
            return false;
        }
        return normalized.equals("MUSHROOM_STEM")
                || normalized.endsWith("_LOG")
                || normalized.endsWith("_WOOD")
                || normalized.endsWith("_STEM")
                || normalized.endsWith("_HYPHAE");
    }

    /** Whether {@code materialName} is bamboo (the placed block type). */
    public static boolean isBamboo(String materialName) {
        return "BAMBOO".equals(normalize(materialName));
    }

    /** Whether {@code entityTypeName} can be milked with a bucket. */
    public static boolean isMilkingTarget(String entityTypeName) {
        String normalized = normalize(entityTypeName);
        return normalized != null && MILKING_TARGETS.contains(normalized);
    }

    /** Whether {@code kind} is one of {@code breed} / {@code shear} / {@code milk}. */
    public static boolean isLivestockKind(String kind) {
        if (kind == null) {
            return false;
        }
        return LIVESTOCK_KINDS.contains(kind.trim().toLowerCase(Locale.ROOT));
    }
}
