package dev.fugu.cooking.farming;

import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.IngredientId;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * Pure farming, growth, bone meal, harvest, and self-sufficiency drop calculations.
 */
public final class CropLogic {
    public record DropRoll(IngredientId ingredient, int amount) {}

    public static final int MAX_STAGE = CropType.MAX_STAGE;
    public static final int DEFAULT_MAX_CROPS_PER_PLAYER = 64;

    private static final CropType[] ALL_CROPS = CropType.values();
    private static final Set<String> GRASS_MATERIALS = Set.of(
            "SHORT_GRASS", "TALL_GRASS", "FERN", "LARGE_FERN");
    private static final Set<String> VANILLA_CROPS = Set.of(
            "WHEAT", "CARROTS", "POTATOES", "BEETROOTS");

    private CropLogic() {}

    public static boolean isRaidWorld(String worldName) {
        return worldName != null && worldName.strip().toLowerCase(Locale.ROOT).startsWith("fugu_raid");
    }

    public static boolean canPlantMore(int currentOwnedCount, int maxAllowed) {
        return currentOwnedCount < Math.max(1, maxAllowed);
    }

    public static int advanceStage(int currentStage, int delta) {
        int clampedCurrent = Math.max(0, Math.min(MAX_STAGE, currentStage));
        return Math.max(clampedCurrent, Math.min(MAX_STAGE, clampedCurrent + Math.max(0, delta)));
    }

    public static boolean isMature(int stage) {
        return stage >= MAX_STAGE;
    }

    public static int boneMealSteps(RandomGenerator rng) {
        return 1 + rng.nextInt(2);
    }

    public static int harvestIngredientCount(RandomGenerator rng) {
        return 1 + rng.nextInt(2);
    }

    public static int harvestSeedCount(RandomGenerator rng) {
        return 1 + rng.nextInt(2);
    }

    public static long nextGrowAtMs(long nowMs, int stage, int stageSeconds) {
        if (stage >= MAX_STAGE) {
            return Long.MAX_VALUE;
        }
        long intervalMs = Math.max(5, stageSeconds) * 1000L;
        return nowMs + intervalMs;
    }

    public static int catchUpStages(int currentStage, long nextGrowAtMs, long nowMs, int stageSeconds) {
        if (currentStage >= MAX_STAGE || nowMs < nextGrowAtMs) {
            return 0;
        }
        long intervalMs = Math.max(5, stageSeconds) * 1000L;
        long extraIntervals = (nowMs - nextGrowAtMs) / intervalMs;
        long steps = 1L + Math.max(0L, extraIntervals);
        return (int) Math.min(MAX_STAGE - currentStage, steps);
    }

    public static Optional<CropType> rollWildSeedDrop(
            String blockMaterialName, boolean isMatureVanillaCrop, boolean hasSilkTouch, RandomGenerator rng) {
        if (hasSilkTouch || blockMaterialName == null || rng == null) {
            return Optional.empty();
        }
        String norm = blockMaterialName.strip().toUpperCase(Locale.ROOT);
        double chance = 0.0;
        if (GRASS_MATERIALS.contains(norm)) {
            chance = 0.08;
        } else if (isMatureVanillaCrop && VANILLA_CROPS.contains(norm)) {
            chance = 0.15;
        }
        if (chance <= 0.0 || rng.nextDouble() >= chance) {
            return Optional.empty();
        }
        return Optional.of(ALL_CROPS[rng.nextInt(ALL_CROPS.length)]);
    }

    public static Optional<DropRoll> rollEntityDrop(
            String entityTypeName, int lootingLevel, RandomGenerator rng) {
        if (entityTypeName == null || rng == null) {
            return Optional.empty();
        }
        String norm = entityTypeName.strip().toUpperCase(Locale.ROOT);
        int looting = Math.max(0, Math.min(5, lootingLevel));
        return switch (norm) {
            case "COW", "MOOSHROOM" -> {
                double chance = Math.min(0.25, 0.08 + looting * 0.02);
                yield rng.nextDouble() < chance
                        ? Optional.of(new DropRoll(IngredientId.WAGYU_SIRLOIN, 1))
                        : Optional.empty();
            }
            case "PIG", "HOGLIN" -> {
                double chance = Math.min(0.30, 0.10 + looting * 0.025);
                yield rng.nextDouble() < chance
                        ? Optional.of(new DropRoll(IngredientId.TONKOTSU_BACON, 1))
                        : Optional.empty();
            }
            default -> Optional.empty();
        };
    }

    public static Optional<DropRoll> rollBlockIngredientDrop(
            String blockMaterialName, boolean hasSilkTouch, int fortuneLevel, RandomGenerator rng) {
        if (blockMaterialName == null || rng == null) {
            return Optional.empty();
        }
        String norm = blockMaterialName.strip().toUpperCase(Locale.ROOT);
        int fortune = Math.max(0, Math.min(5, fortuneLevel));
        return switch (norm) {
            case "STONE", "DEEPSLATE" -> {
                if (hasSilkTouch) yield Optional.empty();
                double chance = Math.min(0.12, 0.04 + fortune * 0.01);
                yield rng.nextDouble() < chance
                        ? Optional.of(new DropRoll(IngredientId.ROCK_SALT, 1))
                        : Optional.empty();
            }
            case "COPPER_ORE", "DEEPSLATE_COPPER_ORE" -> {
                if (hasSilkTouch) yield Optional.empty();
                double chance = Math.min(0.24, 0.10 + fortune * 0.02);
                yield rng.nextDouble() < chance
                        ? Optional.of(new DropRoll(IngredientId.ROCK_SALT, 1))
                        : Optional.empty();
            }
            case "KELP", "KELP_PLANT", "SEAGRASS", "TALL_SEAGRASS" -> {
                yield rng.nextDouble() < 0.12
                        ? Optional.of(new DropRoll(IngredientId.DASHI_KOMBU, 1))
                        : Optional.empty();
            }
            case "BROWN_MUSHROOM", "RED_MUSHROOM" -> {
                if (hasSilkTouch) yield Optional.empty();
                yield rng.nextDouble() < 0.12
                        ? Optional.of(new DropRoll(IngredientId.TRUFFLE, 1))
                        : Optional.empty();
            }
            case "PODZOL" -> {
                if (hasSilkTouch) yield Optional.empty();
                yield rng.nextDouble() < 0.06
                        ? Optional.of(new DropRoll(IngredientId.TRUFFLE, 1))
                        : Optional.empty();
            }
            default -> Optional.empty();
        };
    }
}
