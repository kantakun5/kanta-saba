package dev.fugu.enchant;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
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
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Weapon-like enchants from main × off hand (product when both). Vanilla-compatible items still
 * contribute their true level into the product; Bridge applies the combined result.
 */
public final class CombatEnchantListener implements Listener {
    /** One sweep generation only; splash damage must not trigger another sweep cone. */
    static final int MAX_SWEEP_DEPTH = 1;

    private static final ThreadLocal<Integer> SWEEP_DEPTH = ThreadLocal.withInitial(() -> 0);

    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    /** Earliest fire ticks seen before an attack, per victim, for the next-tick total cap. */
    private final Map<UUID, Integer> fireCapBefore = new ConcurrentHashMap<>();
    private final Set<UUID> fireCapScheduled = ConcurrentHashMap.newKeySet();

    public CombatEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (!config.enabled()) {
            return;
        }
        // B-131 PC-05: reflected THORNS damage is not a weapon hit. It carries the original
        // victim as the causing entity, so without this guard Sharpness/Fire/Knockback/Sweeping
        // would amplify a reflection and could start another damage chain.
        if (!appliesToDamageCause(event.getCause())) {
            return;
        }
        Player attacker = null;
        if (event.getDamager() instanceof Player p) {
            attacker = p;
        } else if (event.getDamager() instanceof Projectile proj
                && proj.getShooter() instanceof Player p) {
            attacker = p;
        }
        if (attacker == null) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        ItemStack main = attacker.getInventory().getItemInMainHand();
        ItemStack off = attacker.getInventory().getItemInOffHand();
        if (!EnchantLevels.hasAny(main) && !EnchantLevels.hasAny(off)) {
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
            // Long math: bane can be 4,194,304 and 10*bane must not wrap before the cap.
            int ticks = config.clampFireTicks(20L + 10L * bane);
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
            // Vanilla may apply its saved Lv255 Fire Aspect after this event. Capture the
            // pre-attack fire and re-cap the final total on the next tick.
            scheduleFireCap(victim);
            int ticks = config.clampFireTicks(80L * fireAspect);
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

        int windRaw =
                EnchantHands.mainOffProduct(
                        attacker, Enchantment.WIND_BURST, config.softCap(Enchantment.WIND_BURST));
        int wind = windBurstPower(windRaw, config.windBurstLevelCap());
        if (wind > 0 && smash && event.getDamager() instanceof Player) {
            // B-131: input level is capped (default 16) → up 6.45 / forward 2.4 at the ceiling.
            Vector up = attacker.getVelocity().clone();
            up.setY(Math.max(up.getY(), windBurstUpSpeed(wind)));
            Vector forward =
                    attacker.getLocation().getDirection().multiply(windBurstForwardSpeed(wind));
            attacker.setVelocity(up.add(forward));
            attacker.setFallDistance(0);
        }

        applySweeping(attacker, victim, event);
    }

    private void applySweeping(Player attacker, LivingEntity primary, EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player)) {
            return;
        }
        // Re-entry guard: splashSweep damages other entities with ENTITY_ATTACK, which would
        // otherwise call this method again recursively. One generation only (Vanilla sweep-like).
        if (!canApplySweeping(primary.equals(attacker), SWEEP_DEPTH.get())) {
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
                // Double denominator: sweeping+1 must not wrap when the product is huge.
                double ratio = extra / (double) (extra + 1.0);
                event.setDamage(event.getDamage() + config.clampBonusDamage(event.getDamage() * ratio));
            }
            return;
        }
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) {
            return;
        }
        // Primary hit: scaled cone around the player (radius/angle grow with soft, capped at 8m).
        double ratio = sweeping / (double) (sweeping + 1.0);
        double splash = config.clampBonusDamage(event.getFinalDamage() * ratio);
        // The finally always restores the depth, including when a damage call throws.
        guardedSweepDepth(
                () -> {
                    splashSweep(attacker, primary, sweeping, softCap, splash);
                    return 0;
                });
    }

    /**
     * Cap the attack's final fire after vanilla/other listeners have run. Pre-existing fire above
     * the cap is preserved (an attack must not put out lava fire); for an unlit victim the result
     * is at most the configured cap.
     */
    static int capAttackFireTicks(int after, int before, int cap) {
        int safeCap = Math.max(0, cap);
        int floor = Math.max(0, before);
        return Math.min(Math.max(0, after), Math.max(safeCap, floor));
    }

    private void scheduleFireCap(LivingEntity victim) {
        UUID id = victim.getUniqueId();
        int before = Math.max(0, victim.getFireTicks());
        fireCapBefore.merge(id, before, Math::min);
        if (!fireCapScheduled.add(id)) {
            return; // one task per victim per tick; the earliest pre-fire value is kept
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            fireCapScheduled.remove(id);
                            Integer earliest = fireCapBefore.remove(id);
                            if (earliest == null || !victim.isValid()) {
                                return;
                            }
                            victim.setFireTicks(
                                    capAttackFireTicks(
                                            victim.getFireTicks(),
                                            earliest,
                                            config.fireTicksCap()));
                        });
    }

    /** True when a sweep generation may run: not self-targeted and not already inside a sweep. */
    static boolean canApplySweeping(boolean selfTarget, int depth) {
        return !selfTarget && depth < MAX_SWEEP_DEPTH;
    }

    /** Runs one sweep generation and restores the depth in a finally block. */
    static int guardedSweepDepth(IntSupplier action) {
        int depth = SWEEP_DEPTH.get();
        SWEEP_DEPTH.set(depth + 1);
        try {
            return action == null ? 0 : action.getAsInt();
        } finally {
            SWEEP_DEPTH.set(depth);
        }
    }

    static int sweepDepth() {
        return SWEEP_DEPTH.get();
    }

    static void resetSweepDepth() {
        SWEEP_DEPTH.remove();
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

    /** THORNS-tagged reflection must not be treated as a new weapon hit. */
    static boolean appliesToDamageCause(EntityDamageEvent.DamageCause cause) {
        return cause != EntityDamageEvent.DamageCause.THORNS;
    }

    /** B-131: clamp Wind Burst's two-hand product to the locked input ceiling (16). */
    static int windBurstPower(int rawPower, int levelCap) {
        int cap = levelCap <= 0 ? EnchantBridgeConfig.MAX_WIND_BURST_LEVEL_CAP : levelCap;
        return Math.min(Math.max(0, cap), Math.max(0, rawPower));
    }

    static double windBurstUpSpeed(int wind) {
        return 0.85 + 0.35 * Math.max(0, wind);
    }

    static double windBurstForwardSpeed(int wind) {
        return 0.15 * Math.max(0, wind);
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
