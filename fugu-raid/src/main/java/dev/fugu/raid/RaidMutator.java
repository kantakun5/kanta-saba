package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;

/** Deterministic Tier 3-4 raid mutators affecting hazards, monsters, duration, and loot multiplier. */
public enum RaidMutator {
    SHADOW_VEIL("暗闇強化", 0.15),
    FRENZY("敵迅速", 0.20),
    ELITE_SURGE("精鋭増量", 0.25),
    VOLATILE_FLOOR("トラップ増量", 0.20),
    BLOOD_MOON("血月の狂乱", 0.25),
    TREASURE_FEVER("黄金熱", 0.20),
    TIME_WARP("時間歪曲", 0.30),
    GLASS_CANNON("諸刃の極意", 0.25);

    public static final double BLOOD_MOON_ATK_MULTIPLIER = 1.25;
    public static final double TIME_WARP_DURATION_FACTOR = 0.80;
    public static final double GLASS_CANNON_DAMAGE_MULTIPLIER = 1.35;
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
     * Deterministically selects 1 to 2 distinct mutators for {@link RaidTier#TIER_3} runs, 2 to 3
     * distinct mutators for {@link RaidTier#TIER_4} runs, and an empty list for lower tiers.
     */
    public static List<RaidMutator> selectForRun(RaidTier tier, long seed) {
        if (tier == null || !tier.hasMutator()) {
            return List.of();
        }
        SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(seed ^ MUTATOR_SEED_SALT));
        int count = tier == RaidTier.TIER_4 ? (2 + rng.nextInt(2)) : (1 + rng.nextInt(2));
        List<RaidMutator> pool = new ArrayList<>(List.of(values()));
        List<RaidMutator> chosen = new ArrayList<>(count);
        for (int i = 0; i < count && !pool.isEmpty(); i++) {
            int idx = rng.nextInt(pool.size());
            chosen.add(pool.remove(idx));
        }
        return List.copyOf(chosen);
    }

    /** Computes effective run duration applying {@link #TIME_WARP} (-20%) if present. */
    public static int effectiveDurationSeconds(int baseDurationSeconds, List<RaidMutator> mutators) {
        int safeBase = Math.max(30, baseDurationSeconds);
        if (mutators != null && mutators.contains(TIME_WARP)) {
            return Math.max(60, (int) Math.round(safeBase * TIME_WARP_DURATION_FACTOR));
        }
        return safeBase;
    }

    /** Returns enemy attack multiplier from {@link #BLOOD_MOON} (1.25x if active). */
    public static double bloodMoonAttackMultiplier(List<RaidMutator> mutators) {
        return (mutators != null && mutators.contains(BLOOD_MOON)) ? BLOOD_MOON_ATK_MULTIPLIER : 1.0;
    }

    public static boolean hasGlassCannon(List<RaidMutator> mutators) {
        return mutators != null && mutators.contains(GLASS_CANNON);
    }

    public static boolean hasTreasureFever(List<RaidMutator> mutators) {
        return mutators != null && mutators.contains(TREASURE_FEVER);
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
