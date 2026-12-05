package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;

/** Deterministic Tier 3 raid mutators affecting hazards, monsters, and loot multiplier. */
public enum RaidMutator {
    SHADOW_VEIL("暗闇強化", 0.15),
    FRENZY("敵迅速", 0.20),
    ELITE_SURGE("精鋭増量", 0.25),
    VOLATILE_FLOOR("トラップ増量", 0.20);

    private static final long MUTATOR_SEED_SALT = 0x7A9B4C2D1E5F3081L;

    private final String displayName;
    private final double lootBonus;

    RaidMutator(String displayName, double lootBonus) {
        this.displayName = Objects.requireNonNull(displayName, "displayName");
        this.lootBonus = lootBonus;
    }

    public String displayName() {
        return displayName;
    }

    public double lootBonus() {
        return lootBonus;
    }

    /**
     * Deterministically selects 1 to 2 distinct mutators for {@link RaidTier#TIER_3} runs; returns
     * an empty list for lower tiers.
     */
    public static List<RaidMutator> selectForRun(RaidTier tier, long seed) {
        if (tier != RaidTier.TIER_3) {
            return List.of();
        }
        SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(seed ^ MUTATOR_SEED_SALT));
        int count = 1 + rng.nextInt(2);
        List<RaidMutator> pool = new ArrayList<>(List.of(values()));
        List<RaidMutator> chosen = new ArrayList<>(count);
        for (int i = 0; i < count && !pool.isEmpty(); i++) {
            int idx = rng.nextInt(pool.size());
            chosen.add(pool.remove(idx));
        }
        return List.copyOf(chosen);
    }

    /** Formats active mutator names joined with {@code " / "}, or empty string if none. */
    public static String formatLabel(List<RaidMutator> mutators) {
        if (mutators == null || mutators.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (RaidMutator mutator : mutators) {
            if (mutator == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(mutator.displayName());
        }
        return sb.toString();
    }

    /** Returns cumulative loot multiplier bonus ({@code sum of lootBonus()}, e.g. 0.35 for +35%). */
    public static double bonusMultiplier(List<RaidMutator> mutators) {
        if (mutators == null || mutators.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        for (RaidMutator mutator : mutators) {
            if (mutator != null) {
                sum += mutator.lootBonus();
            }
        }
        return Math.round(sum * 100.0) / 100.0;
    }
}
