package dev.fugu.signshop;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;

/**
 * YAML shop registry under plugin data folder.
 *
 * <p>Writes are atomic: the new file goes to {@code shops.yml.tmp}, the previous good file is copied
 * to {@code shops.yml.bak}, then the temp file replaces the target. If the file cannot be parsed,
 * the store tries the backup and otherwise becomes read-only so an empty in-memory map can never
 * overwrite the existing shops.
 */
public final class ShopStore {
    private final File file;
    private final File backupFile;
    private final Logger logger;
    private final Map<UUID, ShopRecord> byId = new LinkedHashMap<>();
    private final Map<String, UUID> bySignKey = new LinkedHashMap<>();
    private final Map<String, UUID> byChestKey = new LinkedHashMap<>();
    private boolean readOnly;

    public ShopStore(File file, Logger logger) {
        this.file = file;
        File parent = file.getParentFile();
        this.backupFile =
                new File(parent == null ? new File(".") : parent, file.getName() + ".bak");
        this.logger = logger;
    }

    public synchronized boolean readOnly() {
        return readOnly;
    }

    public synchronized void load() {
        if (!file.isFile()) {
            if (backupFile.isFile()) {
                if (loadFrom(backupFile)) {
                    readOnly = false;
                    logger.warning("shops.yml missing; loaded backup " + backupFile.getName());
                    return;
                }
                readOnly = true;
                logger.severe(
                        "shops.yml is missing and "
                                + backupFile.getName()
                                + " is unreadable; sign-shop edits are disabled");
                return;
            }
            clear();
            readOnly = false;
            return;
        }
        if (loadFrom(file)) {
            readOnly = false;
            logger.info("Loaded " + byId.size() + " sign shops");
            return;
        }
        logger.severe("Failed to load shops.yml; trying backup");
        if (backupFile.isFile() && loadFrom(backupFile)) {
            preserveCorrupt(file);
            readOnly = false;
            logger.warning("Recovered sign shops from " + backupFile.getName());
            return;
        }
        readOnly = true;
        logger.severe("shops.yml is unreadable and no usable backup exists; sign-shop edits are disabled");
    }

    /**
     * Loads one YAML file into a temporary map first. The current in-memory state is replaced only
     * after the whole file parses.
     */
    private boolean loadFrom(File source) {
        Map<UUID, ShopRecord> loadedById = new LinkedHashMap<>();
        Map<String, UUID> loadedBySign = new LinkedHashMap<>();
        Map<String, UUID> loadedByChest = new LinkedHashMap<>();
        try {
            if (source.length() == 0L) {
                throw new IOException("empty file");
            }
            YamlConfiguration yaml = ShopYamlFile.read(source);
            if (yaml.contains("shops") && !yaml.isConfigurationSection("shops")) {
                throw new IllegalArgumentException("shops must be a section");
            }
            ConfigurationSection shops = yaml.getConfigurationSection("shops");
            if (shops != null) {
                for (String key : shops.getKeys(false)) {
                    ConfigurationSection sec = shops.getConfigurationSection(key);
                    if (sec == null) {
                        continue;
                    }
                    ShopRecord record = fromSection(sec);
                    loadedById.put(record.shopId(), record);
                    loadedBySign.put(
                            key(record.worldName(), record.signX(), record.signY(), record.signZ()),
                            record.shopId());
                    loadedByChest.put(
                            key(record.worldName(), record.chestX(), record.chestY(), record.chestZ()),
                            record.shopId());
                }
            }
        } catch (Exception ex) {
            logger.log(Level.SEVERE, "Failed to parse " + source.getName() + ": " + ex.getMessage(), ex);
            return false;
        }
        byId.clear();
        byId.putAll(loadedById);
        bySignKey.clear();
        bySignKey.putAll(loadedBySign);
        byChestKey.clear();
        byChestKey.putAll(loadedByChest);
        return true;
    }

    /** Keeps the unreadable file for diagnosis before the next save replaces it. */
    private void preserveCorrupt(File source) {
        Path copy =
                source.toPath()
                        .resolveSibling(
                                source.getName() + ".corrupt-" + System.currentTimeMillis());
        try {
            Files.copy(source.toPath(), copy, StandardCopyOption.REPLACE_EXISTING);
            logger.warning("Saved unreadable shops.yml as " + copy.getFileName());
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Could not preserve unreadable shops.yml", ex);
        }
    }

