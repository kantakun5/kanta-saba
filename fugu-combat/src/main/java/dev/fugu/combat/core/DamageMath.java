package dev.fugu.combat.core;

import java.util.random.RandomGenerator;

/** Pure damage math for the P1 Hunter slice. */
public final class DamageMath {
    private DamageMath() {}

    public static boolean rollCrit(double chancePercent, RandomGenerator rng) {
        if (chancePercent <= 0.0 || rng == null) {
            return false;
        }
        return rng.nextDouble() * 100.0 < Math.min(100.0, chancePercent);
    }

    public static double skillDamage(
            double baseDamage,
            double skillMultiplier,
            double damagePercent,
            boolean critical,
            double critDamagePercent) {
        double base = Math.max(0.0, baseDamage);
        double multiplier = Math.max(0.0, skillMultiplier);
        double damage = base * multiplier * (1.0 + Math.max(0.0, damagePercent) / 100.0);
        if (critical) {
            damage *= 1.0 + Math.max(0.0, critDamagePercent) / 100.0;
        }
        return damage;
    }

    public static double basicMultiplier(
            boolean sword,
            boolean crossbow,
            int comboIndex,
            double damagePercent,
            double rangedPercent,
            double comboPercent) {
        double multiplier = 1.0 + Math.max(0.0, damagePercent) / 100.0;
        if (crossbow) {
            multiplier *= 1.0 + Math.max(0.0, rangedPercent) / 100.0;
        }
        if (sword && comboIndex >= 2) {
            // 1st 100%, 2nd 110%, 3rd 140% + combo passive.
            multiplier *= 1.4 * (1.0 + Math.max(0.0, comboPercent) / 100.0);
        } else if (sword && comboIndex == 1) {
            multiplier *= 1.1;
        }
        return multiplier;
    }

    public static double clamp(double damage, double cap) {
        if (cap <= 0.0) {
            return Math.max(0.0, damage);
        }
        return Math.min(cap, Math.max(0.0, damage));
    }

    public static long comboWindowMs(long baseWindowMs, boolean hasComboPassive) {
        return Math.max(0L, baseWindowMs) + (hasComboPassive ? 400L : 0L);
    }
}
