package dev.fugu.gacha;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;

/** World cabinet clicks, sit, and block protection. */
public final class SlotMachineListener implements Listener {
    private final SlotMachineManager manager;

    public SlotMachineListener(SlotMachineManager manager) {
        this.manager = manager;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        Action action = event.getAction();
        Block block = event.getClickedBlock();
        SlotMachineManager.Live live = manager.liveByBlock(block);
        boolean left = action == Action.LEFT_CLICK_BLOCK || action == Action.LEFT_CLICK_AIR;
        boolean rightAir = action == Action.RIGHT_CLICK_AIR;
        if (live == null && (left || rightAir)) {
            live = manager.liveForSeated(player);
        }
        if (live == null) {
            return;
        }
        boolean seatClick = isSeat(live, block);
        if (action == Action.RIGHT_CLICK_BLOCK || action == Action.RIGHT_CLICK_AIR) {
            if (seatClick && manager.sitBridge.gsitPresent()) {
                return;
            }
            if (block != null) {
                event.setCancelled(true);
            }
            manager.handleRightClick(player, live, !seatClick);
            return;
        }
        if (action == Action.LEFT_CLICK_BLOCK || action == Action.LEFT_CLICK_AIR) {
            if (manager.handleLeftClick(player, live)) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onAttackEntity(PrePlayerAttackEntityEvent event) {
        SlotMachineManager.Live live = manager.liveByEntity(event.getAttacked());
        if (live == null) {
            return;
        }
        event.setCancelled(true);
        manager.handleLeftClick(event.getPlayer(), live);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        SlotMachineManager.Live live = manager.liveForSeated(event.getPlayer());
        if (live == null) {
            return;
        }
        event.setCancelled(true);
        manager.handleLeftClick(event.getPlayer(), live);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityInteract(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        SlotMachineManager.Live live = manager.liveByEntity(event.getRightClicked());
        if (live == null) {
            return;
        }
        event.setCancelled(true);
        manager.handleRightClick(event.getPlayer(), live, true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player player)) {
            return;
        }
        SlotMachineManager.Live live = manager.liveByEntity(event.getEntity());
        if (live == null) {
            return;
        }
        event.setCancelled(true);
        manager.handleLeftClick(player, live);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDisplayDamage(EntityDamageEvent event) {
        Entity entity = event.getEntity();
        if (manager.liveByEntity(entity) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) {
            return;
        }
        if (manager.sitBridge.gsitPresent()) {
            return;
        }
        Player player = event.getPlayer();
        if (manager.liveByPlayer(player) != null) {
            manager.vacate(player);
        }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        manager.onChunkLoad(event.getChunk());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        manager.onQuit(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (manager.liveByPlayer(event.getEntity()) != null) {
            manager.vacate(event.getEntity());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        if (manager.liveByPlayer(event.getPlayer()) != null) {
            manager.vacate(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDismount(EntityDismountEvent event) {
        if (event.getEntity() instanceof Player player && manager.liveByPlayer(player) != null) {
            manager.vacate(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        SlotMachineManager.Live live = manager.liveByPlayer(player);
        if (live == null) {
            return;
        }
        Block seat = live.seatBlock();
        org.bukkit.Location to = event.getTo();
        if (seat == null
                || to == null
                || to.getWorld() == null
                || !to.getWorld().equals(seat.getWorld())
                || to.distanceSquared(seat.getLocation().add(0.5, 0.5, 0.5)) > 2.25) {
            manager.vacate(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        for (Block block : event.getBlocks()) {
            if (manager.isProtected(block)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        for (Block block : event.getBlocks()) {
            if (manager.isProtected(block)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (manager.isProtected(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!manager.isProtected(event.getBlock())) {
            return;
        }
        if (event.getPlayer().hasPermission("fugu.casino.admin")) {
            return;
        }
        event.setCancelled(true);
        event.getPlayer().sendMessage("§cスロット台は /slot remove で撤去してね");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(manager::isProtected);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(manager::isProtected);
    }

    private static boolean isSeat(SlotMachineManager.Live live, Block block) {
        if (block == null) {
            return false;
        }
        return block.getX() == live.record.seatX()
                && block.getY() == live.record.seatY()
                && block.getZ() == live.record.seatZ();
    }
}
