package dev.fugu.playerux;

import java.util.Map;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;

public final class CombatTracker implements Listener {
    private final Map<UUID, Long> lastDamagedMs;

    public CombatTracker(Map<UUID, Long> lastDamagedMs) {
        this.lastDamagedMs = lastDamagedMs;
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            lastDamagedMs.put(player.getUniqueId(), System.currentTimeMillis());
        }
    }
}
