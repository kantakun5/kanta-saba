package dev.fugu.mob;

import org.bukkit.Chunk;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Keeps enemy HP holograms in sync after spawn / damage / heal. */
final class HealthNametagListener implements Listener {
    private final JavaPlugin plugin;
    private final MobBridgeConfig config;
    private final HealthNametagService nametags;

    HealthNametagListener(JavaPlugin plugin, MobBridgeConfig config, HealthNametagService nametags) {
        this.plugin = plugin;
        this.config = config;
        this.nametags = nametags;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (event.getEntity() instanceof LivingEntity mob) {
            applyNextTick(mob);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof LivingEntity mob) {
            applyNextTick(mob);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHeal(EntityRegainHealthEvent event) {
        if (event.getEntity() instanceof LivingEntity mob) {
            applyNextTick(mob);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPotion(EntityPotionEffectEvent event) {
        if (event.getEntity() instanceof LivingEntity mob) {
            applyNextTick(mob);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRemove(EntityRemoveEvent event) {
        if (!config.healthNametag()) {
            return;
        }
        nametags.remove(event.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!config.healthNametag()) {
            return;
        }
        Chunk chunk = event.getChunk();
        for (Entity entity : chunk.getEntities()) {
            if (entity instanceof LivingEntity mob && HealthNametag.isEnemy(mob)) {
                nametags.apply(mob);
            }
        }
    }

    private void applyNextTick(LivingEntity mob) {
        if (!config.healthNametag() || !HealthNametag.isEnemy(mob) || !plugin.isEnabled()) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> nametags.apply(mob));
    }
}
