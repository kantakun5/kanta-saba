package dev.fugu.potions.alchemy;

import dev.fugu.potions.PotionKind;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BrewingStand;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Event wiring for physical Forbidden Alchemy Cauldrons and Brewing Stand discovery tracking.
 */
public final class AlchemyCauldronListener implements Listener {
    private static final int MAX_TRACKED_STANDS = 512;

    private final AlchemyHost host;
    private final AlchemyCauldronManager manager;
    private final Map<AlchemyCauldronManager.BlockPosKey, UUID> lastBrewerByStand =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<AlchemyCauldronManager.BlockPosKey, UUID> eldest) {
                    return size() > MAX_TRACKED_STANDS;
                }
            };

    public AlchemyCauldronListener(AlchemyHost host, AlchemyCauldronManager manager) {
        this.host = Objects.requireNonNull(host, "host");
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    /**
     * Paper/Bukkit constructs AIR interact events with {@code useInteractedBlock == DENY} (cancelled by default),
     * so air stir clicks must be observed with {@code ignoreCancelled = false}.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onInteractAir(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.LEFT_CLICK_AIR && action != Action.RIGHT_CLICK_AIR) {
            return;
        }
        if (action == Action.RIGHT_CLICK_AIR && event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (manager.handleStirAirOrBlockClick(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractBlock(PlayerInteractEvent event) {
        if (event.useInteractedBlock() == Event.Result.DENY) {
            return;
        }
        Player player = event.getPlayer();
        Action action = event.getAction();
        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        if (action == Action.LEFT_CLICK_BLOCK && player.isSneaking()) {
            if (manager.handleShiftLeftClick(player, clicked)) {
                event.setCancelled(true);
            }
            return;
        }
        if (action == Action.LEFT_CLICK_BLOCK) {
            if (manager.handleStirAirOrBlockClick(player)) {
                event.setCancelled(true);
            }
            return;
        }
        if (action == Action.RIGHT_CLICK_BLOCK) {
            if (manager.isAlchemyCauldron(clicked)) {
                if (manager.handleRightClick(player, clicked, event.getItem(), event.getHand())) {
                    event.setCancelled(true);
                }
                return;
            }
            if (event.getHand() == EquipmentSlot.HAND && manager.handleStirAirOrBlockClick(player)) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        manager.onDropItem(event);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlaceGuard(BlockPlaceEvent event) {
        if (manager.onPlaceGuard(event.getPlayer(), event.getBlockPlaced(), event.getItemInHand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlaceCommit(BlockPlaceEvent event) {
        manager.onPlaceCommit(event.getPlayer(), event.getBlockPlaced(), event.getItemInHand());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getType() == Material.BREWING_STAND && block.getWorld() != null) {
            lastBrewerByStand.remove(new AlchemyCauldronManager.BlockPosKey(
                    block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
        }
        if (manager.handleBlockRemoved(block, event.getPlayer(), true)) {
            event.setDropItems(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        Block block = event.getBlock();
        if (manager.isAlchemyStationBlock(block)) {
            if (manager.handleBlockRemoved(block, null, true)) {
                event.setCancelled(true);
                block.setType(Material.AIR, true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        handleExplosionBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        handleExplosionBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        for (Block block : event.getBlocks()) {
            if (manager.isPistonProtected(block)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        for (Block block : event.getBlocks()) {
            if (manager.isPistonProtected(block)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        manager.tryRetryCompletionReward(event.getPlayer(), true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        manager.onPlayerQuit(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        manager.onChunkUnload(event.getChunk());
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        manager.onEntitiesLoad(event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBrewStandClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory() instanceof BrewerInventory brewer)) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        BrewingStand stand = brewer.getHolder();
        if (stand == null || stand.getWorld() == null) {
            return;
        }
        lastBrewerByStand.put(
                new AlchemyCauldronManager.BlockPosKey(
                        stand.getWorld().getName(), stand.getX(), stand.getY(), stand.getZ()),
                player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBrewComplete(BrewEvent event) {
        BrewerInventory inv = event.getContents();
        if (inv == null) {
            return;
        }
        Player actor = resolveBrewerPlayer(event.getBlock(), inv);
        if (actor == null) {
            return;
        }
        List<ItemStack> results = event.getResults();
        if (results == null) {
            return;
        }
        Set<PotionKind> recordedInCycle = new HashSet<>();
        for (int slot = 0; slot < 3 && slot < results.size(); slot++) {
            ItemStack before = inv.getItem(slot);
            ItemStack after = results.get(slot);
            // Only count slots newly transformed from a non-Fugu item into a Fugu potion
            if (host.kindOf(before) != null) {
                continue;
            }
            PotionKind kind = host.kindOf(after);
            if (kind != null && recordedInCycle.add(kind)) {
                manager.recordBrewDiscovery(actor, kind, host.isConcentrated(after), false);
            }
        }
    }

    private Player resolveBrewerPlayer(Block block, BrewerInventory inv) {
        if (!inv.getViewers().isEmpty() && inv.getViewers().get(0) instanceof Player viewer) {
            return viewer;
        }
        if (block != null && block.getWorld() != null) {
            UUID tracked = lastBrewerByStand.get(new AlchemyCauldronManager.BlockPosKey(
                    block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
            if (tracked != null) {
                Player p = host.plugin().getServer().getPlayer(tracked);
                if (p != null && p.isOnline()) {
                    return p;
                }
            }
        }
        return null;
    }

    private void handleExplosionBlocks(List<Block> blocks) {
        for (int i = blocks.size() - 1; i >= 0; i--) {
            Block block = blocks.get(i);
            if (manager.handleBlockRemoved(block, null, true)) {
                block.setType(Material.AIR, true);
                blocks.remove(i);
            }
        }
    }
}
