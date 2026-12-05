package dev.fugu.enchant;

import java.util.Collection;
import org.bukkit.Tag;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Weapon-like enchants from main + off hand (additive). Vanilla-compatible items contribute their
 * true level into the sum; Bridge applies the combined result.
 */
public final class CombatEnchantListener implements Listener {
    private final EnchantBridgeConfig config;

    public CombatEnchantListener(EnchantBridgeConfig config) {
        this.config = config;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        CombatReentryGuard.clear(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player attacker = null;
        if (event.getDamager() instanceof Player p) {
            attacker = p;
        } else if (event.getDamager() instanceof Projectile proj
                && proj.getShooter() instanceof Player p) {
            attacker = p;
        }
        if (attacker == null || CombatReentryGuard.isActive(attacker.getUniqueId())) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        ItemStack main = attacker.getInventory().getItemInMainHand();
        ItemStack off = attacker.getInventory().getItemInOffHand();
        if (!EnchantLevels.hasAny(main)
                && !EnchantLevels.hasAny(off)
                && !ConsumedEnchantStore.hasAny(attacker)) {
            return;
        }

        double bonus = 0.0;
        int sharpness = EnchantHands.mainOffProduct(attacker, Enchantment.SHARPNESS, config.softCap(Enchantment.SHARPNESS));
        if (sharpness > 0) {
            bonus += 0.5 * sharpness + 0.5;
        }
        int smite = EnchantHands.mainOffProduct(attacker, Enchantment.SMITE, config.softCap(Enchantment.SMITE));
        if (smite > 0 && isUndead(victim)) {
            bonus += 2.5 * smite * 2.0;
        }
        int bane = EnchantHands.mainOffProduct(attacker, Enchantment.BANE_OF_ARTHROPODS, config.softCap(Enchantment.BANE_OF_ARTHROPODS));
        if (bane > 0 && isArthropod(victim)) {
            bonus += 2.5 * bane * 2.0;
            int ticks =
                    config.clampFireTicks((int) Math.min(Integer.MAX_VALUE, 20L + 10L * (long) bane));
            victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, ticks, 3));
        }
        int impaling = EnchantHands.mainOffProduct(attacker, Enchantment.IMPALING, config.softCap(Enchantment.IMPALING));
        if (impaling > 0 && (victim.isInWater() || isAquatic(victim))) {
            bonus += 2.5 * impaling * 2.0;
        }

        boolean smash = isSmashAttack(attacker, event);
        int density = EnchantHands.mainOffProduct(attacker, Enchantment.DENSITY, config.softCap(Enchantment.DENSITY));
        if (density > 0 && smash) {
            float fall = Math.max(0f, attacker.getFallDistance());
            bonus += 0.5 * density * fall;
        }
        int breach = EnchantHands.mainOffProduct(attacker, Enchantment.BREACH, config.softCap(Enchantment.BREACH));
        if (breach > 0) {
            // Armor pierce approx: add % of current damage (soft-cap → breach-percent-at-max).
            double fraction = config.breachBonusFraction(breach);
            bonus += event.getDamage() * fraction;
        }

        if (bonus > 0) {
            event.setDamage(event.getDamage() + config.clampBonusDamage(bonus));
        }

        int fireAspect = EnchantHands.mainOffProduct(attacker, Enchantment.FIRE_ASPECT, config.softCap(Enchantment.FIRE_ASPECT));
        if (fireAspect > 0) {
            int ticks =
                    config.clampFireTicks((int) Math.min(Integer.MAX_VALUE, 80L * (long) fireAspect));
            victim.setFireTicks(Math.max(victim.getFireTicks(), ticks));
        }

        int knockback = EnchantHands.mainOffProduct(attacker, Enchantment.KNOCKBACK, config.softCap(Enchantment.KNOCKBACK));
        if (knockback > 0) {
            Vector dir =
                    victim.getLocation()
                            .toVector()
                            .subtract(attacker.getLocation().toVector());
            if (dir.lengthSquared() > 1.0e-6) {
                dir.normalize();
                double strength = config.clampKnockback(0.4 * knockback);
                victim.setVelocity(victim.getVelocity().add(dir.multiply(strength).setY(0.1)));
            }
        }

        int wind = EnchantHands.mainOffSum(attacker, Enchantment.WIND_BURST, config.softCap(Enchantment.WIND_BURST));
        if (wind > 0 && smash && event.getDamager() instanceof Player) {
            Vector up = attacker.getVelocity().clone();
            up.setY(Math.max(up.getY(), config.windBurstUp(wind)));
            Vector forward = attacker.getLocation().getDirection().multiply(config.windBurstForward(wind));
            attacker.setVelocity(up.add(forward));
            attacker.setFallDistance(0);
        }

