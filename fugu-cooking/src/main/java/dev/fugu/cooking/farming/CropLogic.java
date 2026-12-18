package dev.fugu.cooking.farming;

import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.IngredientId;
import java.util.ArrayList;
import java.util.List;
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
    private static final Set<String> MIKAN_LEAVES = Set.of(
            "OAK_LEAVES", "BIRCH_LEAVES", "SPRUCE_LEAVES", "DARK_OAK_LEAVES",
            "MANGROVE_LEAVES", "AZALEA_LEAVES", "FLOWERING_AZALEA_LEAVES");
    private static final Set<String> PEACH_LEAVES = Set.of(
            "JUNGLE_LEAVES", "ACACIA_LEAVES", "CHERRY_LEAVES");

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

    /**
     * B-253 multi-drop entity roll: the existing drop (if any, via {@link #rollEntityDrop}
     * with unchanged probability/condition) is rolled first, then each new B-253 drop is
     * rolled independently, so one kill can yield both an existing and a new ingredient.
     */
    public static List<DropRoll> rollEntityDrops(
            String entityTypeName, int lootingLevel, RandomGenerator rng) {
        if (entityTypeName == null || rng == null) {
            return List.of();
        }
        String norm = entityTypeName.strip().toUpperCase(Locale.ROOT);
        int looting = Math.max(0, Math.min(5, lootingLevel));
        List<DropRoll> out = new ArrayList<>();
        rollEntityDrop(norm, looting, rng).ifPresent(out::add);
        switch (norm) {
            case "CHICKEN" -> addRoll(out, 0.12 + looting * 0.02, IngredientId.CHICKEN_THIGH, rng);
            case "PIG", "HOGLIN" -> addRoll(out, 0.08 + looting * 0.02, IngredientId.PORK_BELLY, rng);
            case "COW", "MOOSHROOM" -> addRoll(out, 0.06 + looting * 0.015, IngredientId.BEEF_TENDERLOIN, rng);
            case "SHEEP" -> addRoll(out, 0.12 + looting * 0.02, IngredientId.LAMB_CHOP, rng);
            case "SQUID" -> addRoll(out, 0.20 + looting * 0.02, IngredientId.SQUID_MEAT, rng);
            case "GLOW_SQUID" -> addRoll(out, 0.15 + looting * 0.02, IngredientId.OCTOPUS, rng);
            case "DROWNED" -> {
                addRoll(out, 0.06 + looting * 0.01, IngredientId.OCTOPUS, rng);
                addRoll(out, 0.10 + looting * 0.015, IngredientId.SHRIMP, rng);
                addRoll(out, 0.08 + looting * 0.015, IngredientId.CRAB, rng);
            }
            case "GUARDIAN" -> {
                addRoll(out, 0.08 + looting * 0.01, IngredientId.SHRIMP, rng);
                addRoll(out, 0.15 + looting * 0.01, IngredientId.SCALLOP, rng);
            }
            case "ELDER_GUARDIAN" -> addRoll(out, 0.50, IngredientId.SCALLOP, rng);
            default -> {
                // No B-253 entity drop.
            }
        }
        return List.copyOf(out);
    }

    private static void addRoll(List<DropRoll> out, double chance, IngredientId ingredient, RandomGenerator rng) {
        if (rng.nextDouble() < chance) {
            out.add(new DropRoll(ingredient, 1));
        }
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

    /**
     * B-253 multi-drop block roll: the existing drop (if any, via {@link #rollBlockIngredientDrop}
     * with unchanged probability/condition, including the kelp silk-touch exception) is rolled
     * first, then each new B-253 block drop is rolled independently. All new block drops are
     * excluded under Silk Touch (grass-derived spinach/sesame follow the existing grass rule).
     */
    public static List<DropRoll> rollBlockIngredientDrops(
            String blockMaterialName, boolean hasSilkTouch, int fortuneLevel, RandomGenerator rng) {
        if (blockMaterialName == null || rng == null) {
            return List.of();
        }
        String norm = blockMaterialName.strip().toUpperCase(Locale.ROOT);
        int fortune = Math.max(0, Math.min(5, fortuneLevel));
        List<DropRoll> out = new ArrayList<>();
        rollBlockIngredientDrop(norm, hasSilkTouch, fortuneLevel, rng).ifPresent(out::add);
        if (hasSilkTouch) {
            return List.copyOf(out);
        }
        if (GRASS_MATERIALS.contains(norm)) {
            addRoll(out, 0.05, IngredientId.SPINACH, rng);
            addRoll(out, 0.04, IngredientId.SESAME, rng);
        } else if (MIKAN_LEAVES.contains(norm)) {
            addRoll(out, 0.04, IngredientId.MIKAN, rng);
        } else if (PEACH_LEAVES.contains(norm)) {
            addRoll(out, 0.04, IngredientId.PEACH, rng);
        } else {
            switch (norm) {
                case "SAND", "GRAVEL" ->
                        addRoll(out, Math.min(0.09, 0.05 + fortune * 0.01), IngredientId.CLAM, rng);
                case "DIRT", "GRASS_BLOCK" ->
                        addRoll(out, 0.04, IngredientId.BURDOCK, rng);
                case "MUD", "CLAY" ->
                        addRoll(out, Math.min(0.12, 0.08 + fortune * 0.01), IngredientId.LOTUS_ROOT, rng);
                case "BAMBOO", "BAMBOO_SAPLING" ->
                        addRoll(out, Math.min(0.08, 0.04 + fortune * 0.01), IngredientId.BAMBOO_SHOOT, rng);
                case "BROWN_MUSHROOM" ->
                        addRoll(out, 0.08, IngredientId.SHIITAKE, rng);
                case "RED_MUSHROOM" ->
                        addRoll(out, 0.04, IngredientId.MATSUTAKE, rng);
                case "PODZOL" ->
                        addRoll(out, 0.06, IngredientId.ENOKI, rng);
                case "SWEET_BERRY_BUSH" ->
                        addRoll(out, 0.10, IngredientId.STRAWBERRY, rng);
                default -> {
                    // No B-253 block drop.
                }
            }
        }
        return List.copyOf(out);
    }
}
