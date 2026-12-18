package dev.fugu.life.skill;

import dev.fugu.life.core.LifeRepairCalculator;

/**
 * Pure field-repair judgment (spec 3.5): amount is
 * {@code max(1, floor(effectiveMax * pct / 100))} with 30% normally and 50% evolved.
 * No item is ever mutated by this model.
 */
public final class LifeRepairModel {

    public record RepairDecision(boolean allowed, String reasonCode,
                                 long repairAmount, long resultingDamage) {
    }

    private LifeRepairModel() {
    }

    public static RepairDecision evaluate(long effectiveMax, long currentDamage, boolean evolved,
                                          boolean unbreakable, boolean inCombatOrReserved,
                                          boolean otherTarget, boolean consentValid) {
        if (effectiveMax <= 0) {
            return new RepairDecision(false, "DENIED_INVALID_MAX_DURABILITY", 0L, currentDamage);
        }
        if (currentDamage < 0 || currentDamage > effectiveMax) {
            return new RepairDecision(false, "DENIED_DAMAGE_OUT_OF_RANGE", 0L, currentDamage);
        }
        if (inCombatOrReserved) {
            return new RepairDecision(false, "DENIED_COMBAT_OR_RESERVED", 0L, currentDamage);
        }
        if (otherTarget && !consentValid) {
            return new RepairDecision(false, "DENIED_CONSENT_INVALID", 0L, currentDamage);
        }
        if (unbreakable) {
            return new RepairDecision(false, "DENIED_UNBREAKABLE", 0L, currentDamage);
        }
        if (currentDamage == 0) {
            return new RepairDecision(false, "DENIED_NO_DAMAGE", 0L, 0L);
        }
        long amount = LifeRepairCalculator.repairAmount(effectiveMax, evolved);
        long resulting = LifeRepairCalculator.repairedDamage(currentDamage, effectiveMax, evolved);
        return new RepairDecision(true, "OK", amount, resulting);
    }
}
