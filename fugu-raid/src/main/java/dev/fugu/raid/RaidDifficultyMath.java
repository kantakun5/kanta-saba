package dev.fugu.raid;

import java.util.Objects;

/**
 * Pure-Java difficulty scaling across {@link RaidTier} and party size (1..4).
 *
 * <p>Base HP scaling: {@code partyScale(partySize) = 1.0 + 0.55 * Math.max(0, partySize - 1)}.
 * Attack damage scaling adds {@code +10%} per extra party member beyond solo.
 */
public final class RaidDifficultyMath {
    public static final double PARTY_HP_STEP = 0.55;
    public static final double PARTY_ATK_STEP = 0.10;

    private static final double BASE_MOB_MIN_HP = 14.0;
    private static final double BASE_MOB_MAX_HP = 60.0;
    private static final double BASE_ELITE_MIN_HP = 100.0;
    private static final double BASE_ELITE_MAX_HP = 120.0;
    private static final double BASE_ATK_MIN = 3.0;
    private static final double BASE_ATK_MAX = 16.0;

    private RaidDifficultyMath() {}

    /** Party HP multiplier: {@code 1.0 + 0.55 * Math.max(0, partySize - 1)}. */
    public static double partyScale(int partySize) {
        return 1.0 + PARTY_HP_STEP * Math.max(0, partySize - 1);
    }

    /** Party attack multiplier: {@code 1.0 + 0.10 * Math.max(0, partySize - 1)}. */
    public static double partyAttackScale(int partySize) {
        return 1.0 + PARTY_ATK_STEP * Math.max(0, partySize - 1);
    }

    public static double mobMinHp(RaidTier tier) {
        Objects.requireNonNull(tier, "tier");
        return switch (tier) {
            case TIER_1 -> 90.0;
            case TIER_2 -> 180.0;
            case TIER_3 -> 320.0;
            case TIER_4 -> 460.0;
        };
    }

    public static double mobMaxHp(RaidTier tier) {
        Objects.requireNonNull(tier, "tier");
        return switch (tier) {
            case TIER_1 -> 150.0;
            case TIER_2 -> 320.0;
            case TIER_3 -> 550.0;
            case TIER_4 -> 780.0;
        };
    }

    public static double eliteMinHp(RaidTier tier) {
        Objects.requireNonNull(tier, "tier");
        return switch (tier) {
            case TIER_1 -> 450.0;
            case TIER_2 -> 900.0;
            case TIER_3 -> 1600.0;
            case TIER_4 -> 2400.0;
        };
    }

    public static double eliteMaxHp(RaidTier tier) {
        Objects.requireNonNull(tier, "tier");
        return switch (tier) {
            case TIER_1 -> 600.0;
            case TIER_2 -> 1300.0;
            case TIER_3 -> 2400.0;
            case TIER_4 -> 3600.0;
        };
    }

    public static double atkMin(RaidTier tier) {
        Objects.requireNonNull(tier, "tier");
        return switch (tier) {
            case TIER_1 -> 6.0;
            case TIER_2 -> 10.0;
            case TIER_3 -> 14.0;
            case TIER_4 -> 18.0;
        };
    }

    public static double atkMax(RaidTier tier) {
        Objects.requireNonNull(tier, "tier");
        return switch (tier) {
            case TIER_1 -> 14.0;
            case TIER_2 -> 20.0;
            case TIER_3 -> 28.0;
            case TIER_4 -> 34.0;
        };
    }

    /** Scaled max HP for {@code archetype} under {@code tier} and {@code partySize}. */
    public static double mobMaxHp(RaidMobArchetype archetype, RaidTier tier, int partySize) {
        Objects.requireNonNull(archetype, "archetype");
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        double solo;
        if (archetype.elite()) {
            double t = normalize(archetype.maxHp(), BASE_ELITE_MIN_HP, BASE_ELITE_MAX_HP);
            solo = lerp(eliteMinHp(effectiveTier), eliteMaxHp(effectiveTier), t);
        } else {
            double t = normalize(archetype.maxHp(), BASE_MOB_MIN_HP, BASE_MOB_MAX_HP);
            solo = lerp(mobMinHp(effectiveTier), mobMaxHp(effectiveTier), t);
        }
        return Math.round(solo * partyScale(partySize));
    }

    /** Scaled attack damage for {@code archetype} under {@code tier} and {@code partySize}. */
    public static double mobAttackDamage(RaidMobArchetype archetype, RaidTier tier, int partySize) {
        Objects.requireNonNull(archetype, "archetype");
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        double t = normalize(archetype.attackDamage(), BASE_ATK_MIN, BASE_ATK_MAX);
        double solo = lerp(atkMin(effectiveTier), atkMax(effectiveTier), t);
        return roundHalfOrTenth(solo * partyAttackScale(partySize));
    }

    /** Scaled boss max HP ({@code 2000 / 4500 / 8000} solo * {@link #partyScale(int)}). */
    public static double bossMaxHp(RaidTier tier, int partySize) {
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        return Math.round(effectiveTier.soloBossHp() * partyScale(partySize));
    }

    /** Scaled boss attack damage ({@code 14 / 20 / 28} solo * {@link #partyAttackScale(int)}). */
    public static double bossAttackDamage(RaidTier tier, int partySize) {
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        double solo = atkMax(effectiveTier);
        return roundHalfOrTenth(solo * partyAttackScale(partySize));
    }

    private static double normalize(double val, double min, double max) {
        if (max <= min) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, (val - min) / (max - min)));
    }

    private static double lerp(double min, double max, double t) {
        return min + (max - min) * t;
    }

    private static double roundHalfOrTenth(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
