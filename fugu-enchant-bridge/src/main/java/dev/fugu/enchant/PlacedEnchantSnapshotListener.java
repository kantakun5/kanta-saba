package dev.fugu.enchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.io.File;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.Lectern;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Keeps enchanted placeable items reversible: place -> snapshot by block position; break -> same
 * item returned (enchants/PDC/lore/container meta intact). Also covers water/physics breaks that
 * skip player {@link BlockBreakEvent}.
 */
public final class PlacedEnchantSnapshotListener implements Listener {
    private final JavaPlugin plugin;
    private final EnchantLoreService lore;
    private final EnchantBridgeConfig config;
    private final Map<String, byte[]> snapshots = new ConcurrentHashMap<>();
    /** Restored items waiting for the explosion to finish (delivered once next tick). */
    private final ExplosionDropQueue<PendingDrop> pendingDrops = new ExplosionDropQueue<>();

    private boolean pendingDropScheduled;
    private final File storeFile;
    private final NamespacedKey fallingKey;

    private record PendingDrop(
            World world, Location location, List<ItemStack> items, String snapshotKey) {}

    public PlacedEnchantSnapshotListener(
            JavaPlugin plugin, EnchantLoreService lore, EnchantBridgeConfig config) {
        this.plugin = plugin;
        this.lore = lore;
        this.config = config;
        this.storeFile = new File(plugin.getDataFolder(), "placed-enchant-snapshots.yml");
        this.fallingKey = new NamespacedKey(plugin, "placed_falling_item");
    }

    public void start() {
        load();
    }

