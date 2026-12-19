package dev.fugu.potions.alchemy;

import dev.fugu.api.qol.BlockPosKey;
import dev.fugu.api.qol.HandKind;
import dev.fugu.api.qol.InteractActionKind;
import dev.fugu.api.qol.InteractInputClaimService;
import dev.fugu.potions.PotionKind;
import dev.fugu.api.pack.UnifiedResourcePackService;
import dev.fugu.potions.PotionResourcePackService;
import dev.fugu.potions.actionbar.PotionsActionBarCompat;
import org.bukkit.Bukkit;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.BrewingStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Event wiring for dedicated 2x2 3D Forbidden Alchemy Furnaces, fail-closed block/entity protection,
 * resource pack 0-tick join delivery, and Brewing Stand discovery tracking.
 */
public final class AlchemyCauldronListener implements Listener {
    private static final int MAX_TRACKED_STANDS = 512;

    private final AlchemyHost host;
    private final AlchemyCauldronManager manager;
    private final PotionResourcePackService resourcePackService;
    private final Map<AlchemyCauldronManager.BlockPosKey, UUID> lastBrewerByStand =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<AlchemyCauldronManager.BlockPosKey, UUID> eldest) {
                    return size() > MAX_TRACKED_STANDS;
                }
            };

    public AlchemyCauldronListener(
            AlchemyHost host,
            AlchemyCauldronManager manager,
            PotionResourcePackService resourcePackService) {
        this.host = Objects.requireNonNull(host, "host");
        this.manager = Objects.requireNonNull(manager, "manager");
        this.resourcePackService = resourcePackService;
    }

    // ---- Fail-Closed Block Protection ----

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getType() == Material.BREWING_STAND && block.getWorld() != null) {
            lastBrewerByStand.remove(new AlchemyCauldronManager.BlockPosKey(
                    block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
        }
        if (manager.isProtectedBlock(block)) {
            event.setCancelled(true);
            PotionsActionBarCompat.show("FuguPotions", event.getPlayer(), Component.text(
                    "禁断の錬金炉が設置されたブロックは破壊できません（空炉時に Shift+左クリック 2回で撤去）",
                    NamedTextColor.YELLOW));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (AlchemyRegionGuard.isProbing()) {
            return;
        }
        if (host.isAlchemyCauldronItem(event.getItemInHand())) {
            event.setCancelled(true);
            return;
        }
        if (manager.isProtectedBlock(event.getBlockPlaced())) {
            event.setCancelled(true);
            PotionsActionBarCompat.show("FuguPotions", event.getPlayer(), Component.text(
                    "禁断の錬金炉の空間にはブロックを設置できません", NamedTextColor.YELLOW));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockMultiPlace(BlockMultiPlaceEvent event) {
        if (host.isAlchemyCauldronItem(event.getItemInHand())) {
            event.setCancelled(true);
            return;
        }
        for (BlockState state : event.getReplacedBlockStates()) {
            if (manager.isProtectedBlock(state.getBlock())) {
                event.setCancelled(true);
                PotionsActionBarCompat.show("FuguPotions", event.getPlayer(), Component.text(
                        "禁断の錬金炉の空間にはブロックを設置できません", NamedTextColor.YELLOW));
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (manager.isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        if (manager.isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        if (manager.isProtectedBlock(event.getToBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Block target = event.getBlock();
        Block adjacent = event.getBlockClicked().getRelative(event.getBlockFace());
        if (manager.isProtectedBlock(target) || manager.isProtectedBlock(adjacent)) {
            event.setCancelled(true);
            PotionsActionBarCompat.show("FuguPotions", event.getPlayer(), Component.text(
                    "禁断の錬金炉の空間には液体を流せません", NamedTextColor.YELLOW));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (manager.isProtectedBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(manager::isProtectedBlock);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(manager::isProtectedBlock);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        BlockFace dir = event.getDirection();
        if (manager.isProtectedBlock(event.getBlock().getRelative(dir))
                || touchesProtected(event.getBlocks(), dir)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (touchesProtected(event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    private boolean touchesProtected(List<Block> blocks, BlockFace dir) {
        for (Block b : blocks) {
            if (manager.isProtectedBlock(b) || manager.isProtectedBlock(b.getRelative(dir))) {
                return true;
            }
        }
        return false;
    }

    // ---- Entity Protection & Furnace Interaction ----

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDamage(EntityDamageEvent event) {
        if (AlchemyFurnaceVisuals.isFurnaceEntity(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        Entity target = event.getEntity();
        if (!AlchemyFurnaceVisuals.isFurnaceEntity(target)) {
            return;
        }
        event.setCancelled(true);
        if (event.getDamager() instanceof Player player) {
            manager.handleEntityLeftClick(player, target);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        Entity target = event.getRightClicked();
        if (!AlchemyFurnaceVisuals.isFurnaceEntity(target)) {
            return;
        }
        event.setCancelled(true);
        claimEntityInput(event);
        Player player = event.getPlayer();
        ItemStack held = event.getHand() == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand()
                : player.getInventory().getItemInMainHand();
        manager.handleEntityRightClick(player, target, held, event.getHand());
    }

    /**
     * Paper/Bukkit constructs AIR interact events with {@code useInteractedBlock == DENY} (cancelled by default),
     * so air stir clicks and custom furnace item placement must be observed with {@code ignoreCancelled = false}.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onInteractAir(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action == Action.RIGHT_CLICK_AIR && host.isAlchemyCauldronItem(event.getItem())) {
            event.setCancelled(true);
            claimAirInput(event);
            return;
        }
        if (action != Action.LEFT_CLICK_AIR && action != Action.RIGHT_CLICK_AIR) {
            return;
        }
        if (action == Action.RIGHT_CLICK_AIR && event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (manager.handleStirAirOrBlockClick(event.getPlayer())) {
            event.setCancelled(true);
            claimAirInput(event);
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

        if (action == Action.RIGHT_CLICK_BLOCK && host.isAlchemyCauldronItem(event.getItem())) {
            event.setCancelled(true);
            claimBlockInput(event);
            if (event.getHand() == EquipmentSlot.HAND) {
                manager.tryPlaceFurnace(player, clicked, event.getBlockFace(), event.getHand());
            }
            return;
        }

        if (action == Action.LEFT_CLICK_BLOCK) {
            if (manager.handleBlockLeftClick(player, clicked)) {
                event.setCancelled(true);
            }
            return;
        }

        if (action == Action.RIGHT_CLICK_BLOCK) {
            if (manager.handleBlockRightClick(player, clicked, event.getItem(), event.getHand())) {
                event.setCancelled(true);
                claimBlockInput(event);
                return;
            }
            if (event.getHand() == EquipmentSlot.HAND && manager.handleStirAirOrBlockClick(player)) {
                event.setCancelled(true);
                claimBlockInput(event);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        manager.onDropItem(event);
    }

    // ---- Player, Chunk, World & Brewing Stand Lifecycle ----

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (resourcePackService != null) {
            UnifiedResourcePackService unified = null;
            try { unified = Bukkit.getServicesManager().load(UnifiedResourcePackService.class); } catch (Throwable ignored) {}
            if (unified == null || !unified.isActive()) {
                resourcePackService.sendTo(player);
            }
        }
        manager.tryRetryCompletionReward(player, true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (resourcePackService != null) {
            resourcePackService.clearPlayerState(event.getPlayer().getUniqueId());
        }
        manager.onPlayerQuit(event.getPlayer());
    }

    @EventHandler
    public void onResourcePackStatus(PlayerResourcePackStatusEvent event) {
        if (resourcePackService != null) {
            resourcePackService.handlePackStatus(event.getPlayer(), event.getID(), event.getStatus());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldLoad(WorldLoadEvent event) {
        manager.onWorldLoad(event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        manager.onChunkLoad(event);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        manager.onChunkUnload(event.getChunk());
    }

    @EventHandler(priority = EventPriority.MONITOR)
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

    // ---- B-243a QoL input-consumption claims (caller-side LinkageError isolation) ----

    private void claimEntityInput(PlayerInteractEntityEvent event) {
        try {
            Entity target = event.getRightClicked();
            if (target == null || event.getPlayer() == null) {
                return;
            }
            InteractInputClaimService.shared()
                    .claimEntityInteract(
                            event.getPlayer().getUniqueId(),
                            Bukkit.getCurrentTick(),
                            handKind(event.getHand()),
                            target.getUniqueId(),
                            "FuguPotions");
        } catch (LinkageError | RuntimeException ignored) {
            // QoL claim service unavailable; alchemy behaviour is unchanged.
        }
    }

    private void claimAirInput(PlayerInteractEvent event) {
        try {
            if (event.getPlayer() == null) {
                return;
            }
            InteractActionKind kind = event.getAction() == Action.LEFT_CLICK_AIR
                    ? InteractActionKind.LEFT_CLICK_AIR
                    : InteractActionKind.RIGHT_CLICK_AIR;
            InteractInputClaimService.shared()
                    .claimAirInteract(
                            event.getPlayer().getUniqueId(),
                            Bukkit.getCurrentTick(),
                            handKind(event.getHand()),
                            kind,
                            "FuguPotions");
        } catch (LinkageError | RuntimeException ignored) {
        }
    }

    private void claimBlockInput(PlayerInteractEvent event) {
        try {
            Block clicked = event.getClickedBlock();
            if (clicked == null || clicked.getWorld() == null || event.getPlayer() == null) {
                claimAirInput(event);
                return;
            }
            InteractActionKind kind = event.getAction() == Action.LEFT_CLICK_BLOCK
                    ? InteractActionKind.LEFT_CLICK_BLOCK
                    : InteractActionKind.RIGHT_CLICK_BLOCK;
            InteractInputClaimService.shared()
                    .claimBlockInteract(
                            event.getPlayer().getUniqueId(),
                            Bukkit.getCurrentTick(),
                            handKind(event.getHand()),
                            kind,
                            new BlockPosKey(
                                    clicked.getWorld().getUID(), clicked.getX(), clicked.getY(), clicked.getZ()),
                            "FuguPotions");
        } catch (LinkageError | RuntimeException ignored) {
        }
    }

    private static HandKind handKind(EquipmentSlot hand) {
        try {
            return hand == EquipmentSlot.OFF_HAND ? HandKind.OFF_HAND : HandKind.MAIN_HAND;
        } catch (LinkageError ignored) {
            return HandKind.MAIN_HAND;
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
}
