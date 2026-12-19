package dev.fugu.jukebox.service;

import dev.fugu.jukebox.cmd.JukeboxFallbackGui;
import dev.fugu.jukebox.net.JukeboxPacketSender;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Jukebox;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Comprehensive Bukkit event protection for placed & carried jukeboxes (JB-02 / JB-17 / JB-18 / JB-19)
 * and vanilla music disc interrupt coordination (JB-12 / JB-27).
 */
public final class BackpackProtectionListener implements Listener {
    private final Plugin plugin;
    private final JukeboxRegistry registry;
    private final BackpackService backpackService;
    private final PlaybackManager playbackManager;
    private final VanillaDiscCoordinator discCoordinator;
    private final WorldHologramService hologramService;
    private final Consumer<Runnable> nextTickScheduler;
    private volatile JukeboxPacketSender packetSender;
    private volatile JukeboxFallbackGui fallbackGui;

    public BackpackProtectionListener(
            Plugin plugin,
            JukeboxRegistry registry,
            BackpackService backpackService,
            PlaybackManager playbackManager,
            VanillaDiscCoordinator discCoordinator,
            WorldHologramService hologramService
    ) {
        this(
                plugin,
                registry,
                backpackService,
                playbackManager,
                discCoordinator,
                hologramService,
                task -> Bukkit.getScheduler().runTask(plugin, task)
        );
    }

    BackpackProtectionListener(
            Plugin plugin,
            JukeboxRegistry registry,
            BackpackService backpackService,
            PlaybackManager playbackManager,
            VanillaDiscCoordinator discCoordinator,
            WorldHologramService hologramService,
            Consumer<Runnable> nextTickScheduler
    ) {
        this.plugin = plugin;
        this.registry = registry;
        this.backpackService = backpackService;
        this.playbackManager = playbackManager;
        this.discCoordinator = discCoordinator;
        this.hologramService = hologramService;
        this.nextTickScheduler = nextTickScheduler != null
                ? nextTickScheduler
                : (task -> Bukkit.getScheduler().runTask(plugin, task));
    }

    public void setPacketSender(JukeboxPacketSender sender) {
        this.packetSender = sender;
    }

