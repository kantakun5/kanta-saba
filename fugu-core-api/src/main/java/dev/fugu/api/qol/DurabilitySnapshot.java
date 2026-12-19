package dev.fugu.api.qol;

/**
 * Read-only durability snapshot for one inventory slot.
 *
 * <p>Invalid values (negative damage, damage above max, non-positive max, or a non-finite /
 * out-of-range ratio on a known damageable snapshot) are normalized fail-closed to the
 * {@link #unknown(String)} shape. For known damageable snapshots {@code remainingRatio} is
 * recomputed canonically as {@code 1 - currentDamage / maxDurability}.
 */
public record DurabilitySnapshot(
        boolean known,
        boolean damageable,
        int currentDamage,
        int maxDurability,
        double remainingRatio,
        String reason) {
    public DurabilitySnapshot {
        reason = reason == null ? "" : reason;
        if (!known) {
            damageable = false;
            currentDamage = 0;
            maxDurability = 0;
            remainingRatio = Double.NaN;
            if (reason.isBlank()) {
                reason = "unknown";
            }
        } else if (!damageable) {
            currentDamage = 0;
            maxDurability = 0;
            remainingRatio = Double.NaN;
        } else if (maxDurability <= 0
                || currentDamage < 0
                || currentDamage > maxDurability
                || Double.isNaN(remainingRatio)
                || Double.isInfinite(remainingRatio)
                || remainingRatio < 0.0
                || remainingRatio > 1.0) {
            known = false;
            damageable = false;
            currentDamage = 0;
            maxDurability = 0;
            remainingRatio = Double.NaN;
            if (reason.isBlank()) {
                reason = "invalid durability snapshot";
            }
        } else {
            remainingRatio = 1.0 - (double) currentDamage / (double) maxDurability;
        }
    }

    public static DurabilitySnapshot known(int currentDamage, int maxDurability) {
        return known(currentDamage, maxDurability, "");
    }

    public static DurabilitySnapshot known(int currentDamage, int maxDurability, String reason) {
        double ratio =
                maxDurability > 0 ? 1.0 - (double) currentDamage / (double) maxDurability : Double.NaN;
        return new DurabilitySnapshot(true, true, currentDamage, maxDurability, ratio, reason);
    }

    public static DurabilitySnapshot known(
            int currentDamage, int maxDurability, double remainingRatio, String reason) {
        return new DurabilitySnapshot(true, true, currentDamage, maxDurability, remainingRatio, reason);
    }

    public static DurabilitySnapshot notDamageable() {
        return notDamageable("");
    }

    public static DurabilitySnapshot notDamageable(String reason) {
        return new DurabilitySnapshot(true, false, 0, 0, Double.NaN, reason);
    }

    public static DurabilitySnapshot unknown() {
        return unknown("unknown");
    }

    public static DurabilitySnapshot unknown(String reason) {
        return new DurabilitySnapshot(false, false, 0, 0, Double.NaN, reason);
    }
}