    public void stop() {
        save();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!config.enabled()) {
            return;
        }
        ItemStack hand = event.getItemInHand();
        // Hoe tilling / axe stripping fire BlockPlaceEvent with the tool in hand. Only block items
        // may own a placed-block snapshot, otherwise farmland would restore a duplicated hoe.
        if (hand == null || hand.getType().isAir() || !hand.getType().isBlock()) {
            return;
        }
        if (!EnchantLevels.hasAny(hand)) {
            snapshots.remove(key(event.getBlockPlaced().getLocation()));
            return;
        }
        // Infinity no longer refunds block placement (B-131 L-2), so every enchanted placed block
        // keeps its snapshot and breaking it returns the enchanted item.
        snapshots.put(key(event.getBlockPlaced().getLocation()), one(hand).serializeAsBytes());
        save();
    }

    /** A placed block always represents exactly one item, even when placed from a stack. */
    static ItemStack one(ItemStack stack) {
        ItemStack copy = stack.clone();
        copy.setAmount(1);
        return copy;
    }

    /** Drops any snapshot at this block (e.g. after Infinity refunded the place). */
    public void clearSnapshot(Location loc) {
        if (loc == null) {
            return;
        }
        if (snapshots.remove(key(loc)) != null) {
            save();
        }
    }

    public boolean hasSnapshot(Location loc) {
        if (loc == null) {
            return false;
        }
        return snapshots.containsKey(key(loc));
    }

    /** Exact or paired half (door/bed/tall plant) snapshot. */
    public boolean hasSnapshot(Block block) {
        return block != null && snapshotKey(block) != null;
    }

    private String snapshotKey(Block block) {
        String exact = key(block.getLocation());
        if (snapshots.containsKey(exact)) {
            return exact;
        }
        Block other = pairedHalf(block);
        if (other != null) {
            String paired = key(other.getLocation());
            if (snapshots.containsKey(paired)) {
                return paired;
            }
        }
        return null;
    }

    /**
     * The other half of a two-block item. The snapshot is stored at the half that was placed;
     * breaking the opposite half must still restore the same enchanted item.
     */
    static Block pairedHalf(Block block) {
        if (block == null) {
            return null;
        }
        var data = block.getBlockData();
        if (data instanceof Door door) {
            return block.getRelative(
                    door.getHalf() == Bisected.Half.TOP
                            ? org.bukkit.block.BlockFace.DOWN
                            : org.bukkit.block.BlockFace.UP);
        }
        if (data instanceof Bisected bisected) {
            return block.getRelative(
                    bisected.getHalf() == Bisected.Half.TOP
                            ? org.bukkit.block.BlockFace.DOWN
                            : org.bukkit.block.BlockFace.UP);
        }
        if (data instanceof Bed bed) {
            org.bukkit.block.BlockFace other =
                    bed.getPart() == Bed.Part.HEAD
                            ? bed.getFacing().getOppositeFace()
                            : bed.getFacing();
            return block.getRelative(other);
        }
        return null;
    }

    /**
     * The connected other half of a double chest, or null for a single chest / unconnected block.
     * A chest only pairs with the same facing on its left/right; the combined inventory check
     * rejects broken or half-invalid pairs so their data is left for vanilla.
     */
    static Block pairedChestHalf(Block block) {
        if (block == null) {
            return null;
        }
        try {
            if (!(block.getBlockData() instanceof org.bukkit.block.data.type.Chest chestData)) {
                return null;
            }
            if (chestData.getType() == org.bukkit.block.data.type.Chest.Type.SINGLE) {
                return null;
            }
            if (!(block.getState(false) instanceof Chest chest)
                    || !(chest.getInventory() instanceof DoubleChestInventory)) {
                return null;
            }
            for (BlockFace face :
                    new BlockFace[] {
                        BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
                    }) {
                Block other = block.getRelative(face);
                if (other.getBlockData() instanceof org.bukkit.block.data.type.Chest otherData
                        && otherData.getType()
                                != org.bukkit.block.data.type.Chest.Type.SINGLE
                        && otherData.getFacing() == chestData.getFacing()) {
                    return other;
                }
            }
        } catch (RuntimeException ignored) {
            // Unreadable block/inventory: treat as not paired and leave it for vanilla.
        }
        return null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player != null && player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        Container container = null;
        var state = event.getBlock().getState(false);
        if (state instanceof Container c) {
            container = c;
        }
        if (restoreSnapshot(event.getBlock(), container)) {
            event.setDropItems(false);
            event.setExpToDrop(0);
        }
    }

    /** Water/physics/pop-off breaks that never fire {@link BlockBreakEvent}. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPhysics(BlockPhysicsEvent event) {
        if (!config.enabled()) {
            return;
        }
        Block block = event.getBlock();
        String locKey = snapshotKey(block);
        if (locKey == null) {
            return;
        }
        if (!block.getType().isAir()) {
            return;
        }
        byte[] bytes = snapshots.get(locKey);
        if (bytes != null && isFallingSnapshot(bytes)) {
            // Vanilla is about to spawn a FallingBlock here. Move the snapshot onto the entity
            // instead of dropping now, so the landing block carries it (no vanilla+enchanted pair).
            scheduleFallingTransfer(block);
            return;
        }
        restoreSnapshot(block, null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getEntity() instanceof FallingBlock falling) {
            byte[] carried =
                    falling.getPersistentDataContainer()
                            .get(fallingKey, PersistentDataType.BYTE_ARRAY);
            if (carried != null && carried.length > 0 && !event.getTo().isAir()) {
                snapshots.put(key(event.getBlock().getLocation()), carried);
                falling.getPersistentDataContainer().remove(fallingKey);
                save();
            }
            return;
        }
        if (!hasSnapshot(event.getBlock())) {
            return;
        }
        if (!event.getTo().isAir()) {
            return;
        }
        restoreSnapshot(event.getBlock(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent event) {
        if (!config.enabled()) {
            return;
        }
        Material oldType = event.getBlock().getType();
        Material newType = event.getNewState().getType();
        if (isCoral(oldType) && isCoral(newType)) {
            // Live coral -> dead coral. Keep the snapshot on the dead coral; breaking it later
            // returns the original enchanted coral (no extra vanilla block).
            return;
        }
        restoreSnapshot(event.getBlock(), null);
    }

    /** FallingBlock spawn: take over the snapshot from the source block. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFallingSpawn(EntitySpawnEvent event) {
        if (!config.enabled() || !(event.getEntity() instanceof FallingBlock falling)) {
            return;
        }
        Location source = fallingSource(falling);
        if (source == null) {
            return;
        }
        byte[] bytes = snapshots.get(key(source));
        if (bytes == null || bytes.length == 0 || !isFallingSnapshot(bytes)) {
            return;
        }
        falling.getPersistentDataContainer().set(fallingKey, PersistentDataType.BYTE_ARRAY, bytes);
        // We drop the enchanted item ourselves; suppress the plain vanilla sand/gravel drop.
        suppressVanillaDrop(falling);
        snapshots.remove(key(source));
        save();
    }

    /** FallingBlock died without placing its block (torch/slab edge, void, explosion). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onFallingRemove(EntityRemoveEvent event) {
        if (!config.enabled() || !(event.getEntity() instanceof FallingBlock falling)) {
            return;
        }
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            return;
        }
        byte[] bytes =
                falling.getPersistentDataContainer()
                        .get(fallingKey, PersistentDataType.BYTE_ARRAY);
        if (bytes == null || bytes.length == 0) {
            return;
        }
        falling.getPersistentDataContainer().remove(fallingKey);
        dropRestored(falling.getLocation(), bytes);
    }

    /** Vanilla item drop from a falling block: replace it with the enchanted item. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFallingDrop(EntityDropItemEvent event) {
        if (!config.enabled() || !(event.getEntity() instanceof FallingBlock falling)) {
            return;
        }
        byte[] bytes =
                falling.getPersistentDataContainer()
                        .get(fallingKey, PersistentDataType.BYTE_ARRAY);
        if (bytes == null || bytes.length == 0) {
            return;
        }
        event.setCancelled(true);
        falling.getPersistentDataContainer().remove(fallingKey);
        dropRestored(falling.getLocation(), bytes);
    }

    private void scheduleFallingTransfer(Block source) {
        Location loc = source.getLocation();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!snapshots.containsKey(key(loc))) {
                                return;
                            }
                            FallingBlock falling = nearbyFalling(source);
                            if (falling != null) {
                                byte[] bytes = snapshots.remove(key(loc));
                                if (bytes != null) {
                                    falling.getPersistentDataContainer()
                                            .set(
                                                    fallingKey,
                                                    PersistentDataType.BYTE_ARRAY,
                                                    bytes);
                                    suppressVanillaDrop(falling);
                                    save();
                                }
                                return;
                            }
                            restoreSnapshot(source, null);
                        });
    }

    private FallingBlock nearbyFalling(Block source) {
        World world = source.getWorld();
        if (world == null) {
            return null;
        }
        Location center = source.getLocation().add(0.5, 0.5, 0.5);
        FallingBlock loose = null;
        for (Entity entity : world.getNearbyEntities(center, 2.0, 3.0, 2.0)) {
            if (!(entity instanceof FallingBlock falling)) {
                continue;
            }
            Location src = fallingSource(falling);
            if (src != null && sameBlock(src, source)) {
                return falling;
            }
            if (sameBlock(falling.getLocation(), source)) {
                loose = falling;
            }
        }
        return loose;
    }

    private static Location fallingSource(FallingBlock falling) {
        Location origin = falling.getOrigin();
        return origin != null ? origin : falling.getLocation();
    }

    /** Vanilla {@code setDropItem} is old API; keep the call in one suppressed place. */
    @SuppressWarnings("deprecation")
    private static void suppressVanillaDrop(FallingBlock falling) {
        falling.setDropItem(false);
    }

    private static boolean sameBlock(Location a, Block b) {
        return a != null
                && b != null
                && a.getWorld() != null
                && a.getWorld().equals(b.getWorld())
                && a.getBlockX() == b.getX()
                && a.getBlockY() == b.getY()
                && a.getBlockZ() == b.getZ();
    }

    private boolean isFallingSnapshot(byte[] bytes) {
        try {
            ItemStack stack = ItemStack.deserializeBytes(bytes);
            return stack != null && isFallingMaterial(stack.getType());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static boolean isFallingMaterial(Material material) {
        if (material == null) {
            return false;
        }
        return switch (material) {
            case SAND, RED_SAND, GRAVEL, SUSPICIOUS_SAND, SUSPICIOUS_GRAVEL -> true;
            default -> material.name().endsWith("_CONCRETE_POWDER");
        };
    }

    static boolean isCoral(Material material) {
        return material != null && material.name().contains("CORAL");
    }

    private void dropRestored(Location location, byte[] bytes) {
        if (location == null || location.getWorld() == null) {
            return;
        }
        try {
            ItemStack restored = ItemStack.deserializeBytes(bytes);
            if (restored == null || restored.getType().isAir()) {
                return;
            }
            restored.setAmount(1);
            lore.refresh(restored);
            location.getWorld().dropItemNaturally(location, restored);
        } catch (RuntimeException ignored) {
            // bad row
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent event) {
        clearRestored(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        clearRestored(event.blockList());
    }

    /**
     * B-131 PC-02: after a snapshot was restored (and its item dropped), remove the block from the
     * explosion's block list and clear it without vanilla drops. Removing from the list alone would
     * leave the block standing (a second copy), and leaving it in the list would let vanilla drop a
     * plain block on top of the restored enchanted item.
     *
     * <p>{@code setYield(0)} is deliberately not used: it would suppress drops for every block in
     * the explosion. A failed restore stays in the list so vanilla can still drop something.
     */
    private void clearRestored(List<Block> blocks) {
        if (!config.enabled() || blocks == null || blocks.isEmpty()) {
            return;
        }
        // Positions actually removed by this explosion. Only these may be restored; a half that
        // survived outside the blast is deliberately left in the world (no duplicate item).
        Set<String> destroyed = new HashSet<>();
        for (Block block : blocks) {
            if (block != null) {
                destroyed.add(key(block.getLocation()));
            }
        }
        List<Block> toClear = new ArrayList<>();
        for (Block block : blocks) {
            if (block == null) {
                continue;
            }
            // Capture the paired half and the live contents before any setType(AIR) loses them.
            Block paired = pairedHalf(block);
            String locKey = snapshotKey(block);
            if (locKey == null) {
                // B-131 user decision: the plain half of a one-sided Bridge double chest is part
                // of the protected set. Without a snapshot it normally falls through to vanilla,
                // which can spill (and lose) its 27 slots. Queue it only when the connected
                // partner is a Bridge snapshot chest and this half itself is explosion-listed.
                if (queuePlainChestHalf(block, destroyed)) {
                    toClear.add(block);
                }
                continue;
            }
            if (!pendingDrops.contains(locKey)) {
                List<ItemStack> items = buildRestoredItems(block, null);
                boolean restored = items != null && !items.isEmpty();
                if (ExplosionRestore.decide(restored)
                        != ExplosionRestore.Action.CLEAR_BLOCK) {
                    // Corrupt/absent snapshot: leave the block for vanilla (no asset loss).
                    continue;
                }
                pendingDrops.offer(
                        locKey,
                        new PendingDrop(
                                block.getWorld(),
                                block.getLocation().add(0.5, 0.5, 0.5),
                                items,
                                locKey));
                // The restored item already contains this half's contents. Empty the block
                // inventory before setType(AIR) so the vanilla block removal cannot also drop a
                // second set of contents.
                clearRestoredContents(block);
                // One-sided double chest: the connected plain half is destroyed in the same
                // explosion, so queue its own 27 slots and body too (2 bodies / 54 contents).
                Block plain = pairedChestHalf(block);
                if (plain != null && !hasSnapshot(plain) && queuePlainChestHalf(plain, destroyed)) {
                    toClear.add(plain);
                }
            }
            toClear.add(block);
            // Doors / beds / tall plants: vanilla pops the other half when one half breaks. Clear
            // it too, otherwise a floating half can drop a plain block later (a second copy).
            if (paired != null) {
                toClear.add(paired);
            }
        }
        if (toClear.isEmpty()) {
            return;
        }
        blocks.removeAll(toClear);
        for (Block block : toClear) {
            if (!block.getType().isAir()) {
                block.setType(Material.AIR, false);
            }
        }
        schedulePendingDrops();
    }

    /** Queue one explosion batch for the next tick; the explosion can no longer kill the drops. */
    private void schedulePendingDrops() {
        if (pendingDrops.size() == 0 || pendingDropScheduled) {
            return;
        }
        pendingDropScheduled = true;
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            pendingDropScheduled = false;
                            deliverPendingDrops();
                        });
    }

    /**
     * Deliver each queued snapshot exactly once after the explosion. If the world/chunk is not
     * available, keep the snapshot on disk for a later recovery/manual check instead of silently
     * deleting it (the item is not delivered in that case).
     */
    private void deliverPendingDrops() {
        List<PendingDrop> batch = pendingDrops.drain();
        boolean changed = false;
        for (PendingDrop drop : batch) {
            World world = drop.world();
            Location location = drop.location();
            if (world == null
                    || location == null
                    || !world.isChunkLoaded(
                            location.getBlockX() >> 4, location.getBlockZ() >> 4)) {
                plugin.getLogger()
                        .warning(
                                "Deferred enchant restore skipped (world/chunk unavailable): "
                                        + drop.snapshotKey());
                continue;
            }
            Location safe = safeDropLocation(location);
            boolean delivered = true;
            for (ItemStack item : drop.items()) {
                if (item == null || item.getType().isAir()) {
                    continue;
                }
                try {
                    world.dropItemNaturally(safe, item);
                } catch (RuntimeException ex) {
                    delivered = false;
                    plugin.getLogger()
                            .warning(
                                    "Deferred enchant restore failed: "
                                            + drop.snapshotKey()
                                            + " "
                                            + ex.getMessage());
                    break;
                }
            }
            if (delivered) {
                snapshots.remove(drop.snapshotKey());
                changed = true;
            }
        }
        if (changed) {
            save();
        }
    }

    /** Prefer the exploded block's centre; if something occupies it, use the air above it. */
    private static Location safeDropLocation(Location center) {
        Block block = center.getBlock();
        if (block.getType().isAir()) {
            Material below = block.getRelative(0, -1, 0).getType();
            if (below == Material.LAVA || below == Material.FIRE || below == Material.SOUL_FIRE) {
                Block above = block.getRelative(0, 1, 0);
                if (above.getType().isAir()) {
                    return above.getLocation().add(0.5, 0.5, 0.5);
                }
            }
            return center;
        }
        Block above = block.getRelative(0, 1, 0);
        return above.getType().isAir()
                ? above.getLocation().add(0.5, 0.5, 0.5)
                : center;
    }

    /**
     * @return true if a snapshot was restored and dropped
     */
    private boolean restoreSnapshot(Block block, Container containerOverride) {
        if (block == null) {
            return false;
        }
        String locKey = snapshotKey(block);
        if (locKey == null) {
            return false;
        }
        // An explosion already queued this snapshot for next-tick delivery. A physics/entity
        // event caused by setting the block to air must not restore it a second time.
        if (pendingDrops.contains(locKey)) {
            return false;
        }
        List<ItemStack> items = buildRestoredItems(block, containerOverride);
        if (items == null || items.isEmpty()) {
            return false;
        }
        snapshots.remove(locKey);
        save();
        Location at = block.getLocation().add(0.5, 0.5, 0.5);
        for (ItemStack item : items) {
            block.getWorld().dropItemNaturally(at, item);
        }
        return true;
    }

    /**
     * Build the restored item(s) from a snapshot without removing the snapshot or dropping
     * anything. Explosion handling queues the result for the next tick; normal breaks drop it
     * immediately.
     */
    private List<ItemStack> buildRestoredItems(Block block, Container containerOverride) {
        if (block == null) {
            return null;
        }
        String locKey = snapshotKey(block);
        if (locKey == null) {
            return null;
        }
        byte[] bytes = snapshots.get(locKey);
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            ItemStack restored = ItemStack.deserializeBytes(bytes);
            if (restored == null || restored.getType().isAir()) {
                return null;
            }
            // Snapshots written before B-109b may carry the whole hand stack.
            restored.setAmount(1);
            var state = block.getState(false);
            // Decorated pots and lecterns are TileStates but not Containers. They still need the
            // enchanted item back; only containers get their live contents copied in.
            lore.refresh(restored);
            Container container = containerOverride;
            if (container == null && state instanceof Container c) {
                container = c;
            }
            if (container != null) {
                restoreCurrentContents(restored, container);
            }
            List<ItemStack> items = new ArrayList<>();
            items.add(restored);
            if (state instanceof Lectern lectern) {
                ItemStack book = lectern.getInventory().getItem(0);
                if (book != null && !book.getType().isAir()) {
                    items.add(book.clone());
                }
            }
            if (state instanceof DecoratedPot pot) {
                for (ItemStack item : pot.getInventory().getContents()) {
                    if (item != null && !item.getType().isAir()) {
                        items.add(item.clone());
                    }
                }
            }
            return items;
        } catch (RuntimeException ex) {
            // Corrupt snapshot / unreadable state: leave the block for vanilla, but keep the
            // snapshot so the cause is diagnosable instead of silently deleting it.
            plugin.getLogger()
                    .warning(
                            "Failed to build restored item at "
                                    + locKey
                                    + ": "
                                    + ex.getClass().getSimpleName()
                                    + ": "
                                    + ex.getMessage());
            return null;
        }
    }

    /**
     * The restored item owns only this block's inventory. For a double chest,
     * {@link Chest#getInventory()} is the combined {@code DoubleChestInventory}; copying that would
     * put both halves' items into each restored chest (duplication). {@link
     * Chest#getBlockInventory()} is the single half's 27 slots. The other half remains in the world
     * (or is handled by its own snapshot) and keeps its own contents.
     */
    static org.bukkit.inventory.Inventory inventoryForSnapshot(Container container) {
        if (container instanceof Chest chest) {
            return chest.getBlockInventory();
        }
        return container.getInventory();
    }

    /**
     * Empty the block's own live inventory after its contents were captured into the restored
     * item. Without this, removing the block for the explosion lets vanilla spill the same contents
     * a second time (B-131 X2: 27 loose diamonds next to each restored 27-diamond chest).
     *
     * <p>Only the single half of a double chest is touched ({@link Chest#getBlockInventory()});
     * the other half has its own snapshot/contents. A failed delivery keeps the snapshot, and the
     * live contents are already part of the queued item.
     */
    static void clearRestoredContents(Block block) {
        if (block == null) {
            return;
        }
        // getState(false) is the live state; a snapshot state would clear a copy only.
        var state = block.getState(false);
        if (state instanceof Lectern lectern) {
            lectern.getInventory().clear();
            return;
        }
        if (state instanceof DecoratedPot pot) {
            pot.getInventory().clear();
            return;
        }
        if (state instanceof Container container) {
            inventoryForSnapshot(container).clear();
        }
    }

    private static void restoreCurrentContents(ItemStack restored, Container container) {
        var inventory = inventoryForSnapshot(container);
        List<ItemStack> contents = new ArrayList<>(inventory.getSize());
        for (ItemStack stack : inventory.getContents()) {
            contents.add(stack == null ? ItemStack.empty() : stack.clone());
        }
        restored.setData(
                DataComponentTypes.CONTAINER,
                ItemContainerContents.containerContents(contents));
    }

    /**
     * Gate for the plain half of a one-sided Bridge double chest. Both halves must really be in
     * this explosion ({@code blockInDestroyedList}), the block must not own a snapshot (those use
     * the normal path), and only a connected partner with a snapshot makes this half Bridge-owned.
     * Anything else keeps the old vanilla behaviour.
     */
    static boolean shouldQueuePlainChestHalf(
            boolean blockHasOwnSnapshot,
            boolean partnerConnected,
            boolean partnerHasSnapshot,
            boolean blockInDestroyedList,
            boolean alreadyQueued) {
        return !blockHasOwnSnapshot
                && partnerConnected
                && partnerHasSnapshot
                && blockInDestroyedList
                && !alreadyQueued;
    }

    /**
     * Queue the destroyed plain half of a one-sided double chest: one chest body plus only this
     * half's 27 live slots. Returns false without touching the block (no queue, no clear) when the
     * pair is invalid, the block is not part of this explosion, or the body cannot be read; the
     * caller then leaves it in the block list for vanilla.
     */
    private boolean queuePlainChestHalf(Block block, Set<String> destroyed) {
        if (block == null) {
            return false;
        }
        String plainKey = key(block.getLocation());
        Block partner = pairedChestHalf(block);
        boolean partnerConnected = partner != null;
        boolean partnerHasSnapshot = partnerConnected && hasSnapshot(partner);
        if (!shouldQueuePlainChestHalf(
                hasSnapshot(block),
                partnerConnected,
                partnerHasSnapshot,
                destroyed.contains(plainKey),
                pendingDrops.contains(plainKey))) {
            return false;
        }
        List<ItemStack> items = buildPlainChestItems(block);
        if (items == null || items.isEmpty()) {
            return false;
        }
        if (!pendingDrops.offer(
                plainKey,
                new PendingDrop(
                        block.getWorld(),
                        block.getLocation().add(0.5, 0.5, 0.5),
                        items,
                        plainKey))) {
            return false;
        }
        // Queued item owns this half's contents; clear the live half so vanilla cannot spill a
        // second copy while the explosion finalises.
        clearRestoredContents(block);
        return true;
    }

    /**
     * The plain half's body uses the vanilla chest item (or trapped chest) for this material and
     * carries exactly this half's 27 slots. A snapshot is not involved, so nothing is deleted
     * here; failure returns null and leaves the block for vanilla.
     */
    private List<ItemStack> buildPlainChestItems(Block block) {
        Material type = block.getType();
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST) {
            return null;
        }
        try {
            if (!(block.getState(false) instanceof Chest chest)) {
                return null;
            }
            // A loot-table chest has no stable contents yet; vanilla must roll/drop it. Never
            // clear it here, otherwise the loot would be lost.
            if (chest instanceof org.bukkit.loot.Lootable lootable
                    && lootable.getLootTable() != null) {
                return null;
            }
            ItemStack body = new ItemStack(type, 1);
            restoreCurrentContents(body, chest);
            List<ItemStack> items = new ArrayList<>(1);
            items.add(body);
            return items;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .warning(
                            "Failed to build plain chest half at "
                                    + key(block.getLocation())
                                    + ": "
                                    + ex.getClass().getSimpleName()
                                    + ": "
                                    + ex.getMessage());
            return null;
        }
    }

    private void load() {
        snapshots.clear();
        if (!storeFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storeFile);
        boolean normalized = false;
        for (String k : yaml.getKeys(false)) {
            String encoded = yaml.getString(k);
            if (encoded == null || encoded.isBlank()) {
                continue;
            }
            try {
                byte[] decoded = Base64.getDecoder().decode(encoded);
                ItemStack stack = ItemStack.deserializeBytes(decoded);
                if (stack != null && stack.getAmount() > 1) {
                    stack.setAmount(1);
                    decoded = stack.serializeAsBytes();
                    normalized = true;
                }
                snapshots.put(k, decoded);
            } catch (RuntimeException ignored) {
                // bad row; skip
            }
        }
        if (normalized) {
            save();
        }
    }

    private void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<String, byte[]> e : snapshots.entrySet()) {
            yaml.set(e.getKey(), Base64.getEncoder().encodeToString(e.getValue()));
        }
        try {
            if (!plugin.getDataFolder().exists()) {
                plugin.getDataFolder().mkdirs();
            }
            yaml.save(storeFile);
        } catch (Exception ex) {
            plugin.getLogger().warning("Failed saving placed-enchant snapshots: " + ex.getMessage());
        }
    }

    private static String key(Location loc) {
        World world = loc.getWorld();
        String w = world == null ? "world" : world.getUID().toString();
        return w + ":" + loc.getBlockX() + ":" + loc.getBlockY() + ":" + loc.getBlockZ();
    }
}
