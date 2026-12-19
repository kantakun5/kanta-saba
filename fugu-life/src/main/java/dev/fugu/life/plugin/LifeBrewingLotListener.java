package dev.fugu.life.plugin;

import java.time.Instant;
import java.util.ArrayList;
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
import org.bukkit.block.BrewingStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.placed.LifeContainerLotModel;
import dev.fugu.life.placed.LifeContainerLotModel.BrewLot;

/**
 * Brewing lot tracking (B-245b Slice 2A, spec 3.10): manual survival staging
 * of bottles (slots 0..2) and ingredient (slot 3) ensures a lot owned by the
 * staging player (at most 3 bottles); manual take-out of unstamped bottles
 * decrements the recorded bottle count, so an automation refill cannot be
 * attributed to the manual lot at brew completion. {@link BrewEvent}
 * completion snapshots the bottle slots on the main thread, then on the next
 * tick newly brewed, still unstamped bottles are counted into the newest lot
 * with capacity and stamped with its id (meta is validated and stamped before
 * the ledger is saved). Clicks within one tick for one stand share a single
 * first-click baseline (pending map); a second player in the same tick marks
 * a conflict and the whole tick diff is skipped (fail-closed), as is any diff
 * at a position touched by automation ({@link InventoryMoveItemEvent}).
 * Paper 26.2 names the brewing stand inventory {@code BrewerInventory}.
 * A hand claim that actually consumes bottles ({@code claimed > 0}) stamps
 * the taken bottles {@code fugu_life:brew_rewarded} (best-effort) and, after
 * the ledger is saved, forwards the total to the companion UI service on the
 * DB executor (see {@link LifeCompanionUiService#recordBrewingActivity});
 * already-rewarded bottles are never claimed or re-stamped again. The legacy
 * single-argument constructor has no reward sink and records nothing.
 * Every handler is guarded so failures log at FINE only.
 */
public final class LifeBrewingLotListener implements Listener {

    static final String ITEM_KEY_NAME = "brew_lot";
    static final String LEDGER_KEY_NAME = "brew_lots";
    static final String ITEM_KEY_NAMESPACE = "fugu_life";
    static final String REWARDED_KEY_NAME = "brew_rewarded";

    private static final int BOTTLE_SLOTS = 3;
    private static final int SLOT_INGREDIENT = 3;

    private final JavaPlugin plugin;
    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private final Logger logger;
    private final NamespacedKey brewLotKey;
    private final NamespacedKey brewRewardedKey;
    private final NamespacedKey brewLotsKey;
    private final Map<String, Integer> recentAutomationTouches = new ConcurrentHashMap<>();
    private final Map<String, PendingBrewClick> pendingClicks = new ConcurrentHashMap<>();

    /** First-click baseline for one brewing stand within a single tick. */
    private static final class PendingBrewClick {
        final UUID playerId;
        final String standId;
        final World world;
        final int x;
        final int y;
        final int z;
        final ItemStack preIngredient;
        final ItemStack[] preBottles;
        final UUID[] preBottleLotIds;
        final boolean[] preBottleRewarded;
        final boolean[] bottleSlotClicked = new boolean[BOTTLE_SLOTS];
        boolean conflict;

        PendingBrewClick(UUID playerId, String standId, World world, int x, int y, int z,
                         ItemStack preIngredient, ItemStack[] preBottles, UUID[] preBottleLotIds,
                         boolean[] preBottleRewarded) {
            this.playerId = playerId;
            this.standId = standId;
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.preIngredient = preIngredient;
            this.preBottles = preBottles;
            this.preBottleLotIds = preBottleLotIds;
            this.preBottleRewarded = preBottleRewarded;
        }
    }

    /** Reward-sink-free constructor (legacy/test use): no brewing activity is recorded. */
    public LifeBrewingLotListener(JavaPlugin plugin) {
        this(plugin, null, null, null);
    }

    public LifeBrewingLotListener(JavaPlugin plugin, LifeCompanionUiService service,
                                  LifePluginRuntime runtime, Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.service = service;
        this.runtime = runtime;
        Logger pluginLogger = plugin.getLogger();
        this.logger = logger != null ? logger : pluginLogger != null ? pluginLogger
                : Logger.getLogger(LifeBrewingLotListener.class.getName());
        this.brewLotKey = new NamespacedKey("fugu_life", "brew_lot");
        this.brewRewardedKey = new NamespacedKey("fugu_life", "brew_rewarded");
        this.brewLotsKey = new NamespacedKey(plugin, LEDGER_KEY_NAME);
    }

