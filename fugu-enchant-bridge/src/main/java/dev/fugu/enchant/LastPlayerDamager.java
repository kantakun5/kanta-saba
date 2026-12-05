package dev.fugu.enchant;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Tracks the last player who damaged a living entity so Looting still works when
 * {@code LivingEntity#getKiller()} is null (projectile / delayed-kill edge cases).
 */
public final class LastPlayerDamager implements Listener {
    private static final long STALE_MS = 15_000L;
    static final long EXPIRY_MS = 60_000L;
    static final int SWEEP_THRESHOLD = 128;
    private static final Map<UUID, Hit> HITS = new ConcurrentHashMap<>();

    private final JavaPlugin plugin;

    private record Hit(UUID playerId, long atMs) {}

    public LastPlayerDamager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public static void remember(LivingEntity victim, Player attacker) {
        if (victim == null || attacker == null) {
            return;
        }
        remember(victim.getUniqueId(), attacker.getUniqueId(), System.currentTimeMillis());
    }

    static void remember(UUID victimId, UUID attackerId, long nowMs) {
        if (victimId == null || attackerId == null) {
            return;
        }
        HITS.put(victimId, new Hit(attackerId, nowMs));
        if (HITS.size() >= SWEEP_THRESHOLD) {
            sweepExpired(nowMs);
        }
    }

    static int sweepExpired(long nowMs) {
        int before = HITS.size();
        HITS.entrySet().removeIf(entry -> nowMs - entry.getValue().atMs() > EXPIRY_MS);
        return Math.max(0, before - HITS.size());
    }

    static int size() {
        return HITS.size();
    }

    public static void clear() {
        HITS.clear();
    }

    public static Player resolve(LivingEntity victim) {
        if (victim == null) {
            return null;
        }
        Player killer = victim.getKiller();
        if (killer != null && killer.isOnline()) {
            return killer;
        }
        Hit hit = HITS.get(victim.getUniqueId());
        if (hit == null) {
            return null;
        }
        if (System.currentTimeMillis() - hit.atMs() > STALE_MS) {
            HITS.remove(victim.getUniqueId());
            return null;
        }
        Player player = Bukkit.getPlayer(hit.playerId());
        return player != null && player.isOnline() ? player : null;
    }

    public static void forget(LivingEntity victim) {
        if (victim != null) {
            HITS.remove(victim.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        Player attacker = null;
        if (event.getDamager() instanceof Player p) {
            attacker = p;
        } else if (event.getDamager() instanceof Projectile proj
                && proj.getShooter() instanceof Player p) {
            attacker = p;
        }
        if (attacker != null) {
            remember(victim, attacker);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        plugin.getServer().getScheduler().runTask(plugin, () -> forget(entity));
    }
}
