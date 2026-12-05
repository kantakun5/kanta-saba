package dev.fugu.paper.reward;

import java.util.Objects;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.projectiles.ProjectileSource;

/** Progress listeners for daily challenges (D-033 MVP). */
public final class DailyChallengeListener implements Listener {
    private final DailyChallengeService service;

    public DailyChallengeListener(DailyChallengeService service) {
        this.service = Objects.requireNonNull(service);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        service.ensureFor(new dev.fugu.contracts.ids.PlayerId(event.getPlayer().getUniqueId().toString()));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        service.forget(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        service.onObjective(event.getPlayer(), "break_blocks", 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        double distBlocks = countableWalkMeters(event);
        if (distBlocks <= 0.0) {
            return;
        }
        service.onWalkMeters(event.getPlayer(), distBlocks);
    }

    static double countableWalkMeters(PlayerMoveEvent event) {
        if (event == null || event instanceof PlayerTeleportEvent) {
            return 0.0;
        }
        Player player = event.getPlayer();
        if (player == null || player.isInsideVehicle() || player.isGliding()) {
            return 0.0;
        }
        if (event.getTo() == null || event.getFrom().getWorld() != event.getTo().getWorld()) {
            return 0.0;
        }
        double dx = event.getTo().getX() - event.getFrom().getX();
        double dz = event.getTo().getZ() - event.getFrom().getZ();
        double distBlocks = Math.sqrt(dx * dx + dz * dz);
        if (!Double.isFinite(distBlocks) || distBlocks < 0.01 || distBlocks > 10.0) {
            return 0.0;
        }
        return distBlocks;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEat(PlayerItemConsumeEvent event) {
        service.onObjective(event.getPlayer(), "eat_food", 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        Player damager = resolvePlayer(event.getDamager());
        int amount =
                countableDamage(
                        event.getEntity(), damager, event.getCause(), event.getFinalDamage());
        if (amount <= 0) {
            return;
        }
        service.onObjective(damager, "deal_damage", amount);
    }

    static int countableDamage(
            Entity target,
            Player damager,
            EntityDamageEvent.DamageCause cause,
            double finalDamage) {
        if (!(target instanceof LivingEntity) || damager == null || target.equals(damager)) {
            return 0;
        }
        if (cause == EntityDamageEvent.DamageCause.THORNS) {
            return 0;
        }
        int amount = (int) Math.ceil(finalDamage);
        return Math.max(0, amount);
    }

    private static Player resolvePlayer(Entity damager) {
        if (damager instanceof Player p) {
            return p;
        }
        if (damager instanceof org.bukkit.entity.Projectile projectile) {
            ProjectileSource src = projectile.getShooter();
            if (src instanceof Player p) {
                return p;
            }
        }
        return null;
    }
}
