package dev.fugu.rpg.jobskill;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Weaponsmith 砥ぎ: next N melee hits deal extra damage. */
public final class JobSkillHitListener implements Listener {
    static final int HITS = 3;
    static final double BONUS = 1.35;

    private final Map<UUID, Integer> remaining = new ConcurrentHashMap<>();

    public void arm(Player player) {
        arm(player, HITS);
    }

    public void arm(Player player, int hits) {
        remaining.put(player.getUniqueId(), Math.max(1, hits));
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player player)) {
            return;
        }
        Integer left = remaining.get(player.getUniqueId());
        if (left == null || left <= 0) {
            return;
        }
        event.setDamage(event.getDamage() * BONUS);
        if (left <= 1) {
            remaining.remove(player.getUniqueId());
            player.sendMessage("§e[JobSkill] 砥ぎが切れた");
        } else {
            remaining.put(player.getUniqueId(), left - 1);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        remaining.remove(event.getPlayer().getUniqueId());
    }
}
