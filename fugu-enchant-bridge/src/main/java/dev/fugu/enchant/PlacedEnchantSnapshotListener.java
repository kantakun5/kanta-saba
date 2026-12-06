package dev.fugu.enchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.io.File;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.Iterator;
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
import org.bukkit.block.Container;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.Lectern;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Enderman;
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
    private final File storeFile;
    private final NamespacedKey fallingKey;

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
        if (!shouldSnapshot(hand)) {
            snapshots.remove(key(event.getBlockPlaced().getLocation()));
            return;
        }
        if (infinityFreePlace(event, hand)) {
            snapshots.remove(key(event.getBlockPlaced().getLocation()));
            return;
        }
        snapshots.put(key(event.getBlockPlaced().getLocation()), one(hand).serializeAsBytes());
        save();
    }

    /** A placed block always represents exactly one item, even when placed from a stack. */
    static ItemStack one(ItemStack stack) {
        ItemStack copy = stack.clone();
        copy.setAmount(1);
        return copy;
    }

    /**
     * Snapshot gate: enchanted blocks and gacha prize blocks (even without enchants) must keep
     * their PDC so placing/breaking never strips {@code fugu:gacha_prize}. The caller has already
     * verified that the item is a block.
     */
    static boolean shouldSnapshot(ItemStack hand) {
        return hand != null
                && !GachaPrizeTag.isAir(hand.getType())
                && GachaPrizeTag.shouldPreserve(hand);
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

    private boolean infinityFreePlace(BlockPlaceEvent event, ItemStack hand) {
        if (event.getPlayer().getGameMode() == GameMode.CREATIVE) {
            return false;
        }
        if (InfinityItemListener.isInfinityPlaceExcluded(hand)) {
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

    /** Prevent Endermen from picking up enchanted placed blocks (avoids restored+carried dupe). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEndermanPickup(EntityChangeBlockEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getEntity() instanceof Enderman
                && event.getTo().isAir()
                && hasSnapshot(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (event.getEntity() instanceof Enderman) {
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
        if (bytes == null || bytes.length == 0) {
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
            case SAND,
                    RED_SAND,
                    GRAVEL,
                    SUSPICIOUS_SAND,
                    SUSPICIOUS_GRAVEL,
                    ANVIL,
                    CHIPPED_ANVIL,
                    DAMAGED_ANVIL,
                    DRAGON_EGG,
                    POINTED_DRIPSTONE -> true;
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
            GachaPrizeTag.keepThroughRefresh(restored, () -> lore.refresh(restored));
            location.getWorld().dropItemNaturally(location, restored);
        } catch (RuntimeException ignored) {
            // bad row
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent event) {
        if (!config.enabled()) {
            return;
        }
        handleExplosion(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        if (!config.enabled()) {
            return;
        }
        handleExplosion(event.blockList());
    }

    /**
     * Restores snapshot-owned blocks in an explosion and removes them from vanilla's explosion list
     * after clearing container inventories and turning them to AIR, preventing vanilla double-drops
     * and container-content duplication.
     */
    private void handleExplosion(List<Block> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return;
        }
        boolean changed = false;
        Set<String> handledKeys = new HashSet<>();
        Iterator<Block> it = blocks.iterator();
        while (it.hasNext()) {
            Block block = it.next();
            if (block == null) {
                continue;
            }
            String blockKey = key(block.getLocation());
            if (handledKeys.contains(blockKey)) {
                it.remove();
                continue;
            }
            if (snapshotKey(block) == null) {
                continue;
            }
            Block other = pairedHalf(block);
            if (restoreSnapshot(block, null)) {
                clearBlockInventoryForRemoval(block);
                block.setType(Material.AIR, false);
                handledKeys.add(blockKey);
                if (other != null) {
                    clearBlockInventoryForRemoval(other);
                    other.setType(Material.AIR, false);
                    handledKeys.add(key(other.getLocation()));
                }
                it.remove();
                changed = true;
            }
        }
        if (changed) {
            save();
        }
    }

    private static void clearBlockInventoryForRemoval(Block block) {
        var state = block.getState(false);
        if (state instanceof Container c) {
            c.getInventory().clear();
        } else if (state instanceof Lectern lectern) {
            lectern.getInventory().clear();
        } else if (state instanceof DecoratedPot pot) {
            pot.getInventory().clear();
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
        GachaPrizeTag.keepThroughRefresh(restored, () -> lore.refresh(restored));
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
        }
        if (state instanceof DecoratedPot pot) {
            for (ItemStack item : pot.getInventory().getContents()) {
                if (item != null && !item.getType().isAir()) {
                    block.getWorld()
                            .dropItemNaturally(
                                    block.getLocation().add(0.5, 0.5, 0.5), item.clone());
                }
            }
        }
        snapshots.remove(locKey);
        save();
        block.getWorld()
                .dropItemNaturally(
                        block.getLocation().add(0.5, 0.5, 0.5), restored);
        return true;
    }

    private static void restoreCurrentContents(ItemStack restored, Container container) {
        List<ItemStack> contents = new ArrayList<>(container.getInventory().getSize());
        for (ItemStack stack : container.getInventory().getContents()) {
            contents.add(stack == null ? ItemStack.empty() : stack.clone());
        }
        restored.setData(
                DataComponentTypes.CONTAINER,
                ItemContainerContents.containerContents(contents));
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