    /** @return true when the file was replaced. */
    public synchronized boolean save() {
        if (readOnly) {
            logger.warning("shops.yml save skipped: store is read-only");
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (ShopRecord record : byId.values()) {
            String path = "shops." + record.shopId();
            yaml.set(path + ".ownerId", record.ownerId().toString());
            yaml.set(path + ".ownerName", record.ownerName());
            yaml.set(path + ".world", record.worldName());
            yaml.set(path + ".chestX", record.chestX());
            yaml.set(path + ".chestY", record.chestY());
            yaml.set(path + ".chestZ", record.chestZ());
            yaml.set(path + ".signX", record.signX());
            yaml.set(path + ".signY", record.signY());
            yaml.set(path + ".signZ", record.signZ());
            yaml.set(path + ".unitPriceMinor", record.unitPriceMinor());
            yaml.set(path + ".mode", record.mode().name());
            yaml.set(path + ".pricingMode", record.pricingMode().name());
            yaml.set(path + ".soldOutNotified", record.soldOutNotified());
            yaml.set(path + ".cachedStock", record.cachedStock());
            yaml.set(path + ".template", encodeItem(record.template()));
            record.displayEntityId()
                    .ifPresent(id -> yaml.set(path + ".displayEntityId", id.toString()));
            record.priceLabelEntityId()
                    .ifPresent(id -> yaml.set(path + ".priceLabelEntityId", id.toString()));
        }
        if (byId.isEmpty()) {
            // An empty store must still write a reloadable file ("shops: {}");
            // a zero-byte file would be rejected as corrupt on the next load.
            yaml.createSection("shops");
        }
        Path target = file.toPath();
        try {
            ShopYamlFile.write(file, backupFile, yaml);
            return true;
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Failed to save shops.yml", ex);
            try {
                Files.deleteIfExists(target.resolveSibling(file.getName() + ".tmp"));
            } catch (IOException ignored) {
                // best effort
            }
            return false;
        }
    }

    public synchronized Collection<ShopRecord> all() {
        return Collections.unmodifiableCollection(new ArrayList<>(byId.values()));
    }

    public synchronized Optional<ShopRecord> byId(UUID id) {
        return Optional.ofNullable(byId.get(id));
    }

    public synchronized Optional<ShopRecord> bySign(String world, int x, int y, int z) {
        UUID id = bySignKey.get(key(world, x, y, z));
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    public synchronized Optional<ShopRecord> byChest(String world, int x, int y, int z) {
        UUID id = byChestKey.get(key(world, x, y, z));
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    public synchronized Optional<ShopRecord> byChestBlock(Block block) {
        if (block == null) {
            return Optional.empty();
        }
        Optional<ShopRecord> direct =
                byChest(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        if (direct.isPresent()) {
            return direct;
        }
        Material type = block.getType();
        if (type != Material.CHEST && type != Material.TRAPPED_CHEST) {
            return Optional.empty();
        }
        BlockState state = block.getState();
        if (state instanceof Chest chest) {
            return byInventory(chest.getInventory());
        }
        return Optional.empty();
    }

    public synchronized Optional<ShopRecord> byBlock(Block block) {
        if (block == null) {
            return Optional.empty();
        }
        return byChestBlock(block)
                .or(
                        () ->
                                bySign(
                                        block.getWorld().getName(),
                                        block.getX(),
                                        block.getY(),
                                        block.getZ()));
    }

    public synchronized Optional<ShopRecord> byInventory(Inventory inventory) {
        if (inventory == null) {
            return Optional.empty();
        }
        if (inventory instanceof DoubleChestInventory dci) {
            Inventory left = dci.getLeftSide();
            if (left != null) {
                Optional<ShopRecord> found = byInventoryHolder(left.getHolder());
                if (found.isPresent()) {
                    return found;
                }
            }
            Inventory right = dci.getRightSide();
            if (right != null) {
                return byInventoryHolder(right.getHolder());
            }
            return Optional.empty();
        }
        return byInventoryHolder(inventory.getHolder());
    }

    public synchronized Optional<ShopRecord> byInventoryHolder(InventoryHolder holder) {
        if (holder instanceof DoubleChest dc) {
            Optional<ShopRecord> left = byInventoryHolder(dc.getLeftSide());
            if (left.isPresent()) {
                return left;
            }
            return byInventoryHolder(dc.getRightSide());
        }
        if (holder instanceof Container container) {
            Block block = container.getBlock();
            return byChest(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        }
        return Optional.empty();
    }

    /** @return true when the record was stored and persisted. */
    public synchronized boolean put(ShopRecord record) {
        Snapshot before = snapshot();
        ShopRecord previous = byId.get(record.shopId());
        if (previous != null) {
            bySignKey.remove(
                    key(previous.worldName(), previous.signX(), previous.signY(), previous.signZ()));
            byChestKey.remove(
                    key(previous.worldName(), previous.chestX(), previous.chestY(), previous.chestZ()));
        }
        index(record);
        if (!save()) {
            restore(before);
            return false;
        }
        return true;
    }

    /** @return true when the record existed, was removed, and the file was persisted. */
    public synchronized boolean remove(UUID shopId) {
        ShopRecord previous = byId.get(shopId);
        if (previous == null) {
            return false;
        }
        Snapshot before = snapshot();
        byId.remove(shopId);
        bySignKey.remove(key(previous.worldName(), previous.signX(), previous.signY(), previous.signZ()));
        byChestKey.remove(key(previous.worldName(), previous.chestX(), previous.chestY(), previous.chestZ()));
        if (!save()) {
            restore(before);
            return false;
        }
        return true;
    }

    public synchronized boolean updateCachedStock(UUID shopId, int stock, boolean persist) {
        ShopRecord current = byId.get(shopId);
        if (current == null) {
            return false;
        }
        int safe = Math.max(0, stock);
        if (current.cachedStock() == safe) {
            return true;
        }
        ShopRecord updated = current.withCachedStock(safe);
        byId.put(shopId, updated);
        if (!persist || readOnly) {
            return true;
        }
        return save();
    }

    public synchronized List<ShopRecord> byOwner(UUID ownerId) {
        List<ShopRecord> out = new ArrayList<>();
        for (ShopRecord record : byId.values()) {
            if (record.ownerId().equals(ownerId)) {
                out.add(record);
            }
        }
        return out;
    }

    private void clear() {
        byId.clear();
        bySignKey.clear();
        byChestKey.clear();
    }

    private Snapshot snapshot() {
        return new Snapshot(
                new LinkedHashMap<>(byId),
                new LinkedHashMap<>(bySignKey),
                new LinkedHashMap<>(byChestKey));
    }

    private void restore(Snapshot snapshot) {
        byId.clear();
        byId.putAll(snapshot.byId);
        bySignKey.clear();
        bySignKey.putAll(snapshot.bySignKey);
        byChestKey.clear();
        byChestKey.putAll(snapshot.byChestKey);
    }

    private record Snapshot(
            Map<UUID, ShopRecord> byId,
            Map<String, UUID> bySignKey,
            Map<String, UUID> byChestKey) {}

    synchronized void indexForTest(ShopRecord record) {
        index(record);
    }

    private void index(ShopRecord record) {
        byId.put(record.shopId(), record);
        bySignKey.put(
                key(record.worldName(), record.signX(), record.signY(), record.signZ()), record.shopId());
        byChestKey.put(
                key(record.worldName(), record.chestX(), record.chestY(), record.chestZ()),
                record.shopId());
    }

    private static String key(String world, int x, int y, int z) {
        return world + "|" + x + "|" + y + "|" + z;
    }

    private static ShopRecord fromSection(ConfigurationSection sec) {
        UUID shopId = UUID.fromString(sec.getName());
        UUID displayId = null;
        String displayRaw = sec.getString("displayEntityId");
        if (displayRaw != null && !displayRaw.isBlank()) {
            displayId = UUID.fromString(displayRaw);
        }
        UUID priceLabelId = null;
        String priceRaw = sec.getString("priceLabelEntityId");
        if (priceRaw != null && !priceRaw.isBlank()) {
            priceLabelId = UUID.fromString(priceRaw);
        }
        return new ShopRecord(
                shopId,
                UUID.fromString(sec.getString("ownerId")),
                sec.getString("ownerName", "?"),
                sec.getString("world"),
                sec.getInt("chestX"),
                sec.getInt("chestY"),
                sec.getInt("chestZ"),
                sec.getInt("signX"),
                sec.getInt("signY"),
                sec.getInt("signZ"),
                decodeItem(sec.getString("template")),
                sec.getLong("unitPriceMinor"),
                ShopMode.fromStored(sec.getString("mode")),
                PricingMode.fromStored(sec.getString("pricingMode")),
                displayId,
                priceLabelId,
                sec.getBoolean("soldOutNotified", false),
                Math.max(0, sec.getInt("cachedStock", 0)));
    }

    private static String encodeItem(ItemStack stack) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (BukkitObjectOutputStream oos = new BukkitObjectOutputStream(bos)) {
                oos.writeObject(stack);
            }
            return Base64.getEncoder().encodeToString(bos.toByteArray());
        } catch (IOException ex) {
            throw new IllegalStateException("encode item", ex);
        }
    }

    private static ItemStack decodeItem(String b64) {
        try {
            byte[] raw = Base64.getDecoder().decode(b64);
            try (BukkitObjectInputStream ois =
                    new BukkitObjectInputStream(new ByteArrayInputStream(raw))) {
                return (ItemStack) ois.readObject();
            }
        } catch (IOException | ClassNotFoundException ex) {
            throw new IllegalStateException("decode item", ex);
        }
    }
}