    public void setFallbackGui(JukeboxFallbackGui gui) {
        this.fallbackGui = gui;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Block block = event.getBlockPlaced();
        if (block == null || block.getType() != Material.JUKEBOX) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack item = event.getItemInHand();
        // JB-17: At HIGH, ONLY validate & cancel if invalid; NEVER mutate registry CARRIED -> PLACED here!
        if (backpackService.isBackpackItem(item)) {
            if (!backpackService.canPlaceCarriedItem(player, item, block)) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlaceMonitor(BlockPlaceEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Block block = event.getBlockPlaced();
        if (block == null || block.getType() != Material.JUKEBOX) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack item = event.getItemInHand();
        if (backpackService.isBackpackItem(item)) {
            if (!backpackService.commitPlaceCarriedItem(player, item, block)) {
                // JB-17 / JB-19: Fail closed if persistence or validation failed
                block.setType(Material.AIR, false);
                event.setCancelled(true);
            }
            return;
        }
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        try {
            registry.registerPlaced(player.getUniqueId(), key);
        } catch (IOException e) {
            // JB-19: Never swallow IOException; fail closed and cancel placement
            logWarning("Failed to register placed jukebox at " + key + ": " + e.getMessage());
            player.sendMessage(Component.text("[Jukebox] 設置状態の保存に失敗したため設置を中止しました", NamedTextColor.RED));
            event.setCancelled(true);
            block.setType(Material.AIR, false);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockDamage(BlockDamageEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Block block = event.getBlock();
        if (block.getType() != Material.JUKEBOX) {
            return;
        }
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        Optional<JukeboxInstance> inst = registry.findByBlock(key);
        if (inst.isEmpty()) {
            return;
        }
        Player player = event.getPlayer();
        if (!registry.canModify(inst.get(), player.getUniqueId(), player.hasPermission("fugujukebox.admin"))) {
            event.setCancelled(true);
            player.sendMessage(Component.text("[Jukebox] 他人のジュークボックスは破壊できません", NamedTextColor.RED));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Block block = event.getBlock();
        if (block == null || block.getType() != Material.JUKEBOX) {
            return;
        }
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        Optional<JukeboxInstance> instOpt = registry.findByBlock(key);
        if (instOpt.isEmpty()) {
            return;
        }
        Player player = event.getPlayer();
        boolean isAdmin = player.hasPermission("fugujukebox.admin");
        // JB-17: At LOWEST, ONLY cancel unauthorized breaks; NEVER stop playback or consume registry here!
        if (!registry.canModify(instOpt.get(), player.getUniqueId(), isAdmin)) {
            event.setCancelled(true);
            player.sendMessage(Component.text("[Jukebox] 他人のジュークボックスは破壊できません", NamedTextColor.RED));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreakMonitor(BlockBreakEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Block block = event.getBlock();
        if (block == null || block.getType() != Material.JUKEBOX) {
            return;
        }
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        Optional<JukeboxInstance> instOpt = registry.findByBlock(key);
        if (instOpt.isEmpty()) {
            return;
        }
        Player player = event.getPlayer();
        boolean isAdmin = player.hasPermission("fugujukebox.admin");
        if (!registry.canModify(instOpt.get(), player.getUniqueId(), isAdmin)) {
            event.setCancelled(true);
            return;
        }
        UUID instanceId = instOpt.get().instanceId();
        try {
            // JB-19: Persist consume FIRST; fail closed if registry write fails
            JukeboxRegistry.TransitionResult tr = registry.consumeInstance(instanceId, player.getUniqueId(), isAdmin);
            if (!tr.ok()) {
                event.setCancelled(true);
                return;
            }
        } catch (IOException e) {
            logWarning("Failed to persist break consumption for instance " + instanceId + ": " + e.getMessage());
            player.sendMessage(Component.text("[Jukebox] 破壊状態の保存に失敗したため破壊を中止しました", NamedTextColor.RED));
            event.setCancelled(true);
            return;
        }
        VanillaDiscCoordinator.Action breakAction = discCoordinator.onBlockBreakOrInvalidated(key);
        playbackManager.applyVanillaDiscResumeOrStop(breakAction, System.currentTimeMillis());
        playbackManager.stopSession(instanceId);
        hologramService.remove(instanceId);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.isCancelled() || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) {
            return;
        }
        Player player = event.getPlayer();
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        Optional<JukeboxInstance> instOpt = registry.findByBlock(key);
        boolean isAdmin = player.hasPermission("fugujukebox.admin");

        if (event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            ItemStack inHand = player.getInventory().getItemInMainHand();
            boolean holdingRecord = inHand != null && inHand.getType().isRecord();
            boolean hasRecordInside = (block.getState() instanceof Jukebox jb) && jb.hasRecord();

            // Non-MOD fallback: Sneak + right-click with empty hand opens fallback GUI (or MOD UI, read-only for guests)
            if (player.isSneaking() && (inHand == null || inHand.getType().isAir())) {
                event.setCancelled(true);
                JukeboxInstance inst = instOpt.orElseGet(() -> {
                    try {
                        return registry.registerPlaced(player.getUniqueId(), key);
                    } catch (IOException e) {
                        logWarning("Failed to register jukebox on UI open: " + e.getMessage());
                        player.sendMessage(Component.text("[Jukebox] 登録情報の保存に失敗しました", NamedTextColor.RED));
                        return null;
                    }
                });
                if (inst == null) return;
                boolean owner = registry.canModify(inst, player.getUniqueId(), isAdmin);
                JukeboxPacketSender sender = packetSender;
                if (sender != null && sender.hasCompletedHello(player.getUniqueId())) {
                    sender.sendOpenUi(player, inst.instanceId(), inst.ownerUuid(), owner, "library");
                    playbackManager.sendNearbyPlaying(player);
                    playbackManager.sendSyncTargets(player);
                    playbackManager.sendCurrentSyncState(player);
                } else if (fallbackGui != null) {
                    fallbackGui.openMain(player, inst.instanceId());
                }
                return;
            }

            // JB-27: At HIGH, ONLY enforce ownership cancellation for disc eject/insert (no state side-effects yet!)
            if (hasRecordInside) {
                if (instOpt.isPresent() && !registry.canModify(instOpt.get(), player.getUniqueId(), isAdmin)) {
                    event.setCancelled(true);
                    player.sendMessage(Component.text("[Jukebox] 他人のジュークボックスのレコードは取り出せません", NamedTextColor.RED));
                }
                return;
            }

            if (holdingRecord) {
                if (instOpt.isPresent() && !registry.canModify(instOpt.get(), player.getUniqueId(), isAdmin)) {
                    event.setCancelled(true);
                    player.sendMessage(Component.text("[Jukebox] 他人のジュークボックスにはレコードを入れられません", NamedTextColor.RED));
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerInteractMonitor(PlayerInteractEvent event) {
        if (event.isCancelled() || event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack inHand = player.getInventory().getItemInMainHand();
        boolean holdingRecord = inHand != null && inHand.getType().isRecord();
        boolean hadRecordBefore = (block.getState() instanceof Jukebox jb) && jb.hasRecord();
        if (!hadRecordBefore && !holdingRecord) {
            return;
        }
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        long observedEpoch = discCoordinator.currentEpoch(key);
        // JB-27: Verify actual Jukebox block state on the next tick before applying epoch-checked transitions
        nextTickScheduler.accept(() -> verifyAndApplyDiscTransition(block, key, hadRecordBefore, observedEpoch));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        if (backpackService.containsBackpackItem(event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerSwapHand(PlayerSwapHandItemsEvent event) {
        if (backpackService.containsBackpackItem(event.getMainHandItem())
                || backpackService.containsBackpackItem(event.getOffHandItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.isCancelled() || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        ItemStack cursor = event.getCursor();
        ItemStack hotbarItem = null;
        if (event.getHotbarButton() >= 0 && event.getHotbarButton() < 9) {
            hotbarItem = player.getInventory().getItem(event.getHotbarButton());
        }
        boolean currentHasJb = backpackService.containsBackpackItem(current);
        boolean cursorHasJb = backpackService.containsBackpackItem(cursor);
        boolean hotbarHasJb = backpackService.containsBackpackItem(hotbarItem);
        if (!currentHasJb && !cursorHasJb && !hotbarHasJb) {
            return;
        }
        // JB-18: Explicitly block inserting/extracting backpack items into/from bundles & shulkers/containers
        // on ANY click type (left-click, right-click, hotbar swap, etc.)
        if (BackpackService.isNestedStorageItem(current)
                || BackpackService.isNestedStorageItem(cursor)
                || BackpackService.isNestedStorageItem(hotbarItem)) {
            event.setCancelled(true);
            nextTickScheduler.accept(() -> backpackService.sanitizePlayerInventory(player));
            return;
        }
        if (event.getClick() == ClickType.SWAP_OFFHAND) {
            event.setCancelled(true);
            return;
        }
        InventoryType topType = event.getView().getTopInventory().getType();
        boolean otherContainerOpen = topType != InventoryType.CRAFTING && topType != InventoryType.PLAYER;
        if (otherContainerOpen) {
            event.setCancelled(true);
            return;
        }
        // Prevent putting carried jukebox into crafting grid, armor, or offhand slots
        if (event.getSlotType() == InventoryType.SlotType.CRAFTING
                || event.getSlotType() == InventoryType.SlotType.ARMOR
                || event.getSlotType() == InventoryType.SlotType.RESULT
                || event.getRawSlot() == 45) {
            event.setCancelled(true);
            return;
        }
        // Prevent shift-click into crafting/non-hotbar exploits
        if (event.isShiftClick()) {
            event.setCancelled(true);
            return;
        }
        nextTickScheduler.accept(() -> backpackService.sanitizePlayerInventory(player));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.isCancelled() || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (backpackService.containsBackpackItem(event.getOldCursor())
                || backpackService.containsBackpackItem(event.getCursor())) {
            event.setCancelled(true);
            nextTickScheduler.accept(() -> backpackService.sanitizePlayerInventory(player));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryCreative(InventoryCreativeEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (backpackService.containsBackpackItem(event.getCursor())
                || backpackService.containsBackpackItem(event.getCurrentItem())) {
            // Reject creative duplication/cloning of carried jukebox items (JB-02)
            event.setCancelled(true);
            nextTickScheduler.accept(() -> backpackService.sanitizePlayerInventory(player));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        if (event.isCancelled()) {
            return;
        }
        ItemStack item = event.getItem();
        if (backpackService.containsBackpackItem(item)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryMoveItemMonitor(InventoryMoveItemEvent event) {
        if (event.isCancelled()) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || !item.getType().isRecord()) {
            return;
        }
        // JB-27: Defer hopper disc insert/eject reactions to MONITOR + next-tick actual block-state check
        InventoryHolder destHolder = event.getDestination().getHolder();
        InventoryHolder srcHolder = event.getSource().getHolder();
        if (destHolder instanceof Jukebox destJb) {
            Block b = destJb.getBlock();
            BlockKey key = new BlockKey(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
            long observedEpoch = discCoordinator.currentEpoch(key);
            nextTickScheduler.accept(() -> verifyAndApplyDiscTransition(b, key, false, observedEpoch));
        } else if (srcHolder instanceof Jukebox srcJb) {
            Block b = srcJb.getBlock();
            BlockKey key = new BlockKey(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
            long observedEpoch = discCoordinator.currentEpoch(key);
            nextTickScheduler.accept(() -> verifyAndApplyDiscTransition(b, key, true, observedEpoch));
        }
    }

    void verifyAndApplyDiscTransition(Block block, BlockKey key, boolean hadRecordBefore, long observedEpoch) {
        if (block == null || block.getType() != Material.JUKEBOX || !(block.getState() instanceof Jukebox jb)) {
            return;
        }
        ItemStack currentRecord = jb.getRecord();
        boolean hasRecordNow = jb.hasRecord()
                && currentRecord != null
                && !currentRecord.getType().isAir()
                && currentRecord.getType().isRecord();
        if (!hadRecordBefore && hasRecordNow) {
            if (discCoordinator.currentEpoch(key) != observedEpoch) {
                return;
            }
            Optional<VanillaDiscCoordinator.DiscInfo> discOpt = VanillaDiscCoordinator.describeDisc(currentRecord.getType());
            if (discOpt.isEmpty()) {
                return;
            }
            VanillaDiscCoordinator.DiscInfo disc = discOpt.get();
            long now = System.currentTimeMillis();
            Optional<PlaybackSession> active = playbackManager.findByBlock(key);
            long posMs = active.map(s -> s.currentPositionMs(now)).orElse(0L);
            boolean paused = active.map(PlaybackSession::paused).orElse(false);
            VanillaDiscCoordinator.Action action = discCoordinator.onDiscInsert(
                    key, disc.soundId(), disc.displayTitle(), disc.durationMs(), posMs, paused, now
            );
            if (action.type() == VanillaDiscCoordinator.ActionType.INTERRUPT_WITH_EQ) {
                playbackManager.applyVanillaDiscInterrupt(action, now);
            }
        } else if (hadRecordBefore && !hasRecordNow) {
            VanillaDiscCoordinator.Action a = discCoordinator.onDiscEjectOrEnd(key, observedEpoch);
            if (a.type() != VanillaDiscCoordinator.ActionType.NO_OP) {
                playbackManager.applyVanillaDiscResumeOrStop(a, System.currentTimeMillis());
            }
        }
    }

    private void logWarning(String msg) {
        Logger log = plugin != null ? plugin.getLogger() : null;
        if (log != null) {
            log.warning(msg);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        // BUG-068 / P-024: keep the cancelled check explicit so a direct/rescheduled call can
        // never move a carried jukebox into RECOVERY for a death another plugin cancelled.
        if (event == null || event.isCancelled()) {
            return;
        }
        // Handles BOTH keepInventory=true and keepInventory=false idempotently by instanceId (JB-02)
        backpackService.moveCarriedToRecovery(event.getEntity(), event.getDrops());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                backpackService.sanitizePlayerInventory(player);
                backpackService.recoverAllPendingForPlayer(player, false);
            }
        }, 5L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        System.out.println("[jb-srv-diag] onPlayerJoin player=" + (event == null || event.getPlayer() == null ? null : event.getPlayer().getName()));
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                backpackService.sanitizePlayerInventory(player);
                backpackService.recoverAllPendingForPlayer(player, false);
            }
        }, 10L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        System.out.println("[jb-srv-diag] onPlayerQuit player=" + (event == null || event.getPlayer() == null ? null : event.getPlayer().getName()));
        Player player = event.getPlayer();
        backpackService.moveCarriedToRecovery(player, null);
        playbackManager.onPlayerQuit(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        Player player = event.getPlayer();
        backpackService.despawnBackDisplay(player.getUniqueId());
        registry.findCarriedByOwner(player.getUniqueId()).ifPresent(inst -> {
            backpackService.spawnOrUpdateBackDisplay(player, inst.instanceId());
            playbackManager.moveSessionToBackpack(inst.instanceId(), player);
        });
        if (Bukkit.getServer() != null && plugin != null) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline()) {
                    playbackManager.onPlayerChangedWorld(player);
                }
            }, 2L);
        } else if (player.isOnline()) {
            playbackManager.onPlayerChangedWorld(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        System.out.println("[jb-srv-diag] onChunkUnload world=" + (event == null || event.getWorld() == null ? null : event.getWorld().getName() + "/" + event.getWorld().getUID()) + " chunkX=" + (event == null || event.getChunk() == null ? null : event.getChunk().getX()) + " chunkZ=" + (event == null || event.getChunk() == null ? null : event.getChunk().getZ()));
        playbackManager.stopAllInChunk(
                event.getWorld().getUID(), event.getChunk().getX(), event.getChunk().getZ()
        );
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        Set<UUID> valid = new HashSet<>(hologramService.activeHologramInstanceIds());
        valid.addAll(backpackService.activeCarriedInstanceIds());
        hologramService.sweepChunkOrphans(event.getChunk(), valid);
    }
}
