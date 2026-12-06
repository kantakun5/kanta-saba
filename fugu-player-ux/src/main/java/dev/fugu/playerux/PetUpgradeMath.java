package dev.fugu.playerux;

/** Pure math for pet upgrade bonuses, pickup radius, and upgrade costs. */
public final class PetUpgradeMath {
    private static final double MAX_DEFENSE_REDUCTION_PERCENT = 90.0d;

    private PetUpgradeMath() {}

    public static double attackBonus(int level, double step) {
        if (level <= 0 || !Double.isFinite(step) || step <= 0.0d) {
            return 0.0d;
        }
        return level * step;
    }

    public static double healthBonus(int level, double step) {
        if (level <= 0 || !Double.isFinite(step) || step <= 0.0d) {
            return 0.0d;
        }
        return level * step;
    }

    public static double defenseReductionPercent(int level, double stepPercent) {
        if (level <= 0 || !Double.isFinite(stepPercent) || stepPercent <= 0.0d) {
            return 0.0d;
        }
        return Math.max(0.0d, Math.min(MAX_DEFENSE_REDUCTION_PERCENT, level * stepPercent));
    }

    public static double applyDefenseReduction(double damageAfterArmor, int level, double stepPercent) {
        if (!Double.isFinite(damageAfterArmor) || damageAfterArmor <= 0.0d) {
            return 0.0d;
        }
        double pct = defenseReductionPercent(level, stepPercent);
        if (pct <= 0.0d) {
            return damageAfterArmor;
        }
        return Math.max(0.0d, damageAfterArmor * (1.0d - pct / 100.0d));
    }

    public static double speedScalar(int level, double step) {
        if (level <= 0 || !Double.isFinite(step) || step <= 0.0d) {
            return 0.0d;
        }
        return level * step;
    }

    public static double regenPerCycle(int level, double step) {
        if (level <= 0 || !Double.isFinite(step) || step <= 0.0d) {
            return 0.0d;
        }
        return level * step;
    }

    public static double pickupRadius(int level, double baseRadius, double stepRadius) {
        if (level <= 0) {
            return 0.0d;
        }
        double base = Double.isFinite(baseRadius) && baseRadius >= 0.0d ? baseRadius : 0.0d;
        double step = Double.isFinite(stepRadius) && stepRadius >= 0.0d ? stepRadius : 0.0d;
        return base + (level - 1) * step;
    }

    public static long upgradeCostMinor(long baseCostMinor, double multiplier, int currentLevel) {
        long base = Math.max(1L, baseCostMinor);
        double mult = Double.isFinite(multiplier) && multiplier >= 1.0d ? multiplier : 1.0d;
        int lv = Math.max(0, currentLevel);
        double raw = base * Math.pow(mult, lv);
        if (!Double.isFinite(raw) || raw >= Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return Math.max(1L, Math.round(raw));
    }
}
