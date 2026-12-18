package dev.fugu.life.plugin;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Furnace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.FurnaceInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.placed.LifeContainerLotModel;
import dev.fugu.life.placed.LifeContainerLotModel.FurnaceLot;

/**
 * Furnace lot tracking (B-245b Slice 2A, spec 3.10): manual survival input is
 * recorded per furnace/owner/material together with the amount still
 * physically available, manual take-out decrements that available amount,
 * smelt completion is attributed newest-to-oldest to a lot with available
 * input and stamps the result stack, and only the owner's hand claim of
 * stamped output consumes it. Clicks within one tick for one furnace share a
 * single first-click baseline (pending map); a second player in the same tick
 * marks a conflict and the whole tick diff is skipped (fail-closed), as is
 * any diff at a position touched by automation
 * ({@link InventoryMoveItemEvent}). A hand claim that actually consumes a
 * lot ({@code claimed > 0}) is forwarded, after the ledger is saved, to the
 * companion UI service on the DB executor (see
 * {@link LifeCompanionUiService#recordSmeltingActivity}); the legacy
 * single-argument constructor has no reward sink and records nothing.
 * Every handler is guarded so failures log at FINE and never break a tick.
 */
public final class LifeFurnaceLotListener implements Listener {

    static final String ITEM_KEY_NAME = "furnace_lot";
    static final String LEDGER_KEY_NAME = "furnace_lots";
    static final String ITEM_KEY_NAMESPACE = "fugu_life";

    private static final int SLOT_INPUT = 0;
    private static final int SLOT_RESULT = 2;

    private final JavaPlugin plugin;
    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private final Logger logger;
    private final NamespacedKey furnaceLotKey;
    private final NamespacedKey furnaceLotsKey;
    private final Map<String, Integer> recentAutomationTouches = new ConcurrentHashMap<>();
    private final Map<String, PendingFurnaceClick> pendingClicks = new ConcurrentHashMap<>();

    /** First-click baseline for one furnace within a single tick. */
    private static final class PendingFurnaceClick {
        final UUID playerId;
        final String furnaceId;
        final World world;
        final int x;
        final int y;
        final int z;
        final ItemStack preInput;
        final ItemStack preResult;
        final UUID preResultLotId;
        boolean conflict;
        boolean resultSlotClicked;

        PendingFurnaceClick(UUID playerId, String furnaceId, World world, int x, int y, int z,
                            ItemStack preInput, ItemStack preResult, UUID preResultLotId,
                            boolean resultSlotClicked) {
            this.playerId = playerId;
            this.furnaceId = furnaceId;
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.preInput = preInput;
            this.preResult = preResult;
            this.preResultLotId = preResultLotId;
            this.resultSlotClicked = resultSlotClicked;
        }
    }

    /** Reward-sink-free constructor (legacy/test use): no smelting activity is recorded. */
    public LifeFurnaceLotListener(JavaPlugin plugin) {
        this(plugin, null, null, null);
    }

    public LifeFurnaceLotListener(JavaPlugin plugin, LifeCompanionUiService service,
                                  LifePluginRuntime runtime, Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.service = service;
        this.runtime = runtime;
        Logger pluginLogger = plugin.getLogger();
        this.logger = logger != null ? logger : pluginLogger != null ? pluginLogger
                : Logger.getLogger(LifeFurnaceLotListener.class.getName());
        this.furnaceLotKey = new NamespacedKey("fugu_life", "furnace_lot");
        this.furnaceLotsKey = new NamespacedKey(plugin, LEDGER_KEY_NAME);
    }

