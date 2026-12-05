package dev.fugu.combat.core;

/** SP grant curves combining base SP, migrated/live FuguRpg lifetime XP, and combat XP. */
public final class CombatXpCurve {
    public static final int DEFAULT_BASE_SP = 5;
    public static final int MAX_COMBAT_SP = 40;

    public static final int DEFAULT_COMBAT_BASE_SP = 6;
    public static final int MAX_COMBAT_POOL_SP = 80;
    public static final int DEFAULT_LIFE_BASE_SP = 6;
    public static final int MAX_LIFE_POOL_SP = 80;
    public static final int DEFAULT_JOB_BASE_SP = 5;
    public static final int MAX_JOB_POOL_SP = 60;

    private static final long[] LIFETIME_THRESHOLDS = {
        500L, 2_000L, 5_000L, 12_000L, 25_000L, 50_000L, 100_000L
    };
    private static final int[] LIFETIME_GRANTS = {1, 1, 1, 2, 2, 3, 3};

    private static final long[] COMBAT_THRESHOLDS = {
        200L, 600L, 1_200L, 2_200L, 3_500L, 5_500L, 8_000L, 11_000L, 15_000L, 20_000L
    };

    private static final long[] LIFE_THRESHOLDS = {
        300L, 900L, 1_800L, 3_200L, 5_000L, 8_000L, 12_000L, 17_000L, 23_000L, 30_000L
    };

    private static final long[] JOB_THRESHOLDS = {
        150L, 450L, 900L, 1_600L, 2_600L, 4_000L, 6_000L, 8_500L, 11_500L, 15_000L
    };

    private CombatXpCurve() {}

    public static int lifetimeSp(long lifetimeXp) {
        long xp = Math.max(0L, lifetimeXp);
        int sp = 0;
        for (int i = 0; i < LIFETIME_THRESHOLDS.length; i++) {
            if (xp >= LIFETIME_THRESHOLDS[i]) {
                sp += LIFETIME_GRANTS[i];
            }
        }
        if (xp > 100_000L) {
            sp += (int) ((xp - 100_000L) / 50_000L) * 2;
        }
        return sp;
    }

    public static int combatSp(long combatXp) {
        long xp = Math.max(0L, combatXp);
        int sp = 0;
        for (long threshold : COMBAT_THRESHOLDS) {
            if (xp >= threshold) {
                sp++;
            }
        }
        if (xp > 20_000L) {
            sp += (int) ((xp - 20_000L) / 5_000L);
        }
        return Math.min(MAX_COMBAT_SP, sp);
    }

    public static int totalSp(int baseSp, long lifetimeXp, long combatXp) {
        return Math.max(0, baseSp) + lifetimeSp(lifetimeXp) + combatSp(combatXp);
    }

    public static int totalSp(long lifetimeXp, long combatXp) {
        return totalSp(DEFAULT_BASE_SP, lifetimeXp, combatXp);
    }

    public static int combatPoolTotalSp(long combatXp) {
        return steppedPoolTotalSp(
                DEFAULT_COMBAT_BASE_SP, MAX_COMBAT_POOL_SP, combatXp, COMBAT_THRESHOLDS, 5_000L);
    }

    public static int lifePoolTotalSp(long lifeXp) {
        return steppedPoolTotalSp(
                DEFAULT_LIFE_BASE_SP, MAX_LIFE_POOL_SP, lifeXp, LIFE_THRESHOLDS, 6_000L);
    }

    public static int jobPoolTotalSp(long jobXp) {
        return steppedPoolTotalSp(
                DEFAULT_JOB_BASE_SP, MAX_JOB_POOL_SP, jobXp, JOB_THRESHOLDS, 4_000L);
    }

    private static int steppedPoolTotalSp(
            int baseSp, int maxTotalSp, long rawXp, long[] thresholds, long stepSize) {
        long xp = Math.max(0L, rawXp);
        int sp = baseSp;
        for (long threshold : thresholds) {
            if (xp >= threshold) {
                sp++;
            }
        }
        long tailStart = thresholds[thresholds.length - 1];
        if (xp > tailStart && stepSize > 0L) {
            long extra = (xp - tailStart) / stepSize;
            if (extra > maxTotalSp) {
                return maxTotalSp;
            }
            sp += (int) extra;
        }
        return Math.min(maxTotalSp, sp);
    }
}
