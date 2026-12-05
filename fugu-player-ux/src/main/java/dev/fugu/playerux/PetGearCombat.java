package dev.fugu.playerux;

import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.SmallFireball;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;

/** Which hits pet armor and pet weapons touch, and the vanilla reduction. */
public final class PetGearCombat {
    private PetGearCombat() {}

    public static boolean armorApplies(EntityDamageEvent.DamageCause cause) {
        return cause != null
                && cause != EntityDamageEvent.DamageCause.VOID
                && cause != EntityDamageEvent.DamageCause.KILL
                && cause != EntityDamageEvent.DamageCause.SUICIDE;
    }

    /** Armor points and toughness. Freeze is included only when any worn piece is leather. */
    public static boolean armorPointsApply(EntityDamageEvent.DamageCause cause, boolean leatherWorn) {
        return armorPointsApply(cause, leatherWorn, false);
    }

    /**
     * {@code hotBlock} is magma or a campfire. Those arrive as {@code CONTACT} in 26.2 and do not
     * use armor points.
     */
    public static boolean armorPointsApply(
            EntityDamageEvent.DamageCause cause, boolean leatherWorn, boolean hotBlock) {
        if (hotBlock || cause == null) {
            return false;
        }
        if (cause == EntityDamageEvent.DamageCause.FREEZE) {
            return leatherWorn;
        }
        return switch (cause) {
            case CONTACT, ENTITY_ATTACK, ENTITY_SWEEP_ATTACK, PROJECTILE, BLOCK_EXPLOSION, ENTITY_EXPLOSION,
                    LIGHTNING, FALLING_BLOCK, THORNS, CUSTOM ->
                    true;
            default -> false;
        };
    }

    public static boolean weaponApplies(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.ENTITY_ATTACK;
    }

    /**
     * Summed enchantment-protection factor for the worn pieces. Generic protection is 1 per level,
     * fire / blast / projectile are 2, feather falling is 3. The result is capped at 20.
     */
    public static int epf(
            EntityDamageEvent.DamageCause cause,
            int protection,
            int fire,
            int blast,
            int projectile,
            int feather,
            boolean blazeFireball,
            boolean ghastFireball) {
        return epf(cause, protection, fire, blast, projectile, feather, blazeFireball, ghastFireball, false);
    }

    public static int epf(
            EntityDamageEvent.DamageCause cause,
            int protection,
            int fire,
            int blast,
            int projectile,
            int feather,
            boolean blazeFireball,
            boolean ghastFireball,
            boolean hotBlock) {
        if (cause == null) {
            return 0;
        }
        long total = 0L;
        if (genericProtection(cause)) {
            total += nonneg(protection);
        }
        if (fireCause(cause) || blazeFireball || hotBlock) {
            total += 2L * nonneg(fire);
        }
        if (cause == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                || cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION) {
            total += 2L * nonneg(blast);
        }
        if (cause == EntityDamageEvent.DamageCause.PROJECTILE || blazeFireball || ghastFireball) {
            total += 2L * nonneg(projectile);
        }
        if (cause == EntityDamageEvent.DamageCause.FALL) {
            total += 3L * nonneg(feather);
        }
        if (total <= 0L) {
            return 0;
        }
        return (int) Math.min(20L, total);
    }

    public static double mitigate(
            double damage,
            EntityDamageEvent.DamageCause cause,
            double armor,
            double toughness,
            int epf,
            boolean leatherWorn) {
        return mitigate(damage, cause, armor, toughness, epf, leatherWorn, false);
    }

    public static double mitigate(
            double damage,
            EntityDamageEvent.DamageCause cause,
            double armor,
            double toughness,
            int epf,
            boolean leatherWorn,
            boolean hotBlock) {
        double after =
                armorPointsApply(cause, leatherWorn, hotBlock)
                        ? PetArmorMath.afterArmor(damage, armor, toughness)
                        : nonNegative(damage);
        return PetArmorMath.afterMagic(after, epf);
    }