    // ---- manual staging / hand claim via merged next-tick baseline diff ----------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        try {
            if (!(event.getWhoClicked() instanceof Player player)) {
                return;
            }
            Inventory top = event.getView().getTopInventory();
            if (!(top instanceof BrewerInventory brewerInv)) {
                return;
            }
            Block block = resolveBlock(brewerInv);
            if (block == null) {
                return;
            }
            String standId = blockId(block);
            UUID playerId = player.getUniqueId();
            int rawSlot = event.getRawSlot();
            PendingBrewClick existing = pendingClicks.get(standId);
            if (existing != null) {
                if (!existing.playerId.equals(playerId)) {
                    existing.conflict = true;
                }
                if (rawSlot >= 0 && rawSlot < BOTTLE_SLOTS) {
                    existing.bottleSlotClicked[rawSlot] = true;
                }
                return; // baseline stays the first click's snapshot; one task only
            }
            if (player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            ItemStack preIngredient = cloneOrNull(brewerInv.getItem(SLOT_INGREDIENT));
            ItemStack[] preBottles = new ItemStack[BOTTLE_SLOTS];
            UUID[] preBottleLotIds = new UUID[BOTTLE_SLOTS];
            boolean[] preBottleRewarded = new boolean[BOTTLE_SLOTS];
            for (int slot = 0; slot < BOTTLE_SLOTS; slot++) {
                preBottles[slot] = cloneOrNull(brewerInv.getItem(slot));
                preBottleLotIds[slot] = readLotId(preBottles[slot]);
                preBottleRewarded[slot] = isRewarded(preBottles[slot]);
            }
            PendingBrewClick pending = new PendingBrewClick(playerId, standId,
                    block.getWorld(), block.getX(), block.getY(), block.getZ(),
                    preIngredient, preBottles, preBottleLotIds, preBottleRewarded);
            if (rawSlot >= 0 && rawSlot < BOTTLE_SLOTS) {
                pending.bottleSlotClicked[rawSlot] = true;
            }
            pendingClicks.put(standId, pending);
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    handleClickDiff(pending);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "brew lot click diff skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "brew lot click handling skipped", ex);
        }
    }

    private void handleClickDiff(PendingBrewClick pending) {
        if (!pendingClicks.remove(pending.standId, pending)) {
            return;
        }
        if (pending.conflict || recentAutomationTouches.containsKey(pending.standId)) {
            // The tick diff cannot be attributed, so that tick's manual
            // bottle take-outs are not applied either: invalidate stale
            // unproduced bottle capacity instead of letting it linger.
            invalidateSkippedStand(pending);
            return;
        }
        World world = pending.world;
        if (world == null || !world.isChunkLoaded(pending.x >> 4, pending.z >> 4)) {
            return;
        }
        Block block = world.getBlockAt(pending.x, pending.y, pending.z);
        if (!(block.getState() instanceof BrewingStand stand)) {
            return;
        }
        BrewerInventory inv = stand.getInventory();
        Chunk chunk = block.getChunk();
        LifeContainerLotModel model = loadLedger(chunk);
        boolean dirty = false;

        ItemStack postIngredient = inv.getItem(SLOT_INGREDIENT);
        ItemStack[] postBottles = new ItemStack[BOTTLE_SLOTS];
        int preUnstamped = 0;
        int postUnstamped = 0;
        for (int slot = 0; slot < BOTTLE_SLOTS; slot++) {
            postBottles[slot] = inv.getItem(slot);
            if (pending.preBottles[slot] != null && pending.preBottleLotIds[slot] == null) {
                preUnstamped += pending.preBottles[slot].getAmount();
            }
            if (postBottles[slot] != null && !postBottles[slot].getType().isAir()
                    && readLotId(postBottles[slot]) == null) {
                postUnstamped += postBottles[slot].getAmount();
            }
        }

        // Unstamped bottle decrease first (manual take-out), then staging:
        // an unstamped increase, or an ingredient increase with any current
        // unstamped bottles, sets the lot bottle count to the current total.
        if (postUnstamped < preUnstamped) {
            int removed = preUnstamped - postUnstamped;
            if (model.recordManualBrewBottleRemoval(pending.standId, removed) > 0) {
                dirty = true;
            }
        }
        boolean ingredientIncreased = ingredientStaged(pending.preIngredient, postIngredient);
        if ((postUnstamped > preUnstamped || ingredientIncreased)
                && postIngredient != null && !postIngredient.getType().isAir()) {
            BrewLot lot = model.ensureBrewLot(pending.playerId, pending.standId,
                    postIngredient.getType().name(), postUnstamped);
            if (lot != null) {
                dirty = true;
            }
        }

        // Hand claim of stamped bottles, per clicked slot, actual decrease only.
        // Already-rewarded bottles are excluded from claiming entirely.
        List<UUID> claimedLotIds = new ArrayList<>();
        List<Integer> claimedCounts = new ArrayList<>();
        int totalClaimed = 0;
        for (int slot = 0; slot < BOTTLE_SLOTS; slot++) {
            if (!pending.bottleSlotClicked[slot] || pending.preBottleLotIds[slot] == null
                    || pending.preBottles[slot] == null || pending.preBottleRewarded[slot]) {
                continue;
            }
            int moved = pending.preBottles[slot].getAmount()
                    - sameTypeAmount(pending.preBottles[slot], postBottles[slot]);
            if (moved > 0) {
                int claimed = model.claimBrew(
                        pending.preBottleLotIds[slot], pending.standId, pending.playerId, moved);
                if (claimed > 0) {
                    dirty = true;
                    claimedLotIds.add(pending.preBottleLotIds[slot]);
                    claimedCounts.add(claimed);
                    totalClaimed += claimed;
                }
            }
        }

        if (dirty) {
            saveLedger(chunk, model);
        }

        if (totalClaimed > 0) {
            // Best-effort: mark the actually taken bottles as rewarded so
            // they can never be claimed again. Runs even without a reward
            // sink, and a stamping failure never blocks the recording below
            // (the model's claimed cap already prevents double-claims).
            Player player = null;
            try {
                player = plugin.getServer() != null
                        ? plugin.getServer().getPlayer(pending.playerId) : null;
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "brew rewarded player lookup skipped", ex);
            }
            if (player != null) {
                for (int i = 0; i < claimedLotIds.size(); i++) {
                    stampRewarded(player, claimedLotIds.get(i), claimedCounts.get(i));
                }
            }
            // Reward forwarding only after the ledger (with claimed) is
            // saved; a dropped task is fail-closed. The service runs on
            // the DB executor, never on the main thread.
            if (service != null && runtime != null) {
                UUID playerId = pending.playerId;
                String worldId = world.getUID().toString();
                int x = pending.x;
                int y = pending.y;
                int z = pending.z;
                int total = totalClaimed;
                Instant completedAt = Instant.now();
                try {
                    boolean accepted = runtime.submitDbTask(() -> {
                        try {
                            for (int off = 0; off < total; off += 3) {
                                int c = Math.min(3, total - off);
                                service.recordBrewingActivity(playerId, worldId, x, y, z, c, completedAt);
                            }
                        } catch (RuntimeException ex) {
                            logger.log(Level.FINE, "brew activity recording skipped", ex);
                        }
                    });
                    if (!accepted) {
                        logger.log(Level.FINE, "brew activity dropped (db queue saturated)");
                    }
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "brew activity submit failed", ex);
                }
            }
        }
    }

    /** Conflict/automation skip: cut stale unproduced bottle capacity for this stand, saving only on change. */
    private void invalidateSkippedStand(PendingBrewClick pending) {
        World world = pending.world;
        if (world == null || !world.isChunkLoaded(pending.x >> 4, pending.z >> 4)) {
            return;
        }
        Block block = world.getBlockAt(pending.x, pending.y, pending.z);
        if (!(block.getState() instanceof BrewingStand)) {
            return;
        }
        Chunk chunk = block.getChunk();
        LifeContainerLotModel model = loadLedger(chunk);
        if (model.invalidateBrewAvailable(pending.standId) > 0) {
            saveLedger(chunk, model);
        }
    }

    private static boolean ingredientStaged(ItemStack pre, ItemStack post) {
        if (post == null || post.getType().isAir()) {
            return false;
        }
        if (pre == null) {
            return true;
        }
        if (pre.getType() != post.getType()) {
            return true;
        }
        return post.getAmount() > pre.getAmount();
    }

    // ---- brew completion + bottle stamping (validate meta, stamp, then save) ------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBrew(BrewEvent event) {
        try {
            Block block = event.getBlock();
            BrewerInventory contents = event.getContents();
            if (block == null || contents == null) {
                return;
            }
            // Main-thread snapshot of the pre-brew bottle slots and ingredient.
            ItemStack[] preBottles = new ItemStack[BOTTLE_SLOTS];
            for (int slot = 0; slot < BOTTLE_SLOTS; slot++) {
                preBottles[slot] = cloneOrNull(contents.getItem(slot));
            }
            ItemStack preIngredient = cloneOrNull(contents.getItem(SLOT_INGREDIENT));
            String ingredientKey = preIngredient != null ? preIngredient.getType().name() : null;
            String standId = blockId(block);
            World world = block.getWorld();
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    handleBrewComplete(world, x, y, z, standId, ingredientKey, preBottles);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "brew lot completion handling skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "brew lot event handling skipped", ex);
        }
    }

    private void handleBrewComplete(World world, int x, int y, int z, String standId,
                                    String ingredientKey, ItemStack[] preBottles) {
        if (world == null || !world.isChunkLoaded(x >> 4, z >> 4)) {
            return;
        }
        Block block = world.getBlockAt(x, y, z);
        if (!(block.getState() instanceof BrewingStand stand)) {
            return;
        }
        BrewerInventory inv = stand.getInventory();
        List<Integer> newlyBrewed = new ArrayList<>();
        List<ItemStack> candidateStacks = new ArrayList<>();
        List<ItemMeta> candidateMetas = new ArrayList<>();
        for (int slot = 0; slot < BOTTLE_SLOTS; slot++) {
            ItemStack post = inv.getItem(slot);
            if (post == null || post.getType().isAir()) {
                continue;
            }
            ItemStack pre = preBottles[slot];
            boolean isNew = pre == null || !pre.isSimilar(post);
            if (!isNew) {
                continue;
            }
            if (readLotId(post) != null) {
                continue; // already stamped: never re-counted or overwritten
            }
            if (isRewarded(post)) {
                continue; // already rewarded: never re-produced or re-stamped (fail-closed)
            }
            ItemMeta meta = post.getItemMeta();
            if (meta == null) {
                return; // cannot stamp every candidate: record nothing (fail-closed)
            }
            newlyBrewed.add(slot);
            candidateStacks.add(post);
            candidateMetas.add(meta);
        }
        if (newlyBrewed.isEmpty()) {
            return;
        }
        Chunk chunk = block.getChunk();
        LifeContainerLotModel model = loadLedger(chunk);
        BrewLot lot = ingredientKey != null
                ? model.recordBrewProduced(standId, ingredientKey, newlyBrewed.size())
                : model.recordBrewProduced(standId, newlyBrewed.size(), null);
        if (lot == null) {
            return; // no lot (e.g. hopper staged) or insufficient capacity: stamp nothing
        }
        // Prepare a stamped clone for every candidate first; only when the
        // whole batch stamps cleanly are the clones placed and the ledger
        // saved, so a partial failure leaves neither a saved production
        // count nor a partially stamped stand.
        List<ItemStack> stampedStacks = new ArrayList<>();
        for (int i = 0; i < candidateStacks.size(); i++) {
            ItemStack stamped = candidateStacks.get(i).clone();
            ItemMeta stampedMeta = stamped.getItemMeta();
            if (stampedMeta == null) {
                return;
            }
            stampedMeta.getPersistentDataContainer().set(
                    brewLotKey, PersistentDataType.STRING, lot.lotId().toString());
            if (!stamped.setItemMeta(stampedMeta)) {
                return;
            }
            stampedStacks.add(stamped);
        }
        for (int i = 0; i < stampedStacks.size(); i++) {
            inv.setItem(newlyBrewed.get(i), stampedStacks.get(i));
        }
        saveLedger(chunk, model);
    }

    // ---- automation guard -------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        try {
            rememberAutomationTouch(event.getSource());
            rememberAutomationTouch(event.getDestination());
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "brew automation touch tracking skipped", ex);
        }
    }

    private void rememberAutomationTouch(Inventory inventory) {
        if (!(inventory instanceof BrewerInventory brewerInv)) {
            return;
        }
        Block block = resolveBlock(brewerInv);
        if (block == null) {
            return;
        }
        String standId = blockId(block);
        recentAutomationTouches.merge(standId, 1, Integer::sum);
        plugin.getServer().getScheduler().runTaskLater(plugin, () ->
                recentAutomationTouches.compute(standId,
                        (id, count) -> count == null || count <= 1 ? null : count - 1), 2L);
    }

    // ---- block break / explosion cleanup ------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        try {
            Block block = event.getBlock();
            if (block != null && isBrewingStandBlock(block)) {
                cleanupStand(block);
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "brew lot break cleanup skipped", ex);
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
                if (block != null && isBrewingStandBlock(block)) {
                    cleanupStand(block);
                }
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "brew lot explosion cleanup skipped", ex);
            }
        }
    }

    private void cleanupStand(Block block) {
        Chunk chunk = block.getChunk();
        LifeContainerLotModel model = loadLedger(chunk);
        if (model.removeBrewLotsFor(blockId(block)) > 0) {
            saveLedger(chunk, model);
        }
    }

    private static boolean isBrewingStandBlock(Block block) {
        return block.getState() instanceof BrewingStand || block.getType() == Material.BREWING_STAND;
    }

    // ---- query API ---------------------------------------------------------------------------

    /** Still-unclaimed produced total for {@code owner} at {@code stand}; 0 on any failure. */
    public int unclaimedFor(Block stand, UUID owner) {
        try {
            if (stand == null || owner == null) {
                return 0;
            }
            return loadLedger(stand.getChunk()).remainingUnclaimedBrewFor(owner, blockId(stand));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "brew lot unclaimed query skipped", ex);
            return 0;
        }
    }

    /** Lot by id in the ledger of {@code stand}'s chunk; empty on any failure. */
    public Optional<BrewLot> findLot(Block stand, UUID lotId) {
        try {
            if (stand == null || lotId == null) {
                return Optional.empty();
            }
            return Optional.ofNullable(loadLedger(stand.getChunk()).findBrewLot(lotId));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "brew lot lookup skipped", ex);
            return Optional.empty();
        }
    }

    // ---- ledger / item helpers ----------------------------------------------------------------

    private LifeContainerLotModel loadLedger(Chunk chunk) {
        String encoded = chunk.getPersistentDataContainer().get(brewLotsKey, PersistentDataType.STRING);
        return LifeContainerLotModel.decode(encoded);
    }

    private void saveLedger(Chunk chunk, LifeContainerLotModel model) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        String encoded = model.encode();
        if (encoded.isEmpty()) {
            pdc.remove(brewLotsKey);
        } else {
            pdc.set(brewLotsKey, PersistentDataType.STRING, encoded);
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
        String value = meta.getPersistentDataContainer().get(brewLotKey, PersistentDataType.STRING);
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private boolean isRewarded(ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        Byte value = meta.getPersistentDataContainer().get(brewRewardedKey, PersistentDataType.BYTE);
        return value != null && value.byteValue() == 1;
    }

    /**
     * Best-effort: stamps up to {@code claimed} actually taken bottles of
     * {@code lotId} in the player's inventory/cursor with
     * {@code fugu_life:brew_rewarded=1} so they can never be claimed again.
     * Whole stacks only (a stack larger than the remaining claimed count is
     * skipped); failures are logged at FINE and never propagated.
     */
    private void stampRewarded(Player player, UUID lotId, int claimed) {
        try {
            if (player == null || lotId == null || claimed <= 0) {
                return;
            }
            int remaining = claimed;
            ItemStack[] contents = player.getInventory().getContents();
            if (contents != null) {
                for (int i = 0; i < contents.length && remaining > 0; i++) {
                    ItemStack stack = contents[i];
                    if (stack == null || stack.getType().isAir() || stack.getAmount() > remaining) {
                        continue;
                    }
                    ItemStack stamped = stampedRewardedClone(stack, lotId);
                    if (stamped == null) {
                        continue;
                    }
                    player.getInventory().setItem(i, stamped);
                    remaining -= stack.getAmount();
                }
            }
            if (remaining > 0) {
                ItemStack cursor = player.getItemOnCursor();
                if (cursor != null && !cursor.getType().isAir() && cursor.getAmount() <= remaining) {
                    ItemStack stamped = stampedRewardedClone(cursor, lotId);
                    if (stamped != null) {
                        player.setItemOnCursor(stamped);
                    }
                }
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "brew rewarded stamping skipped", ex);
        }
    }

    /** Stamped clone of {@code stack}, or {@code null} when it must not be stamped. */
    private ItemStack stampedRewardedClone(ItemStack stack, UUID lotId) {
        if (stack == null || stack.getType() == Material.AIR
                || !lotId.equals(readLotId(stack)) || isRewarded(stack)) {
            return null;
        }
        ItemStack stamped = stack.clone();
        ItemMeta meta = stamped.getItemMeta();
        if (meta == null) {
            return null;
        }
        meta.getPersistentDataContainer().set(brewRewardedKey, PersistentDataType.BYTE, (byte) 1);
        return stamped.setItemMeta(meta) ? stamped : null;
    }

    private static Block resolveBlock(BrewerInventory inv) {
        BrewingStand holder = inv.getHolder();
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

    private static int sameTypeAmount(ItemStack pre, ItemStack post) {
        if (post == null || post.getType() == Material.AIR || pre == null || pre.getType() != post.getType()) {
            return 0;
        }
        return post.getAmount();
    }
}
