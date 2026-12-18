package dev.fugu.gacha;

import org.bukkit.entity.Firework;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Slot fireworks are visual only — never deal damage or ignite. */
public final class SlotFxListener implements Listener {
    private final org.bukkit.NamespacedKey key;

    public SlotFxListener(JavaPlugin plugin) {
        this.key = SlotFx.safeFireworkKey(plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Firework firework && SlotFx.isSafeFirework(firework, key)) {
            event.setCancelled(true);
        }
    }

    /** B-248: remove only this chunk's tracked SlotFx ItemDisplays on unload. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkUnload(ChunkUnloadEvent event) {
        SlotFx.cleanupChunk(event.getChunk());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCombust(EntityCombustByEntityEvent event) {
        if (event.getCombuster() instanceof Firework firework && SlotFx.isSafeFirework(firework, key)) {
            event.setCancelled(true);
        }
    }
}