    // ---- manual input / hand claim via merged next-tick baseline diff ---------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        try {
            if (!(event.getWhoClicked() instanceof Player player)) {
                return;
            }
            Inventory top = event.getView().getTopInventory();
            if (!(top instanceof FurnaceInventory furnaceInv)) {
                return;
            }
            Block block = resolveBlock(furnaceInv);
            if (block == null) {
                return;
            }
            String furnaceId = blockId(block);
            UUID playerId = player.getUniqueId();
            int rawSlot = event.getRawSlot();
            PendingFurnaceClick existing = pendingClicks.get(furnaceId);
            if (existing != null) {
                if (!existing.playerId.equals(playerId)) {
                    existing.conflict = true;
                }
                if (rawSlot == SLOT_RESULT) {
                    existing.resultSlotClicked = true;
                }
                return; // baseline stays the first click's snapshot; one task only
            }
            if (player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            ItemStack preInput = cloneOrNull(furnaceInv.getItem(SLOT_INPUT));
            ItemStack preResult = cloneOrNull(furnaceInv.getItem(SLOT_RESULT));
            PendingFurnaceClick pending = new PendingFurnaceClick(playerId, furnaceId,
                    block.getWorld(), block.getX(), block.getY(), block.getZ(),
                    preInput, preResult, readLotId(preResult), rawSlot == SLOT_RESULT);
            pendingClicks.put(furnaceId, pending);
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    handleClickDiff(pending);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "furnace lot click diff skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "furnace lot click handling skipped", ex);
        }
    }

    /** Conflict/automation skip: zero stale available input for this furnace, saving only on change. */
    private void invalidateSkippedFurnace(PendingFurnaceClick pending) {
        World world = pending.world;
        if (world == null || !world.isChunkLoaded(pending.x >> 4, pending.z >> 4)) {
            return;
        }
        Block block = world.getBlockAt(pending.x, pending.y, pending.z);
        if (!(block.getState() instanceof Furnace)) {
            return;
        }
        Chunk chunk = block.getChunk();
        LifeContainerLotModel model = loadLedger(chunk);
        if (model.invalidateFurnaceAvailable(pending.furnaceId) > 0) {
            saveLedger(chunk, model);
        }
    }

    private void handleClickDiff(PendingFurnaceClick pending) {
        if (!pendingClicks.remove(pending.furnaceId, pending)) {
            return;
        }
        if (pending.conflict || recentAutomationTouches.containsKey(pending.furnaceId)) {
            // The tick diff cannot be attributed, so that tick's manual
            // take-outs are not applied either: invalidate stale available
            // input instead of letting it linger for a later hopper refill.
            invalidateSkippedFurnace(pending);
            return;
        }
        World world = pending.world;
        if (world == null || !world.isChunkLoaded(pending.x >> 4, pending.z >> 4)) {
            return;
        }
        Block block = world.getBlockAt(pending.x, pending.y, pending.z);
        if (!(block.getState() instanceof Furnace furnace)) {
            return;
        }
        FurnaceInventory inv = furnace.getInventory();
        Chunk chunk = block.getChunk();
        LifeContainerLotModel model = loadLedger(chunk);
        boolean dirty = false;

        // Input slot diff including type swaps (baseline -> final post state):
        // removal of the pre type, addition of the post type.
        String preType = typeNameOrNull(pending.preInput);
        int preAmount = amountOrZero(pending.preInput);
        ItemStack postInput = inv.getItem(SLOT_INPUT);
        String postType = typeNameOrNull(postInput);
        int postAmount = amountOrZero(postInput);
        if (preType != null && LifeContainerLotModel.DEFAULT_FURNACE_INPUTS.contains(preType)) {
            int removed;
            if (postType == null || !postType.equals(preType)) {
                removed = preAmount;
            } else {
                removed = Math.max(0, preAmount - postAmount);
            }
            if (removed > 0 && model.recordManualFurnaceRemoval(pending.furnaceId, preType, removed) > 0) {
                dirty = true;
            }
        }
        if (postType != null && LifeContainerLotModel.DEFAULT_FURNACE_INPUTS.contains(postType)) {
            int added;
            if (preType == null || !preType.equals(postType)) {
                added = postAmount;
            } else {
                added = Math.max(0, postAmount - preAmount);
            }
            if (added > 0 && model.registerOrExtendFurnaceLot(
                    pending.playerId, pending.furnaceId, postType, added) != null) {
                dirty = true;
            }
        }

        // Hand claim: only stamped pre output actually decreased this tick.
        int claimed = 0;
        String claimedInputKey = null;
        if (pending.resultSlotClicked && pending.preResultLotId != null && pending.preResult != null) {
            int moved = pending.preResult.getAmount()
                    - sameTypeAmount(pending.preResult, inv.getItem(SLOT_RESULT));
            if (moved > 0) {
                claimed = model.claimFurnace(
                        pending.preResultLotId, pending.furnaceId, pending.playerId, moved);
                if (claimed > 0) {
                    dirty = true;
                    FurnaceLot claimedLot = model.findFurnaceLot(pending.preResultLotId);
                    claimedInputKey = claimedLot != null ? claimedLot.inputKey() : null;
                }
            }
        }

        if (dirty) {
            saveLedger(chunk, model);
        }

        // Reward forwarding only after the ledger (with claimed) is saved:
        // a dropped/rejected task is fail-closed and can never be re-claimed.
        // The service call itself runs on the DB executor, never on main.
        if (claimed > 0 && claimedInputKey != null && service != null && runtime != null) {
            UUID playerId = pending.playerId;
            String inputMaterialName = claimedInputKey;
            String worldId = world.getUID().toString();
            int x = pending.x;
            int y = pending.y;
            int z = pending.z;
            int claimedCount = claimed;
            Instant completedAt = Instant.now();
            try {
                boolean accepted = runtime.submitDbTask(() -> {
                    try {
                        service.recordSmeltingActivity(playerId, inputMaterialName, worldId,
                                x, y, z, claimedCount, completedAt);
                    } catch (RuntimeException ex) {
                        logger.log(Level.FINE, "furnace smelting activity recording skipped", ex);
                    }
                });
                if (!accepted) {
                    logger.log(Level.FINE, "furnace smelting activity dropped (db queue saturated)");
                }
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "furnace smelting activity submit failed", ex);
            }
        }
    }

    // ---- smelt completion + result stamping (stamp before ledger save) --------_

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFurnaceSmelt(FurnaceSmeltEvent event) {
        try {
            Block block = event.getBlock();
            ItemStack source = event.getSource();
            ItemStack result = event.getResult();
            if (block == null || source == null || source.getType() == null || source.getType().isAir()
                    || result == null || result.getType() == null || result.getType().isAir()) {
                return;
            }
            String sourceName = source.getType().name();
            if (!LifeContainerLotModel.DEFAULT_FURNACE_INPUTS.contains(sourceName)) {
                return;
            }
            String furnaceId = blockId(block);
            String outputName = result.getType().name();
            ItemStack preResult;
            boolean preSnapshotValid;
            if (block.getState() instanceof Furnace furnaceState) {
                preResult = cloneOrNull(furnaceState.getInventory().getResult());
                preSnapshotValid = true;
            } else {
                // No trustworthy pre snapshot: never treat this as an empty
                // result slot (that would bypass the unstamped-stack guard).
                return;
            }
            ItemStack preSnapshot = preResult;
            boolean snapshotValid = preSnapshotValid;
            World world = block.getWorld();
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    handleSmeltComplete(world, x, y, z, furnaceId, sourceName, outputName, preSnapshot, snapshotValid);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "furnace lot smelt completion skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "furnace smelt lot handling skipped", ex);
        }
    }

    private void handleSmeltComplete(World world, int x, int y, int z, String furnaceId,
                                     String sourceName, String outputName, ItemStack preResult,
                                     boolean preSnapshotValid) {
        if (!preSnapshotValid || world == null || !world.isChunkLoaded(x >> 4, z >> 4)) {
            return;
        }
        Block block = world.getBlockAt(x, y, z);
        if (!(block.getState() instanceof Furnace furnace)) {
            return;
        }
        FurnaceInventory inv = furnace.getInventory();
        ItemStack postResult = inv.getResult();
        if (postResult == null || postResult.getType() == Material.AIR
                || !postResult.getType().name().equals(outputName)) {
            return;
        }
        ItemMeta meta = postResult.getItemMeta();
        if (meta == null) {
            return;
        }
        UUID existingLotId = readLotId(postResult);
        int preAmount = amountOrZero(preResult);
        String preType = typeNameOrNull(preResult);
        boolean preEmpty = preAmount == 0;
        boolean preStampedExpected = readLotId(preResult) != null
                && outputName.equals(preType)
                && (long) postResult.getAmount() == (long) preAmount + 1L;
        if (!preEmpty && !preStampedExpected) {
            return; // unstamped pre-existing stack or unexpected change: fail-closed
        }
        Chunk chunk = block.getChunk();
        LifeContainerLotModel model = loadLedger(chunk);
        FurnaceLot lot = model.recordFurnaceProduced(furnaceId, sourceName, outputName, 1);
        if (lot == null) {
            return;
        }
        if (existingLotId != null && !existingLotId.equals(lot.lotId())) {
            return; // discard in-memory production; never overwrite another lot's stamp
        }
        meta.getPersistentDataContainer().set(
                furnaceLotKey, PersistentDataType.STRING, lot.lotId().toString());
        if (!postResult.setItemMeta(meta)) {
            return;
        }
        inv.setResult(postResult);
        saveLedger(chunk, model);
    }

    // ---- automation guard ---------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        try {
            rememberAutomationTouch(event.getSource());
            rememberAutomationTouch(event.getDestination());
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "furnace automation touch tracking skipped", ex);
        }
    }

    private void rememberAutomationTouch(Inventory inventory) {
        if (!(inventory instanceof FurnaceInventory furnaceInv)) {
            return;
        }
        Block block = resolveBlock(furnaceInv);
        if (block == null) {
            return;
        }
        String furnaceId = blockId(block);
        recentAutomationTouches.merge(furnaceId, 1, Integer::sum);
        plugin.getServer().getScheduler().runTaskLater(plugin, () ->
                recentAutomationTouches.compute(furnaceId,
                        (id, count) -> count == null || count <= 1 ? null : count - 1), 2L);
    }

    // ---- block break / explosion cleanup -------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        try {
            Block block = event.getBlock();
            if (block != null && isFurnaceBlock(block)) {
                cleanupFurnace(block);
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "furnace lot break cleanup skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        cleanupExploded(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        cleanupExploded(event.blockList());
    }

    private void cleanupExploded(List<Block> blocks) {
        if (blocks == null) {
            return;
        }
        for (Block block : blocks) {
            try {
                if (block != null && isFurnaceBlock(block)) {
                    cleanupFurnace(block);
                }
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "furnace lot explosion cleanup skipped", ex);
            }
        }
    }

    private void cleanupFurnace(Block block) {
        Chunk chunk = block.getChunk();
        LifeContainerLotModel model = loadLedger(chunk);
        if (model.removeFurnaceLotsFor(blockId(block)) > 0) {
            saveLedger(chunk, model);
        }
    }

    private static boolean isFurnaceBlock(Block block) {
        if (block.getState() instanceof Furnace) {
            return true;
        }
        Material type = block.getType();
        return type == Material.FURNACE || type == Material.BLAST_FURNACE || type == Material.SMOKER;
    }

    // ---- query API --------------------------------------------------------------------

    /** Still-unclaimed produced total for {@code owner} at {@code furnace}; 0 on any failure. */
    public int unclaimedFor(Block furnace, UUID owner) {
        try {
            if (furnace == null || owner == null) {
                return 0;
            }
            return loadLedger(furnace.getChunk()).remainingUnclaimedFor(owner, blockId(furnace));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "furnace lot unclaimed query skipped", ex);
            return 0;
        }
    }

    /** Lot by id in the ledger of {@code furnace}'s chunk; empty on any failure. */
    public Optional<FurnaceLot> findLot(Block furnace, UUID lotId) {
        try {
            if (furnace == null || lotId == null) {
                return Optional.empty();
            }
            return Optional.ofNullable(loadLedger(furnace.getChunk()).findFurnaceLot(lotId));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "furnace lot lookup skipped", ex);
            return Optional.empty();
        }
    }

    // ---- ledger / item helpers ---------------------------------------------------------

    private LifeContainerLotModel loadLedger(Chunk chunk) {
        String encoded = chunk.getPersistentDataContainer().get(furnaceLotsKey, PersistentDataType.STRING);
        return LifeContainerLotModel.decode(encoded);
    }

    private void saveLedger(Chunk chunk, LifeContainerLotModel model) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        String encoded = model.encode();
        if (encoded.isEmpty()) {
            pdc.remove(furnaceLotsKey);
        } else {
            pdc.set(furnaceLotsKey, PersistentDataType.STRING, encoded);
        }
    }

    private UUID readLotId(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        String value = meta.getPersistentDataContainer().get(furnaceLotKey, PersistentDataType.STRING);
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Block resolveBlock(FurnaceInventory inv) {
        Furnace holder = inv.getHolder();
        if (holder != null) {
            return holder.getBlock();
        }
        Location location = inv.getLocation();
        if (location != null && location.getWorld() != null) {
            return location.getWorld().getBlockAt(location.getBlockX(), location.getBlockY(), location.getBlockZ());
        }
        return null;
    }

    static String blockId(Block block) {
        return block.getWorld().getUID() + ":" + block.getX() + ":" + block.getY() + ":" + block.getZ();
    }

    private static ItemStack cloneOrNull(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR) {
            return null;
        }
        return stack.clone();
    }

    private static String typeNameOrNull(ItemStack stack) {
        return stack == null || stack.getType() == Material.AIR ? null : stack.getType().name();
    }

    private static int amountOrZero(ItemStack stack) {
        return stack == null || stack.getType() == Material.AIR ? 0 : stack.getAmount();
    }

    private static int sameTypeAmount(ItemStack pre, ItemStack post) {
        if (post == null || post.getType() == Material.AIR || pre == null || pre.getType() != post.getType()) {
            return 0;
        }
        return post.getAmount();
    }
}