    public static double incoming(EntityDamageEvent event, ItemStack head, ItemStack chest, ItemStack legs) {
        if (event == null) {
            return 0;
        }
        Entity damager = event instanceof EntityDamageByEntityEvent by ? by.getDamager() : null;
        return incoming(event.getDamage(), event.getCause(), head, chest, legs, damager, hotBlock(event));
    }

    public static double incoming(
            double damage,
            EntityDamageEvent.DamageCause cause,
            ItemStack head,
            ItemStack chest,
            ItemStack legs,
            Entity damager,
            boolean hotBlock) {
        double armor = 0;
        double toughness = 0;
        int protection = 0;
        int fire = 0;
        int blast = 0;
        int projectile = 0;
        int feather = 0;
        boolean leather = false;
        for (ItemStack piece : new ItemStack[] {head, chest, legs}) {
            if (piece == null || piece.isEmpty()) {
                continue;
            }
            if (piece.getType().name().startsWith("LEATHER_")) {
                leather = true;
            }
            PetArmorMath.Stats stats = PetGearItems.armorStats(piece);
            armor += stats.points();
            toughness += stats.toughness();
            protection += PetGearItems.enchantLevel(piece, Enchantment.PROTECTION);
            fire += PetGearItems.enchantLevel(piece, Enchantment.FIRE_PROTECTION);
            blast += PetGearItems.enchantLevel(piece, Enchantment.BLAST_PROTECTION);
            projectile += PetGearItems.enchantLevel(piece, Enchantment.PROJECTILE_PROTECTION);
            feather += PetGearItems.enchantLevel(piece, Enchantment.FEATHER_FALLING);
        }
        boolean blaze = damager instanceof SmallFireball;
        boolean ghast = damager instanceof LargeFireball;
        int factor = epf(cause, protection, fire, blast, projectile, feather, blaze, ghast, hotBlock);
        return mitigate(damage, cause, armor, toughness, factor, leather, hotBlock);
    }

    /** Magma and campfire. The old damage causes for those blocks are not used. */
    public static boolean hotBlock(EntityDamageEvent event) {
        if (event == null) {
            return false;
        }
        try {
            if (event.getDamageSource() == null) {
                return false;
            }
            DamageType type = event.getDamageSource().getDamageType();
            return type == DamageType.HOT_FLOOR || type == DamageType.CAMPFIRE;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static double outgoing(double damage, double bonus) {
        if (!Double.isFinite(damage) || damage < 0 || !Double.isFinite(bonus) || bonus <= 0) {
            return Math.max(0, damage);
        }
        return damage + bonus;
    }

    public static boolean undead(EntityType type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case BOGGED, PARCHED, SKELETON, SKELETON_HORSE, STRAY, WITHER_SKELETON, CAMEL_HUSK, DROWNED, HUSK,
                    ZOGLIN, ZOMBIE, ZOMBIE_HORSE, ZOMBIE_NAUTILUS, ZOMBIE_VILLAGER, ZOMBIFIED_PIGLIN, PHANTOM,
                    WITHER ->
                    true;
            default -> false;
        };
    }

    public static boolean arthropod(EntityType type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case BEE, CAVE_SPIDER, ENDERMITE, SILVERFISH, SPIDER -> true;
            default -> false;
        };
    }

    private static boolean genericProtection(EntityDamageEvent.DamageCause cause) {
        return cause != EntityDamageEvent.DamageCause.STARVATION
                && cause != EntityDamageEvent.DamageCause.VOID
                && cause != EntityDamageEvent.DamageCause.KILL
                && cause != EntityDamageEvent.DamageCause.SUICIDE
                && cause != EntityDamageEvent.DamageCause.SONIC_BOOM;
    }

    private static boolean fireCause(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.FIRE
                || cause == EntityDamageEvent.DamageCause.FIRE_TICK
                || cause == EntityDamageEvent.DamageCause.LAVA;
    }

    private static int nonneg(int level) {
        return Math.max(0, level);
    }

    private static double nonNegative(double damage) {
        if (!Double.isFinite(damage)) {
            return 0;
        }
        return Math.max(0, damage);
    }
}
