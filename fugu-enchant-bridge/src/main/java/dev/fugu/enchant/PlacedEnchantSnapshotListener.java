package dev.fugu.enchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.io.File;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.TileState;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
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
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.inventory.ItemStack;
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

    public PlacedEnchantSnapshotListener(
            JavaPlugin plugin, EnchantLoreService lore, EnchantBridgeConfig config) {
        this.plugin = plugin;
        this.lore = lore;
        this.config = config;
        this.storeFile = new File(plugin.getDataFolder(), "placed-enchant-snapshots.yml");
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
        if (!EnchantLevels.hasAny(hand)) {
            snapshots.remove(key(event.getBlockPlaced().getLocation()));
            return;
        }
        if (infinityFreePlace(event, hand)) {
            snapshots.remove(key(event.getBlockPlaced().getLocation()));
            return;
        }
        snapshots.put(key(event.getBlockPlaced().getLocation()), hand.clone().serializeAsBytes());
        save();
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
        if (!hasSnapshot(block.getLocation())) {
            return;
        }
        if (!block.getType().isAir()) {
            return;
        }
        restoreSnapshot(block, null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!hasSnapshot(event.getBlock().getLocation())) {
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
        restoreSnapshot(event.getBlock(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent event) {
        if (!config.enabled()) {
            return;
        }
        boolean changed = false;
        for (Block block : event.blockList()) {
            changed |= restoreSnapshot(block, null);
        }
        if (changed) {
            save();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        if (!config.enabled()) {
            return;
        }
        boolean changed = false;
        for (Block block : event.blockList()) {
            changed |= restoreSnapshot(block, null);
        }
        if (changed) {
            save();
        }
    }

    /**
     * @return true if a snapshot was restored and dropped
     */
    private boolean restoreSnapshot(Block block, Container containerOverride) {
        if (block == null) {
            return false;
        }
        String locKey = key(block.getLocation());
        byte[] bytes = snapshots.remove(locKey);
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        save();
        ItemStack restored = ItemStack.deserializeBytes(bytes);
        if (restored == null || restored.getType().isAir()) {
            return false;
        }
        var state = block.getState(false);
        if (state instanceof TileState && !(state instanceof Container)) {
            return false;
        }
        lore.refresh(restored);
        Container container = containerOverride;
        if (container == null && state instanceof Container c) {
            container = c;
        }
        if (container != null) {
            restoreCurrentContents(restored, container);
        }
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
        for (String k : yaml.getKeys(false)) {
            String encoded = yaml.getString(k);
            if (encoded == null || encoded.isBlank()) {
                continue;
            }
            try {
                snapshots.put(k, Base64.getDecoder().decode(encoded));
            } catch (IllegalArgumentException ignored) {
                // bad row; skip
            }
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
