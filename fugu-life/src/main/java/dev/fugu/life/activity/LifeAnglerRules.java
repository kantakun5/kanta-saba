package dev.fugu.life.activity;

/**
 * Pure water-only rule for vanilla fishing rewards (B-245b Slice 3): the
 * hook must exist and be in water (hook in water, or the hook's block is
 * water / waterlogged). Lava and air hooks are never rewardable.
 */
public final class LifeAnglerRules {

    private LifeAnglerRules() {
    }

    public static boolean isWaterOnlyCatch(boolean hookPresent, boolean hookInWater,
                                           boolean blockWaterOrWaterlogged) {
        return hookPresent && (hookInWater || blockWaterOrWaterlogged);
    }
}
