package dev.fugu.enchant;

import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Protection-family + Thorns. Worn armor uses true levels with vanilla store subtracted (Bridge
 * headroom only). Main/off hands count full true levels additively (vanilla armor enchants do not
 * apply from hands).
 */
public final class ArmorEnchantListener implements Listener {
    /**
     * Maximum number of Thorns reflection layers. 1 = the first hit may reflect, but a reflected
     * THORNS hit never reflects again. The 500% rate stays as the user chose it.
     */
    static final int MAX_REFLECT_DEPTH = 1;

    /** Per-thread reflection depth; damage() is synchronous, so this covers nested events. */
    private static final ThreadLocal<Integer> REFLECT_DEPTH = ThreadLocal.withInitial(() -> 0);

    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;

    public ArmorEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        EntityDamageEvent.DamageCause cause = event.getCause();
        double flat = 0.0;
        // Worn armor: true Lv − vanilla store (headroom). Hands: full true levels.
        for (ItemStack armor : player.getInventory().getArmorContents()) {
            flat += protectionFlatBridged(armor, cause);
        }
        // Hands: true levels, main+off sum (no multiply).
        flat += handsProtectionFlat(player, cause);
        flat = config.clampFlatProtection(flat);
        if (flat > 0) {
            event.setDamage(Math.max(0.0, event.getDamage() - flat));
        }

