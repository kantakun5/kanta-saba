package dev.fugu.raid;

import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.world.EntitiesLoadEvent;

/** Protects the raid world from griefing by non-admin players and explosions (ECO-C08 / P2-3). */
public final class RaidProtectionListener implements Listener {
    private final String raidWorldName;

    public RaidProtectionListener(String raidWorldName) {
        this.raidWorldName = raidWorldName == null || raidWorldName.isBlank() ? "fugu_raid" : raidWorldName;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (shouldCancelForPlayer(event.getBlock().getWorld().getName(), event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (shouldCancelForPlayer(event.getBlock().getWorld().getName(), event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (shouldCancelForPlayer(event.getBlock().getWorld().getName(), event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (shouldCancelForPlayer(event.getBlock().getWorld().getName(), event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent event) {
        Player player = event.getPlayer();
        if (shouldCancelIgnite(
                event.getBlock().getWorld().getName(),
                raidWorldName,
                player != null && player.isOp(),
                player != null && player.hasPermission("fugu.raid.admin"))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        World world = event.getLocation().getWorld();
        if (world != null && shouldCancelExplosion(world.getName(), raidWorldName)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (shouldCancelExplosion(event.getBlock().getWorld().getName(), raidWorldName)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        RaidGroundAoE.sweepOrphans(event, raidWorldName);
        RaidBossFx.sweepOrphans(event, raidWorldName);
    }

    private boolean shouldCancelForPlayer(String worldName, Player player) {
        return shouldCancelPlayerEdit(
                worldName,
                raidWorldName,
                player != null && player.isOp(),
                player != null && player.hasPermission("fugu.raid.admin"));
    }

    static boolean isProtectedWorld(String worldName, String raidWorldName) {
        return worldName != null
                && raidWorldName != null
                && !raidWorldName.isBlank()
                && worldName.equals(raidWorldName);
    }

    static boolean shouldCancelPlayerEdit(
            String worldName, String raidWorldName, boolean isOp, boolean hasAdminPermission) {
        return isProtectedWorld(worldName, raidWorldName) && !isOp && !hasAdminPermission;
    }

    static boolean shouldCancelIgnite(
            String worldName, String raidWorldName, boolean isOp, boolean hasAdminPermission) {
        return shouldCancelPlayerEdit(worldName, raidWorldName, isOp, hasAdminPermission);
    }

    static boolean shouldCancelExplosion(String worldName, String raidWorldName) {
        return isProtectedWorld(worldName, raidWorldName);
    }
}
