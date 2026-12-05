package dev.fugu.enchant;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Protection-family + Thorns. Worn armor uses true levels with vanilla store subtracted (Bridge
 * headroom only). Main/off hands count full true levels additively (vanilla armor enchants do not
 * apply from hands).
 */
public final class ArmorEnchantListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;

    public ArmorEnchantListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        CombatReentryGuard.clear(event.getPlayer().getUniqueId());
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
        if (isUnprotectableCause(cause)) {
            return;
        }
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
        if (cut <= 0) {
            return;
        }
        float remaining = reducedCombustSeconds(event.getDuration(), cut);
        if (remaining <= 0.0f) {
            event.setDuration(0.0f);
            event.setCancelled(true);
        } else {
            event.setDuration(remaining);
        }
    }

    static float reducedCombustSeconds(float durationSeconds, int cutTicks) {
        if (durationSeconds <= 0.0f) {
            return 0.0f;
        }
        if (cutTicks <= 0) {
            return durationSeconds;
        }
        float cutSeconds = cutTicks / 20.0f;
        return Math.max(0.0f, durationSeconds - cutSeconds);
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
        UUID victimId = victim.getUniqueId();
        UUID attackerId = attacker.getUniqueId();
        if (CombatReentryGuard.isActive(victimId) || CombatReentryGuard.isActive(attackerId)) {
            return;
        }
        int softCap = config.softCap(Enchantment.THORNS);
        long soft = 0L;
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
        int clampedSoft = (int) Math.min(Integer.MAX_VALUE, soft);
        double reflect = config.thornsReflectDamage(clampedSoft, softCap, incoming);
        if (reflect > 0) {
            if (!CombatReentryGuard.tryEnter(victimId)) {
                return;
            }
            try {
                attacker.damage(reflect, victim);
            } finally {
                CombatReentryGuard.exit(victimId);
            }
        }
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

    static boolean isUnprotectableCause(EntityDamageEvent.DamageCause cause) {
        if (cause == null) {
            return false;
        }
        return switch (cause) {
            case VOID, KILL, WORLD_BORDER, SUICIDE, SONIC_BOOM, STARVATION -> true;
            default -> false;
        };
    }
}