        int fireSoft =
                EnchantHands.gearPowerSum(
                        player, Enchantment.FIRE_PROTECTION, config.softCap(Enchantment.FIRE_PROTECTION));
        if (fireSoft > 0 && isFireCause(cause)) {
            int ticks = player.getFireTicks();
            if (ticks > 0) {
                int cut = config.fireBurnReduceTicks(fireSoft);
                player.setFireTicks(Math.max(0, ticks - cut));
            }
        }
        int blastSoft =
                EnchantHands.gearPowerSum(
                        player, Enchantment.BLAST_PROTECTION, config.softCap(Enchantment.BLAST_PROTECTION));
        if (blastSoft > 0 && isBlastCause(cause)) {
            double cut = config.blastKnockbackReduce(blastSoft);
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                Vector v = player.getVelocity();
                                double speed = v.length();
                                if (speed <= 1.0e-6) {
                                    return;
                                }
                                double next = Math.max(0.0, speed - cut);
                                if (next <= 1.0e-6) {
                                    player.setVelocity(new Vector(0, 0, 0));
                                } else {
                                    player.setVelocity(v.multiply(next / speed));
                                }
                            });
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCombust(EntityCombustEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        int fireSoft =
                EnchantHands.gearPowerSum(
                        player, Enchantment.FIRE_PROTECTION, config.softCap(Enchantment.FIRE_PROTECTION));
        if (fireSoft <= 0) {
            return;
        }
        int cut = config.fireBurnReduceTicks(fireSoft);
        float duration = event.getDuration();
        event.setDuration(Math.max(0.0f, duration - cut));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onThorns(EntityDamageByEntityEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        if (!(event.getDamager() instanceof LivingEntity attacker)) {
            return;
        }
        // THORNS-tagged damage (ours or vanilla's), self hits and nested reflections never reflect
        // again. Without this, two 5-piece Thorns players at high soft levels recurse forever.
        int depthNow = REFLECT_DEPTH.get();
        if (!canReflect(
                event.getCause(),
                attacker.getUniqueId().equals(victim.getUniqueId()),
                depthNow)) {
            if (event.getCause() != EntityDamageEvent.DamageCause.THORNS
                    && depthNow >= MAX_REFLECT_DEPTH) {
                plugin.getLogger().fine("Thorns reflection depth exceeded for " + victim.getName());
            }
            return;
        }
        int softCap = config.softCap(Enchantment.THORNS);
        int soft = 0;
        int pieces = 0;
        // Armor 4 + offhand only (5 slots × 20% = 100%). Main hand ignored.
        for (ItemStack armor : victim.getInventory().getArmorContents()) {
            int pieceSoft =
                    EnchantHands.effectSoft(armor, Enchantment.THORNS, softCap, true);
            if (pieceSoft > 0) {
                pieces++;
                soft += pieceSoft;
            }
        }
        int offSoft =
                EnchantHands.soft(
                        EnchantLevels.level(
                                victim.getInventory().getItemInOffHand(), Enchantment.THORNS),
                        softCap);
        if (offSoft > 0) {
            pieces++;
            soft += offSoft;
        }
        int consumedSoft = EnchantHands.consumed(victim, Enchantment.THORNS, softCap);
        if (consumedSoft > 0) {
            pieces++;
            soft += consumedSoft;
        }
        if (pieces <= 0) {
            return;
        }
        double chance = config.thornsProcChance(pieces);
        if (ThreadLocalRandom.current().nextDouble() >= chance) {
            return;
        }
        double incoming = Math.max(event.getFinalDamage(), event.getDamage());
        double reflect = config.thornsReflectDamage(soft, softCap, incoming);
        if (reflect <= 0) {
            return;
        }
        DamageSource source;
        try {
            source = thornsDamageSource(victim);
        } catch (RuntimeException | LinkageError ex) {
            source = null; // very old API without DamageType.THORNS; depth guard is still enough
        }
        int depth = REFLECT_DEPTH.get();
        REFLECT_DEPTH.set(depth + 1);
        try {
            if (source != null) {
                attacker.damage(reflect, source);
            } else {
                attacker.damage(reflect, victim);
            }
        } finally {
            REFLECT_DEPTH.set(depth);
        }
    }

    /** True when a Thorns reflection may run at this depth/cause. */
    static boolean canReflect(
            EntityDamageEvent.DamageCause cause, boolean selfInflicted, int depth) {
        if (cause == EntityDamageEvent.DamageCause.THORNS) {
            return false;
        }
        if (selfInflicted) {
            return false;
        }
        return depth < MAX_REFLECT_DEPTH;
    }

    /**
     * THORNS-tagged damage source, matching vanilla. Vanilla and this Bridge both ignore THORNS
     * damage, so a reflected hit cannot bounce back.
     */
    static DamageSource thornsDamageSource(Player victim) {
        return DamageSource.builder(DamageType.THORNS)
                .withCausingEntity(victim)
                .withDirectEntity(victim)
                .build();
    }

    private double handsProtectionFlat(Player player, EntityDamageEvent.DamageCause cause) {
        double flat = 0.0;
        int prot =
                EnchantHands.mainOffSum(
                        player, Enchantment.PROTECTION, config.softCap(Enchantment.PROTECTION));
        if (prot > 0) {
            flat += config.protectionPerLevel() * prot;
        }
        if (isFallCause(cause)) {
            int ff =
                    EnchantHands.mainOffSum(
                            player, Enchantment.FEATHER_FALLING, config.softCap(Enchantment.FEATHER_FALLING));
            if (ff > 0) {
                flat += config.featherFallingPerLevel() * ff;
            }
        }
        if (isFireCause(cause)) {
            int fp =
                    EnchantHands.mainOffSum(
                            player, Enchantment.FIRE_PROTECTION, config.softCap(Enchantment.FIRE_PROTECTION));
            if (fp > 0) {
                flat += config.fireProtectionPerLevel() * fp;
            }
        }
        if (isBlastCause(cause)) {
            int bp =
                    EnchantHands.mainOffSum(
                            player, Enchantment.BLAST_PROTECTION, config.softCap(Enchantment.BLAST_PROTECTION));
            if (bp > 0) {
                flat += config.blastProtectionPerLevel() * bp;
            }
        }
        if (isProjectileCause(cause)) {
            int pp =
                    EnchantHands.mainOffSum(
                            player,
                            Enchantment.PROJECTILE_PROTECTION,
                            config.softCap(Enchantment.PROJECTILE_PROTECTION));
            if (pp > 0) {
                flat += config.projectileProtectionPerLevel() * pp;
            }
        }
        return flat;
    }

    double protectionFlatBridged(ItemStack stack, EntityDamageEvent.DamageCause cause) {
        double flat = 0.0;
        int prot =
                EnchantHands.effectSoft(
                        stack, Enchantment.PROTECTION, config.softCap(Enchantment.PROTECTION), true);
        if (prot > 0) {
            flat += config.protectionPerLevel() * prot;
        }
        if (isFallCause(cause)) {
            int ff =
                    EnchantHands.effectSoft(
                            stack,
                            Enchantment.FEATHER_FALLING,
                            config.softCap(Enchantment.FEATHER_FALLING),
                            true);
            if (ff > 0) {
                flat += config.featherFallingPerLevel() * ff;
            }
        }
        if (isFireCause(cause)) {
            int fp =
                    EnchantHands.effectSoft(
                            stack,
                            Enchantment.FIRE_PROTECTION,
                            config.softCap(Enchantment.FIRE_PROTECTION),
                            true);
            if (fp > 0) {
                flat += config.fireProtectionPerLevel() * fp;
            }
        }
        if (isBlastCause(cause)) {
            int bp =
                    EnchantHands.effectSoft(
                            stack,
                            Enchantment.BLAST_PROTECTION,
                            config.softCap(Enchantment.BLAST_PROTECTION),
                            true);
            if (bp > 0) {
                flat += config.blastProtectionPerLevel() * bp;
            }
        }
        if (isProjectileCause(cause)) {
            int pp =
                    EnchantHands.effectSoft(
                            stack,
                            Enchantment.PROJECTILE_PROTECTION,
                            config.softCap(Enchantment.PROJECTILE_PROTECTION),
                            true);
            if (pp > 0) {
                flat += config.projectileProtectionPerLevel() * pp;
            }
        }
        return flat;
    }

    static boolean isFallCause(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.FALL;
    }

    static boolean isFireCause(EntityDamageEvent.DamageCause cause) {
        return switch (cause) {
            case FIRE, FIRE_TICK, LAVA, HOT_FLOOR -> true;
            default -> {
                try {
                    yield cause == EntityDamageEvent.DamageCause.valueOf("CAMPFIRE");
                } catch (IllegalArgumentException ex) {
                    yield false;
                }
            }
        };
    }

    static boolean isBlastCause(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                || cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION;
    }

    static boolean isProjectileCause(EntityDamageEvent.DamageCause cause) {
        return cause == EntityDamageEvent.DamageCause.PROJECTILE;
    }
}
