package dev.fugu.rpg;

import java.util.function.BooleanSupplier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.scheduler.BukkitRunnable;

/** Keeps ENTITY_INTERACTION_RANGE modifiers in sync with ATK03–05. */
public final class AttackReachListener implements Listener {
    private final FuguRpgPlugin plugin;
    private final AttackReachService reach;
    private final BooleanSupplier delegatedSupplier;

    public AttackReachListener(FuguRpgPlugin plugin, AttackReachService reach) {
        this(plugin, reach, () -> false);
    }

    public AttackReachListener(
            FuguRpgPlugin plugin, AttackReachService reach, BooleanSupplier delegatedSupplier) {
        this.plugin = plugin;
        this.reach = reach;
        this.delegatedSupplier = delegatedSupplier == null ? () -> false : delegatedSupplier;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (delegatedSupplier.getAsBoolean()) {
            reach.clear(event.getPlayer());
            return;
        }
        scheduleApply(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        reach.clear(event.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        if (delegatedSupplier.getAsBoolean()) {
            return;
        }
        scheduleApply(event.getPlayer());
    }

    @EventHandler
    public void onWorld(PlayerChangedWorldEvent event) {
        if (delegatedSupplier.getAsBoolean()) {
            return;
        }
        scheduleApply(event.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        // modifiers usually persist; re-apply after respawn
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHotbar(PlayerItemHeldEvent event) {
        if (delegatedSupplier.getAsBoolean()) {
            return;
        }
        scheduleApply(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (delegatedSupplier.getAsBoolean()) {
            return;
        }
        scheduleApply(event.getPlayer());
    }

    private void scheduleApply(Player player) {
        new BukkitRunnable() {
            @Override
            public void run() {
                if (delegatedSupplier.getAsBoolean()) {
                    return;
                }
                if (player.isOnline()) {
                    reach.apply(player);
                }
            }
        }.runTask(plugin);
    }
}