        applySweeping(attacker, victim, event);
    }

    private void applySweeping(Player attacker, LivingEntity primary, EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player)
                || CombatReentryGuard.isActive(attacker.getUniqueId())) {
            return;
        }
        int softCap = config.softCap(Enchantment.SWEEPING_EDGE);
        int sweeping = EnchantHands.mainOffProduct(attacker, Enchantment.SWEEPING_EDGE, softCap);
        if (sweeping <= 0) {
            return;
        }

        if (event.getCause() == EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK) {
            int mainSweep =
                    EnchantHands.soft(
                            EnchantLevels.level(
                                    attacker.getInventory().getItemInMainHand(),
                                    Enchantment.SWEEPING_EDGE),
                            softCap);
            int extra = Math.max(0, sweeping - mainSweep);
            if (extra > 0) {
                double ratio = extra / (double) (extra + 1);
                event.setDamage(event.getDamage() + config.clampBonusDamage(event.getDamage() * ratio));
            }
            return;
        }
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) {
            return;
        }
        // Primary hit: scaled cone around the player (radius/angle grow with soft).
        double ratio = sweeping / (double) (sweeping + 1);
        double splash = config.clampBonusDamage(event.getFinalDamage() * ratio);
        splashSweep(attacker, primary, sweeping, softCap, splash);
    }

    private void splashSweep(
            Player attacker, LivingEntity primary, int soft, int softCap, double splash) {
        if (splash <= 0.05) {
            return;
        }
        double radius = config.sweepingRadius(soft, softCap);
        double angle = config.sweepingAngleDegrees(soft, softCap);
        if (radius <= 0.05 || angle <= 0.05) {
            return;
        }
        double halfAngle = angle / 2.0;
        Vector look = attacker.getLocation().getDirection().clone().setY(0);
        if (look.lengthSquared() < 1.0e-6) {
            look = new Vector(0, 0, 1);
        } else {
            look.normalize();
        }
        if (!CombatReentryGuard.tryEnter(attacker.getUniqueId())) {
            return;
        }
        try {
            Collection<Entity> nearby =
                    attacker.getWorld()
                            .getNearbyEntities(attacker.getLocation(), radius, radius, radius);
            for (Entity e : nearby) {
                if (!(e instanceof LivingEntity living)
                        || living.equals(primary)
                        || living.equals(attacker)) {
                    continue;
                }
                if (!living.isValid() || living.isDead()) {
                    continue;
                }
                if (!withinSweepCone(attacker, living, look, radius, halfAngle)) {
                    continue;
                }
                living.damage(splash, attacker);
            }
        } finally {
            CombatReentryGuard.exit(attacker.getUniqueId());
        }
    }

    private static boolean withinSweepCone(
            Player attacker, LivingEntity target, Vector lookFlat, double radius, double halfAngleDeg) {
        Vector to =
                target.getLocation()
                        .toVector()
                        .subtract(attacker.getLocation().toVector());
        if (to.lengthSquared() > radius * radius) {
            return false;
        }
        if (halfAngleDeg >= 180.0 - 1.0e-6) {
            return true; // full 360
        }
        Vector flat = to.clone().setY(0);
        if (flat.lengthSquared() < 1.0e-6) {
            return true;
        }
        flat.normalize();
        double dot = Math.max(-1.0, Math.min(1.0, lookFlat.dot(flat)));
        double deg = Math.toDegrees(Math.acos(dot));
        return deg <= halfAngleDeg;
    }

    private static boolean isSmashAttack(Player attacker, EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player)) {
            return false;
        }
        return attacker.getFallDistance() >= 1.5f
                && !attacker.isOnGround()
                && event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK;
    }

    /**
     * Level only when vanilla would not apply this enchant — except <b>blocks always bridge</b>
     * (gacha dirt/armor hats etc. must get effects). Hand / off-hand held armor also bridges
     * (vanilla armor enchants do not apply from hands).
     */
    static int bridgeLevel(ItemStack stack, Enchantment enchantment) {
        int level = EnchantLevels.level(stack, enchantment);
        if (level <= 0) {
            return 0;
        }
        if (stack.getType().isBlock()) {
            return level;
        }
        try {
            if (enchantment.canEnchantItem(stack)) {
                return 0;
            }
        } catch (Throwable ignored) {
            return level;
        }
        return level;
    }

    /** Bridge level for items held in hands (main/off): always use true level. */
    static int handBridgeLevel(ItemStack stack, Enchantment enchantment) {
        return EnchantLevels.level(stack, enchantment);
    }

    private static boolean isUndead(Entity entity) {
        try {
            return Tag.ENTITY_TYPES_UNDEAD.isTagged(entity.getType());
        } catch (Throwable ignored) {
            String n = entity.getType().name();
            return n.contains("ZOMBIE")
                    || n.contains("SKELETON")
                    || n.contains("WITHER")
                    || n.contains("PHANTOM")
                    || n.contains("DROWNED")
                    || n.equals("HUSK")
                    || n.equals("STRAY");
        }
    }

    private static boolean isArthropod(Entity entity) {
        try {
            return Tag.ENTITY_TYPES_ARTHROPOD.isTagged(entity.getType());
        } catch (Throwable ignored) {
            String n = entity.getType().name();
            return n.contains("SPIDER")
                    || n.contains("SILVERFISH")
                    || n.contains("BEE")
                    || n.contains("ENDERMITE");
        }
    }

    private static boolean isAquatic(Entity entity) {
        try {
            return Tag.ENTITY_TYPES_SENSITIVE_TO_IMPALING.isTagged(entity.getType());
        } catch (Throwable ignored) {
            return entity.isInWater();
        }
    }
}
