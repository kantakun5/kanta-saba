package dev.fugu.raid;

import java.util.List;

/**
 * Tier-scaled telegraph windup math for B-197 raid boss heavy attacks.
 *
 * <p>Default windups scale down with {@link RaidTier} difficulty and tighten by 10% when {@link
 * RaidMutator#FRENZY} is active (floored at {@value #MIN_FRENZY_TICKS} ticks so every attack
 * remains cleanly dodgeable).
 */
public final class RaidBossTelegraphMath {
    public static final int MIN_CONFIG_TICKS = 10;
    public static final int MAX_CONFIG_TICKS = 60;
    public static final int MIN_FRENZY_TICKS = 14;
    public static final double FRENZY_MULTIPLIER = 0.9;
    public static final long NANOS_PER_TICK = 50_000_000L;

    public static final int DEFAULT_TIER_1_TICKS = 30;
    public static final int DEFAULT_TIER_2_TICKS = 26;
    public static final int DEFAULT_TIER_3_TICKS = 22;
    public static final int DEFAULT_TIER_4_TICKS = 20;
    public static final int DEFAULT_TIER_4_FAST_TICKS = 16;

    private RaidBossTelegraphMath() {}

    /** Clamps a configured windup tick value to the safe {@code [10, 60]} range. */
    public static int clampConfigTicks(int ticks) {
        return Math.max(MIN_CONFIG_TICKS, Math.min(MAX_CONFIG_TICKS, ticks));
    }

    /** Returns the default unmutated windup ticks for {@code tier} and skill speed class. */
    public static int defaultWindupTicks(RaidTier tier, boolean fastSkill) {
        RaidTier effective = tier != null ? tier : RaidTier.TIER_1;
        return switch (effective) {
            case TIER_1 -> DEFAULT_TIER_1_TICKS;
            case TIER_2 -> DEFAULT_TIER_2_TICKS;
            case TIER_3 -> DEFAULT_TIER_3_TICKS;
            case TIER_4 -> fastSkill ? DEFAULT_TIER_4_FAST_TICKS : DEFAULT_TIER_4_TICKS;
        };
    }

    /**
     * Applies {@link RaidMutator#FRENZY} ({@code round(base * 0.9)}, clamped {@code >= 14} ticks)
     * to an already-clamped base windup.
     */
    public static int applyFrenzy(int baseTicks, boolean frenzyActive) {
        int clamped = clampConfigTicks(baseTicks);
        if (!frenzyActive) {
            return clamped;
        }
        int scaled = (int) Math.round(clamped * FRENZY_MULTIPLIER);
        return Math.max(MIN_FRENZY_TICKS, Math.min(MAX_CONFIG_TICKS, scaled));
    }

    /**
     * Resolves the final telegraph windup duration in ticks using {@code config} overrides (when
     * non-null), {@code tier}, {@code fastSkill}, and whether {@link RaidMutator#FRENZY} is active.
     */
    public static int resolveWindupTicks(
            RaidConfig config, RaidTier tier, boolean fastSkill, boolean frenzyActive) {
        int configured =
                config != null
                        ? config.bossTelegraphWindupTicks(tier, fastSkill)
                        : defaultWindupTicks(tier, fastSkill);
        return applyFrenzy(configured, frenzyActive);
    }

    /** Convenience overload accepting the active run's mutator list. */
    public static int resolveWindupTicks(
            RaidConfig config, RaidTier tier, boolean fastSkill, List<RaidMutator> mutators) {
        boolean frenzy = mutators != null && mutators.contains(RaidMutator.FRENZY);
        return resolveWindupTicks(config, tier, fastSkill, frenzy);
    }

    /** Converts game ticks (20 ticks/sec) into nanoseconds. */
    public static long ticksToNanos(int ticks) {
        return Math.max(0L, ticks) * NANOS_PER_TICK;
    }
}
