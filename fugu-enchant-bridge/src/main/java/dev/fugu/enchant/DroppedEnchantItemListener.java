package dev.fugu.enchant;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Marks Bridge-enchant items on the ground (Q-drop, death, container, expire) with purple mist,
 * prevents despawn, and restores the full stack (true-level PDC + lore) on pickup.
 */
public final class DroppedEnchantItemListener implements Listener {
    private final JavaPlugin plugin;
    private final EnchantLoreService lore;
    private final DropRecoveryConfig config;
    private final Set<UUID> tracked = ConcurrentHashMap.newKeySet();
    private BukkitTask particleTask;

    public DroppedEnchantItemListener(
            JavaPlugin plugin, EnchantLoreService lore, DropRecoveryConfig config) {
        this.plugin = plugin;
        this.lore = lore;
        this.config = config;
    }

    public void start() {
        if (!config.enabled()) {
            return;
        }
        particleTask =
                plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickParticles, 1L, 4L);
    }

    public void stop() {
        if (particleTask != null) {
            particleTask.cancel();
            particleTask = null;
        }
        tracked.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        track(event.getItemDrop());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(ItemSpawnEvent event) {
        track(event.getEntity());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMerge(ItemMergeEvent event) {
        if (BridgeDropMarker.isMarked(event.getEntity())
                || BridgeDropMarker.isMarked(event.getTarget())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        restoreOnto(event.getItem(), event.getRemaining() > 0);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryPickup(InventoryPickupItemEvent event) {
        restoreOnto(event.getItem(), null);
    }

    static boolean shouldKeepMarkerAfterInventoryPickup(int stackAmount) {
        return stackAmount > 1;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDespawn(ItemDespawnEvent event) {
        if (BridgeDropMarker.isMarked(event.getEntity())) {
            event.setCancelled(true);
            return;
        }
        tracked.remove(event.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityRemove(EntityRemoveEvent event) {
        if (event.getEntity() != null) {
            tracked.remove(event.getEntity().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (!config.enabled()) {
            return;
        }
        for (Entity entity : event.getEntities()) {
            if (entity instanceof Item item && BridgeDropMarker.isMarked(item)) {
                tracked.add(item.getUniqueId());
            }
        }
    }

    private void track(Item entity) {
        if (!config.enabled() || entity == null) {
            return;
        }
        if (BridgeDropMarker.isMarked(entity)) {
            tracked.add(entity.getUniqueId());
            return;
        }
        ItemStack stack = entity.getItemStack();
        if (!BridgeDropMarker.qualifies(stack)) {
            return;
        }
        BridgeDropMarker.mark(entity, stack.clone());
        tracked.add(entity.getUniqueId());
    }

    private void restoreOnto(Item entity, Boolean explicitPartial) {
        if (!config.enabled() || entity == null) {
            return;
        }
        if (!BridgeDropMarker.isMarked(entity)) {
            return;
        }
        ItemStack restored;
        try {
            restored = BridgeDropMarker.restore(entity);
        } catch (RuntimeException ex) {
            BridgeDropMarker.clear(entity);
            tracked.remove(entity.getUniqueId());
            return;
        }
        if (restored == null || restored.getType().isAir()) {
            BridgeDropMarker.clear(entity);
            tracked.remove(entity.getUniqueId());
            return;
        }
        ItemStack current = entity.getItemStack();
        if (current != null && current.getAmount() > 0 && restored.getAmount() != current.getAmount()) {
            restored.setAmount(current.getAmount());
        }
        lore.refresh(restored);
        entity.setItemStack(restored);
        boolean keepMarker =
                explicitPartial != null
                        ? explicitPartial
                        : shouldKeepMarkerAfterInventoryPickup(restored.getAmount());
        if (!keepMarker) {
            BridgeDropMarker.clear(entity);
            tracked.remove(entity.getUniqueId());
        }
    }

    private void tickParticles() {
        if (!config.particles()) {
            return;
        }
        tracked.removeIf(
                uuid -> {
                    Entity entity = Bukkit.getEntity(uuid);
                    if (!(entity instanceof Item item) || !item.isValid()) {
                        return true;
                    }
                    if (!BridgeDropMarker.isMarked(item)) {
                        return true;
                    }
                    var loc = item.getLocation().add(0, 0.25, 0);
                    var world = item.getWorld();
                    world.spawnParticle(Particle.WITCH, loc, 2, 0.15, 0.1, 0.15, 0.0);
                    world.spawnParticle(Particle.ENCHANT, loc, 6, 0.35, 0.25, 0.35, 0.8);
                    return false;
                });
    }
}
