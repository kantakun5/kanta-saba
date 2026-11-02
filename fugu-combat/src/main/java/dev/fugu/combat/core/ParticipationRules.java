package dev.fugu.combat.core;

/** Pure participation rules for buffed crazy-mob rewards. */
public final class ParticipationRules {
    private ParticipationRules() {}

    /** Caps overkill damage so a single hit cannot inflate participation share. */
    public static double cappedDamage(double health, double absorption, double finalDamage) {
        double pool = Math.max(0.0, health) + Math.max(0.0, absorption);
        double damage = Math.max(0.0, finalDamage);
        if (pool <= 0.0) {
            return damage;
        }
        return Math.min(damage, pool);
    }

    /** Eligible when damage reaches at least 1 point or the configured percent, whichever is larger. */
    public static boolean eligible(double damage, double maxHealth, double minPercent) {
        if (damage <= 0.0) {
            return false;
        }
        double percent = Math.max(0.0, Math.min(100.0, minPercent));
        double threshold = Math.max(1.0, Math.max(0.0, maxHealth) * percent / 100.0);
        return damage + 1.0e-9 >= threshold;
    }
}
