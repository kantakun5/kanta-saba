package dev.fugu.raid;

import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Protects the raid world against edits, container access, and external entry during PLACING. */
public final class RaidBuildGuardListener implements Listener {
    private final RaidWorldService worldService;

    public RaidBuildGuardListener(RaidWorldService worldService) {
        this.worldService = Objects.requireNonNull(worldService, "worldService");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (worldService.isPlacing()
                && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (worldService.isPlacing()
                && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (worldService.isPlacing()
                && worldService.isRaidWorld(event.getLocation().getWorld())) {
            event.setCancelled(true);
            event.blockList().clear();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (worldService.isPlacing()
                && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
            event.blockList().clear();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (worldService.isPlacing()
                && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (worldService.isPlacing()
                && worldService.isRaidWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (!worldService.isPlacing()) {
            return;
        }
        if (event.getClickedBlock() != null
                && worldService.isRaidWorld(event.getClickedBlock().getWorld())) {
            event.setCancelled(true);
            return;
        }
        if (worldService.isRaidWorld(event.getPlayer().getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!worldService.isPlacing()) {
            return;
        }
        Inventory inventory = event.getInventory();
        Location location = inventory.getLocation();
        if (location != null && worldService.isRaidWorld(location.getWorld())) {
            event.setCancelled(true);
            return;
        }
        InventoryHolder holder = inventory.getHolder();
        if (holder instanceof BlockState blockState
                && worldService.isRaidWorld(blockState.getWorld())) {
            event.setCancelled(true);
            return;
        }
        if (holder instanceof Entity entity && worldService.isRaidWorld(entity.getWorld())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        if (!worldService.isPlacing()) {
            return;
        }
        Location to = event.getTo();
        if (to == null || !worldService.isRaidWorld(to.getWorld())) {
            return;
        }
        if (!worldService.isInternalTeleportAllowed(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§eレイド再生成中のため、完了まで移動できません。");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (!worldService.isPlacing()) {
            return;
        }
        Player player = event.getPlayer();
        if (worldService.isRaidWorld(player.getWorld())) {
            worldService.handleJoinDuringPlacing(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        if (!worldService.isPlacing()) {
            return;
        }
        Location respawnLocation = event.getRespawnLocation();
        if (respawnLocation != null && worldService.isRaidWorld(respawnLocation.getWorld())) {
            Player player = event.getPlayer();
            Location safe = worldService.handleRespawnDuringPlacing(player);
            event.setRespawnLocation(safe);
            player.sendMessage("§eレイド再生成中のため安全な場所へリスポーンしました。完了後に自動で戻ります。");
        }
    }
}
