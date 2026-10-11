package dev.fugu.playerux;

import org.bukkit.event.entity.EntityDamageEvent;

/** Which damage causes pet armor and pet weapons touch. */
public final class PetGearCombat {
    private PetGearCombat() {}

    public static boolean armorApplies(EntityDamageEvent.DamageCause cause) {
        return cause != null
                && cause != EntityDamageEvent.DamageCause.VOID
                && cause != EntityDamageEvent.DamageCause.KILL
                && cause != EntityDamageEvent.DamageCause.SUICIDE;
    }

    public static boolean weaponApplies(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.ENTITY_ATTACK;
    }

    public static double incoming(double damage, double reductionPercent) {
        return PetArmorMath.reducedDamage(damage, reductionPercent);
    }

    public static double outgoing(double damage, double bonus) {
        if (!Double.isFinite(damage) || damage < 0 || !Double.isFinite(bonus) || bonus <= 0) {
            return Math.max(0, damage);
        }
        return damage + bonus;
    }
}
