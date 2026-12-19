package dev.fugu.gacha;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;

/** World cabinet clicks, sit, and block protection. */
public final class SlotMachineListener implements Listener {
    /**
     * B-279 A-1 (EC105): probe supplied by the plugin wiring (S2) reporting whether the player
     * has an unsettled gacha session or a pull/reroll/finalize in flight
     * ({@code GachaPullService.isBusyFor}). Defaults to never-busy before wiring.
     */
    public interface GachaBusyProbe {
        boolean isGachaBusy(UUID playerId);
    }

    private final SlotMachineManager manager;
    private volatile GachaBusyProbe gachaBusyProbe = playerId -> false;

    public SlotMachineListener(SlotMachineManager manager) {
        this.manager = manager;
    }

    /** B-279 A-1 wiring (called by FuguGachaPlugin via S2): {@code pullService::isBusyFor}. */
    public void setGachaBusyProbe(GachaBusyProbe probe) {
        this.gachaBusyProbe = probe == null ? playerId -> false : probe;
    }

    /** B-279 Fix-1 (A-05 testability): currently installed probe, visible to unit tests. */
    GachaBusyProbe gachaBusyProbe() {
        return gachaBusyProbe;
    }

    /**
     * B-279 A-1: true while the player occupies a cabinet, is physically seated on one (GSit),
     * or is spinning it. Consumed by {@code GachaTicketListener} through its
     * {@code SlotBusyProbe} (wired by S2).
     */
    public boolean isSlotBusy(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return false;
        }
        SlotMachineManager.Live live = manager.liveForSeated(player);
        if (live != null) {
            return true;
        }
        return manager.sitBridge.isSitting(player);
    }

    /** B-279 A-1: reject slot operation while gacha is mid-flight; true when rejected. */
    private boolean rejectIfGachaBusy(Player player) {
        if (player == null || !gachaBusyProbe.isGachaBusy(player.getUniqueId())) {
            return false;
        }
        player.sendMessage("§cガチャの開封中はスロットを操作できません");
        return true;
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
        if (rejectIfGachaBusy(player)) {
            if (block != null) {
                event.setCancelled(true);
            }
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
        if (rejectIfGachaBusy(event.getPlayer())) {
            return;
        }
        manager.handleLeftClick(event.getPlayer(), live);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        SlotMachineManager.Live live = manager.liveForSeated(event.getPlayer());
        if (live == null) {
            return;
        }
        event.setCancelled(true);
        if (rejectIfGachaBusy(event.getPlayer())) {
            return;
        }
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
        if (rejectIfGachaBusy(event.getPlayer())) {
            return;
        }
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
        if (rejectIfGachaBusy(player)) {
            return;
        }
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
