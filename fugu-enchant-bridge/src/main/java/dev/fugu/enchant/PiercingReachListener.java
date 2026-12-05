package dev.fugu.enchant;

import java.util.Collection;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * Piercing on swords/bows: reach += meters, melee line pierce, (arrows handled in ranged
 * listener).
 */
public final class PiercingReachListener implements Listener {
    private final EnchantBridgeConfig config;
    private final JavaPlugin plugin;
    private final NamespacedKey keyEntityReach;
    private final NamespacedKey keyBlockReach;
    private BukkitTask reachTask;

    public PiercingReachListener(EnchantBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.plugin = plugin;
        this.keyEntityReach = new NamespacedKey(plugin, "bridge_pierce_entity_reach");
        this.keyBlockReach = new NamespacedKey(plugin, "bridge_pierce_block_reach");
    }

    public void start() {
        reachTask =
                plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickReach, 40L, 10L);
    }

    public void stop() {
        if (reachTask != null) {
            reachTask.cancel();
            reachTask = null;
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            clearReach(player);
        }
    }

    private void tickReach() {
        if (!config.enabled()) {
            return;
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            refreshReach(player);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshReach(event.getPlayer()));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clearReach(event.getPlayer());
        CombatReentryGuard.clear(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshReach(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        plugin.getServer().getScheduler().runTask(plugin, () -> refreshReach(event.getPlayer()));
    }

    void refreshReach(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!config.enabled()) {
            clearReach(player);
            return;
        }
        int soft =
                EnchantHands.mainOffProduct(
                        player, Enchantment.PIERCING, config.softCap(Enchantment.PIERCING));
        double meters = config.piercingMeters(soft);
        setReach(player, Attribute.ENTITY_INTERACTION_RANGE, keyEntityReach, meters);
        setReach(player, Attribute.BLOCK_INTERACTION_RANGE, keyBlockReach, meters);
    }

    private void clearReach(Player player) {
        setReach(player, Attribute.ENTITY_INTERACTION_RANGE, keyEntityReach, 0.0);
        setReach(player, Attribute.BLOCK_INTERACTION_RANGE, keyBlockReach, 0.0);
    }

    private static void setReach(
            Player player, Attribute attribute, NamespacedKey key, double amount) {
        AttributeInstance inst = player.getAttribute(attribute);
        if (inst == null) {
            return;
        }
        AttributeModifier existing = inst.getModifier(key);
        if (existing != null) {
            inst.removeModifier(existing);
        }
        if (amount <= 0.05) {
            return;
        }
        inst.addModifier(
                new AttributeModifier(
                        key, amount, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
    }

    /** Melee: hit extras along look ray within pierce meters. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMeleePierce(EntityDamageByEntityEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getDamager() instanceof Player attacker)) {
            return;
        }
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity primary)) {
            return;
        }
        if (CombatReentryGuard.isActive(attacker.getUniqueId())) {
            return;
        }
        if (attacker.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        int soft =
                EnchantHands.mainOffProduct(
                        attacker, Enchantment.PIERCING, config.softCap(Enchantment.PIERCING));
        double meters = config.piercingMeters(soft);
        if (meters < 0.5) {
            return;
        }
        double splash = event.getFinalDamage();
        if (splash <= 0.05) {
            return;
        }
        Vector dir = attacker.getEyeLocation().getDirection().normalize();
        if (!CombatReentryGuard.tryEnter(attacker.getUniqueId())) {
            return;
        }
        try {
            Collection<Entity> nearby =
                    attacker.getWorld()
                            .getNearbyEntities(
                                    attacker.getEyeLocation(), meters, meters, meters);
            for (Entity e : nearby) {
                if (!(e instanceof LivingEntity living)
                        || living.equals(primary)
                        || living.equals(attacker)) {
                    continue;
                }
                if (!living.isValid() || living.isDead()) {
                    continue;
                }
                if (!alongLookRay(attacker, living, dir, meters)) {
                    continue;
                }
                living.damage(splash, attacker);
            }
        } finally {
            CombatReentryGuard.exit(attacker.getUniqueId());
        }
    }

    private static boolean alongLookRay(
            Player attacker, LivingEntity target, Vector look, double meters) {
        Vector to =
                target.getEyeLocation()
                        .toVector()
                        .subtract(attacker.getEyeLocation().toVector());
        double dist = to.length();
        if (dist > meters || dist < 0.05) {
            return false;
        }
        Vector flat = to.clone().normalize();
        double dot = Math.max(-1.0, Math.min(1.0, look.dot(flat)));
        // ~25° cone along look
        if (dot < 0.9) {
            return false;
        }
        // Must not be fully blocked by solid before the target (allow soft pass-through feel).
        RayTraceResult blockHit =
                attacker.getWorld()
                        .rayTraceBlocks(
                                attacker.getEyeLocation(),
                                look,
                                dist,
                                FluidCollisionMode.NEVER,
                                true);
        if (blockHit != null && blockHit.getHitBlock() != null) {
            double blockDist =
                    blockHit.getHitPosition().distance(attacker.getEyeLocation().toVector());
            if (blockDist + 0.35 < dist) {
                return false;
            }
        }
        return true;
    }
}
