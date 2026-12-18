package dev.fugu.life.core;

/**
 * Field-repair amount (spec 3.3 / confirmed rule 3):
 * {@code repair = max(1, floor(effectiveMax * pct / 100))}. Pure calculation only.
 */
public final class LifeRepairCalculator {
    public static final int NORMAL_REPAIR_PCT = 30;
    public static final int EVOLVED_REPAIR_PCT = 50;

    private LifeRepairCalculator() {
    }

    public static long repairAmount(long effectiveMax, int pct) {
        if (effectiveMax <= 0L) {
            throw new IllegalArgumentException("effectiveMax must be positive");
        }
        if (pct < 0 || pct > 100) {
            throw new IllegalArgumentException("pct out of range: " + pct);
        }
        long amount = Math.multiplyExact(effectiveMax, (long) pct) / 100L;
        return Math.max(1L, amount);
    }

    public static long repairAmount(long effectiveMax, boolean evolved) {
        return repairAmount(effectiveMax, evolved ? EVOLVED_REPAIR_PCT : NORMAL_REPAIR_PCT);
    }

    /** Resulting damage after {@code setDamage(max(0, cur - repair))}. */
    public static long repairedDamage(long currentDamage, long effectiveMax, int pct) {
        if (currentDamage < 0L || currentDamage > effectiveMax) {
            throw new IllegalArgumentException("currentDamage out of range");
        }
        return Math.max(0L, currentDamage - repairAmount(effectiveMax, pct));
    }

    public static long repairedDamage(long currentDamage, long effectiveMax, boolean evolved) {
        return repairedDamage(currentDamage, effectiveMax, evolved ? EVOLVED_REPAIR_PCT : NORMAL_REPAIR_PCT);
    }
}
