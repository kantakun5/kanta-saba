package dev.fugu.enchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Keeps enchanted placeable items reversible: place -> snapshot by block position; break -> same
 * item returned (enchants/PDC/lore/container meta intact). Also covers water/physics breaks that
 * skip player {@link BlockBreakEvent}.
 */
public final class PlacedEnchantSnapshotListener implements Listener {
    private final JavaPlugin plugin;
    private final EnchantLoreService lore;
    private final EnchantBridgeConfig config;
    private volatile Map<String, byte[]> snapshots = new ConcurrentHashMap<>();
    private final File storeFile;
    private final NamespacedKey fallingKey;
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private final Object saveLock = new Object();
    private final Object loadLock = new Object();
    private volatile boolean loadedSuccessfully = false;
    private volatile long loadGeneration = 0L;
    private final AtomicBoolean degradedWarned = new AtomicBoolean(false);
    private BukkitTask flushTask;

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
        flushTask =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimerAsynchronously(plugin, this::flushIfDirty, 40L, 40L);
    }

    public void stop() {
        if (flushTask != null) {
            flushTask.cancel();
            flushTask = null;
        }
        flushIfDirtySync();
    }

    /** True only after a fully successful strict load (B-243a R3). */
    public boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    /** Monotonic successful-load counter; reset to 0 when a load fails. */
    public long loadGeneration() {
        return loadGeneration;
    }

    private boolean canWrite() {
        if (loadedSuccessfully) {
            return true;
        }
        if (degradedWarned.compareAndSet(false, true)) {
            plugin.getLogger().warning(
                    "placed-enchant-snapshots store degraded (strict load failed); "
                            + "new snapshot writes are denied until a successful reload");
        }
        return false;
    }

    /** Pure read: snapshot exists at this cell or its paired half (door/bed/tall plant). */
    public boolean isProtected(java.util.UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return false;
        }
        if (snapshots.containsKey(worldId + ":" + x + ":" + y + ":" + z)) {
            return true;
        }
        org.bukkit.World world = org.bukkit.Bukkit.getWorld(worldId);
        if (world == null) {
            return false;
        }
        return isProtected(world.getBlockAt(x, y, z));
    }

    public boolean isProtected(Location loc) {
        return loc != null && hasSnapshot(loc);
    }

    /** Exact or paired-half snapshot presence for a block cell. */
    public boolean isProtected(Block block) {
        return block != null && hasSnapshot(block);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!canWrite()) {
            return;
        }
        ItemStack hand = event.getItemInHand();
        // Hoe tilling / axe stripping fire BlockPlaceEvent with the tool in hand. Only block items
        // may own a placed-block snapshot, otherwise farmland would restore a duplicated hoe.
        if (hand == null || hand.getType().isAir() || !hand.getType().isBlock()) {
            return;
        }
        if (!EnchantLevels.hasAny(hand)) {
            if (snapshots.remove(key(event.getBlockPlaced().getLocation())) != null) {
                markDirty();
            }
            return;
        }
        if (infinityFreePlace(event, hand)) {
            if (snapshots.remove(key(event.getBlockPlaced().getLocation())) != null) {
                markDirty();
            }
            return;
        }
        snapshots.put(key(event.getBlockPlaced().getLocation()), one(hand).serializeAsBytes());
        markDirty();
    }

    /** A placed block always represents exactly one item, even when placed from a stack. */
    static ItemStack one(ItemStack stack) {
        ItemStack copy = stack.clone();
        copy.setAmount(1);
        return copy;
    }

    /** Drops any snapshot at this block (e.g. after Infinity refunded the place). */
    public void clearSnapshot(Location loc) {
        if (loc == null || !canWrite()) {
            return;
        }
        if (snapshots.remove(key(loc)) != null) {
            markDirty();
        }
    }

    private boolean infinityFreePlace(BlockPlaceEvent event, ItemStack hand) {
        if (event.getPlayer().getGameMode() == GameMode.CREATIVE) {
            return false;
        }
        if (!InfinityPlacementRules.isSafeBuildingBlock(hand.getType(), hand)) {
            return false;
        }
        int raw = EnchantLevels.level(hand, Enchantment.INFINITY);
        int soft = EnchantHands.soft(raw, config.softCap(Enchantment.INFINITY));
        return InfinityUses.hasFreePlace(hand, soft, config.infinityUsesPerSoft(), plugin);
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
    private static Block pairedHalf(Block block) {
        if (block == null) {
            return null;
        }
        BlockData data = block.getBlockData();
        BlockFace offset = pairedHalfOffset(data);
        if (offset == null) {
            return null;
        }
        Block other = block.getRelative(offset);
        return isMatchedPairedHalf(block.getType(), data, other.getType(), other.getBlockData())
                ? other
                : null;
    }

    static BlockFace pairedHalfOffset(BlockData data) {
        if (data == null || data instanceof Stairs || data instanceof TrapDoor) {
            return null;
        }
        if (data instanceof Door door) {
            return door.getHalf() == Bisected.Half.TOP ? BlockFace.DOWN : BlockFace.UP;
        }
        if (data instanceof Bisected bisected) {
            return bisected.getHalf() == Bisected.Half.TOP ? BlockFace.DOWN : BlockFace.UP;
        }
        if (data instanceof Bed bed) {
            return bed.getPart() == Bed.Part.HEAD
                    ? bed.getFacing().getOppositeFace()
                    : bed.getFacing();
        }
        return null;
    }

    static boolean isMatchedPairedHalf(
            Material selfType, BlockData selfData, Material otherType, BlockData otherData) {
        if (selfType == null || otherType == null || selfType != otherType) {
            return false;
        }
        if (selfData instanceof Stairs || selfData instanceof TrapDoor) {
            return false;
        }
        if (selfData instanceof Bisected selfBi && otherData instanceof Bisected otherBi) {
            return selfBi.getHalf() != otherBi.getHalf();
        }
        if (selfData instanceof Bed selfBed && otherData instanceof Bed otherBed) {
            return selfBed.getPart() != otherBed.getPart();
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player != null && player.getGameMode() == GameMode.CREATIVE) {
            String locKey = snapshotKey(event.getBlock());
            if (locKey != null && snapshots.remove(locKey) != null) {
                markDirty();
            }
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

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        handlePistonMove(event, event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        handlePistonMove(event, event.getBlocks(), event.getDirection());
    }

    private void handlePistonMove(Cancellable event, List<Block> blocks, BlockFace direction) {
        if (!config.enabled() || blocks == null || blocks.isEmpty() || direction == null) {
            return;
        }
        if (!canWrite()) {
            return;
        }
        for (Block block : blocks) {
            if (block != null
                    && hasSnapshot(block)
                    && block.getPistonMoveReaction() == PistonMoveReaction.BREAK) {
                event.setCancelled(true);
                return;
            }
        }
        record MovedSnapshot(Location destination, byte[] bytes) {}
        List<MovedSnapshot> moved = new ArrayList<>();
        for (Block block : blocks) {
            if (block == null || block.getPistonMoveReaction() == PistonMoveReaction.BREAK) {
                continue;
            }
            byte[] bytes = snapshots.remove(key(block.getLocation()));
            if (bytes != null && bytes.length > 0) {
                moved.add(new MovedSnapshot(block.getRelative(direction).getLocation(), bytes));
            }
        }
        if (moved.isEmpty()) {
            return;
        }
        for (MovedSnapshot entry : moved) {
            snapshots.put(key(entry.destination()), entry.bytes());
        }
        markDirty();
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
            if (carried != null && carried.length > 0 && !event.getTo().isAir() && canWrite()) {
                snapshots.put(key(event.getBlock().getLocation()), carried);
                falling.getPersistentDataContainer().remove(fallingKey);
                markDirty();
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
        if (!canWrite()) {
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
        markDirty();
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
                            if (!canWrite() || !snapshots.containsKey(key(loc))) {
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
                                    markDirty();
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

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent event) {
        handleExplode(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        handleExplode(event.blockList());
    }

    private void handleExplode(List<Block> blockList) {
        if (!config.enabled() || blockList == null || blockList.isEmpty()) {
            return;
        }
        List<Block> extraAir = new ArrayList<>();
        Iterator<Block> it = blockList.iterator();
        while (it.hasNext()) {
            Block block = it.next();
            Block paired = pairedHalf(block);
            if (restoreSnapshot(block, null)) {
                it.remove();
                block.setType(Material.AIR, false);
                if (paired != null) {
                    extraAir.add(paired);
                }
            }
        }
        if (!extraAir.isEmpty()) {
            for (Block paired : extraAir) {
                blockList.remove(paired);
                paired.setType(Material.AIR, false);
            }
        }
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
        if (!canWrite()) {
            return false;
        }
        byte[] bytes = snapshots.get(locKey);
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        ItemStack restored = ItemStack.deserializeBytes(bytes);
        if (restored == null || restored.getType().isAir()) {
            return false;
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
        if (state instanceof Lectern lectern) {
            ItemStack book = lectern.getInventory().getItem(0);
            if (book != null && !book.getType().isAir()) {
                block.getWorld()
                        .dropItemNaturally(
                                block.getLocation().add(0.5, 0.5, 0.5), book.clone());
            }
            lectern.getInventory().clear();
        }
        if (state instanceof DecoratedPot pot) {
            for (ItemStack item : pot.getInventory().getContents()) {
                if (item != null && !item.getType().isAir()) {
                    block.getWorld()
                            .dropItemNaturally(
                                    block.getLocation().add(0.5, 0.5, 0.5), item.clone());
                }
            }
            pot.getInventory().clear();
        }
        snapshots.remove(locKey);
        markDirty();
        block.getWorld()
                .dropItemNaturally(
                        block.getLocation().add(0.5, 0.5, 0.5), restored);
        return true;
    }

    private static void restoreCurrentContents(ItemStack restored, Container container) {
        Inventory inv =
                (container instanceof Chest chest)
                        ? chest.getBlockInventory()
                        : container.getInventory();
        List<ItemStack> contents = new ArrayList<>(inv.getSize());
        for (ItemStack stack : inv.getContents()) {
            contents.add(stack == null ? ItemStack.empty() : stack.clone());
        }
        restored.setData(
                DataComponentTypes.CONTAINER,
                ItemContainerContents.containerContents(contents));
        inv.clear();
    }

    /** Outcome of a strict staging parse: validated entries plus legacy normalization flag. */
    record ParsedStore(Map<String, byte[]> entries, boolean normalized) {}

    /**
     * Strict load (B-243a R3): the file must be absent or the canonical empty form {@code {}}, or
     * a flat map of {@code <worldUuid>:<x>:<y>:<z>} to non-blank Base64 item bytes. Zero-byte and
     * whitespace-only files, duplicate keys, unknown/non-map roots and any malformed row fail the
     * whole load. Legacy {@code amount > 1} rows are normalized to 1.
     */
    private void load() {
        synchronized (loadLock) {
            if (!storeFile.exists()) {
                snapshots = new ConcurrentHashMap<>();
                loadedSuccessfully = true;
                loadGeneration = loadGeneration + 1L;
                degradedWarned.set(false);
                return;
            }
            try {
                String content = Files.readString(storeFile.toPath(), StandardCharsets.UTF_8);
                if (content.isEmpty() || content.isBlank()) {
                    throw new IllegalArgumentException("empty placed-enchant-snapshots.yml");
                }
                ParsedStore parsed = parseStrictContent(content, PlacedEnchantSnapshotListener::deserializeSnapshotItem);
                snapshots = new ConcurrentHashMap<>(parsed.entries());
                loadedSuccessfully = true;
                loadGeneration = loadGeneration + 1L;
                degradedWarned.set(false);
                if (parsed.normalized()) {
                    markDirty();
                }
            } catch (Exception ex) {
                loadedSuccessfully = false;
                loadGeneration = 0L;
                plugin.getLogger().warning(
                        "placed-enchant-snapshots.yml strict load failed; snapshots degraded "
                                + "(writes denied): "
                                + ex.getMessage());
            }
        }
    }

    /**
     * Pure staging parse used by {@link #load()} (and unit tests).
     *
     * @throws IllegalArgumentException on any schema violation
     */
    /** Minimal item surface used by the strict staging parse (testable without a live server). */
    interface SnapshotItem {
        boolean isAirItem();

        int amount();

        void setAmountOne();

        byte[] toBytes();
    }

    private static SnapshotItem deserializeSnapshotItem(byte[] bytes) {
        ItemStack stack = ItemStack.deserializeBytes(bytes);
        if (stack == null) {
            return null;
        }
        return new SnapshotItem() {
            @Override
            public boolean isAirItem() {
                return stack.getType().isAir();
            }

            @Override
            public int amount() {
                return stack.getAmount();
            }

            @Override
            public void setAmountOne() {
                stack.setAmount(1);
            }

            @Override
            public byte[] toBytes() {
                return stack.serializeAsBytes();
            }
        };
    }

    static ParsedStore parseStrictContent(
            String content, java.util.function.Function<byte[], SnapshotItem> deserializer) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("blank content");
        }
        // Stage 2 gate: Bukkit must also accept the document.
        try {
            new YamlConfiguration().loadFromString(content);
        } catch (Exception ex) {
            throw new IllegalArgumentException("YamlConfiguration rejected content: " + ex.getMessage(), ex);
        }
        Object raw;
        try {
            org.yaml.snakeyaml.LoaderOptions options = new org.yaml.snakeyaml.LoaderOptions();
            options.setAllowDuplicateKeys(false);
            raw = new org.yaml.snakeyaml.Yaml(options).load(content);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("SnakeYAML rejected content: " + ex.getMessage(), ex);
        }
        if (raw == null) {
            throw new IllegalArgumentException("null YAML root");
        }
        if (!(raw instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("YAML root is not a map");
        }
        Map<String, byte[]> staging = new java.util.LinkedHashMap<>();
        boolean normalized = false;
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String k)) {
                throw new IllegalArgumentException("non-string snapshot key");
            }
            validateSnapshotKey(k);
            if (!(entry.getValue() instanceof String encoded) || encoded.isBlank()) {
                throw new IllegalArgumentException("snapshot value must be non-blank string: " + k);
            }
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(encoded);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("snapshot value is not Base64: " + k, ex);
            }
            SnapshotItem stack;
            try {
                stack = deserializer.apply(decoded);
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("snapshot bytes do not deserialize: " + k, ex);
            }
            if (stack == null || stack.isAirItem()) {
                throw new IllegalArgumentException("snapshot item is AIR: " + k);
            }
            if (stack.amount() > 1) {
                stack.setAmountOne();
                try {
                    decoded = stack.toBytes();
                } catch (RuntimeException ex) {
                    throw new IllegalArgumentException("snapshot normalization failed: " + k, ex);
                }
                normalized = true;
            }
            staging.put(k, decoded);
        }
        return new ParsedStore(java.util.Collections.unmodifiableMap(staging), normalized);
    }

    private static void validateSnapshotKey(String key) {
        String[] parts = key.split(":", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("snapshot key must be <worldUuid>:<x>:<y>:<z>: " + key);
        }
        try {
            java.util.UUID.fromString(parts[0]);
            Integer.parseInt(parts[1]);
            Integer.parseInt(parts[2]);
            Integer.parseInt(parts[3]);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("malformed snapshot key: " + key, ex);
        }
    }

    private void markDirty() {
        dirty.set(true);
    }

    private void flushIfDirty() {
        if (!dirty.get()) {
            return;
        }
        flushIfDirtySync();
    }

    private void flushIfDirtySync() {
        if (!loadedSuccessfully) {
            return; // degraded: saves are fully suppressed (B-243a R3)
        }
        synchronized (saveLock) {
            if (!dirty.compareAndSet(true, false)) {
                return;
            }
            Map<String, String> encoded = encodeSnapshot(snapshots);
            try {
                saveSnapshotAtomic(storeFile.toPath(), encoded);
            } catch (Exception ex) {
                dirty.set(true);
                plugin.getLogger()
                        .warning("Failed saving placed-enchant snapshots: " + ex.getMessage());
            }
        }
    }

    private static Map<String, String> encodeSnapshot(Map<String, byte[]> source) {
        LinkedHashMap<String, String> encoded = new LinkedHashMap<>();
        // Deterministic key order: identical stores always serialize byte-identically.
        List<String> keys = new ArrayList<>(source.keySet());
        java.util.Collections.sort(keys);
        for (String key : keys) {
            byte[] value = source.get(key);
            if (key != null && value != null) {
                encoded.put(key, Base64.getEncoder().encodeToString(value));
            }
        }
        return Map.copyOf(encoded);
    }

    static void saveSnapshotAtomic(Path target, Map<String, String> entries) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        YamlConfiguration yaml = new YamlConfiguration();
        if (entries != null) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                yaml.set(e.getKey(), e.getValue());
            }
        }
        // Canonical empty form is "{}" (see strict load).
        String serialized =
                (entries == null || entries.isEmpty()) ? "{}\n" : yaml.saveToString();
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        try {
            Files.writeString(tmp, serialized, StandardCharsets.UTF_8);
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException | AccessDeniedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            Files.deleteIfExists(tmp);
            throw ex;
        }
    }

    private static String key(Location loc) {
        World world = loc.getWorld();
        String w = world == null ? "world" : world.getUID().toString();
        return w + ":" + loc.getBlockX() + ":" + loc.getBlockY() + ":" + loc.getBlockZ();
    }
}
