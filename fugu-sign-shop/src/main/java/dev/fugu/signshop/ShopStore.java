package dev.fugu.signshop;

import java.io.File;
import java.io.IOException;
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
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/** YAML shop registry under plugin data folder. */
public final class ShopStore {
    private final File file;
    private final Logger logger;
    private final Map<UUID, ShopRecord> byId = new LinkedHashMap<>();
    private final Map<String, UUID> bySignKey = new LinkedHashMap<>();
    private final Map<String, UUID> byChestKey = new LinkedHashMap<>();

    public ShopStore(File file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public synchronized void load() {
        byId.clear();
        bySignKey.clear();
        byChestKey.clear();
        if (!file.isFile()) {
            return;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            ConfigurationSection shops = yaml.getConfigurationSection("shops");
            if (shops == null) {
                return;
            }
            for (String key : shops.getKeys(false)) {
                ConfigurationSection sec = shops.getConfigurationSection(key);
                if (sec == null) {
                    continue;
                }
                ShopRecord record = fromSection(sec);
                index(record);
            }
            logger.info("Loaded " + byId.size() + " sign shops");
        } catch (Exception ex) {
            logger.log(Level.SEVERE, "Failed to load shops.yml", ex);
        }
    }

    public synchronized void save() {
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
            yaml.set(path + ".template", encodeItem(record.template()));
            record.displayEntityId()
                    .ifPresent(id -> yaml.set(path + ".displayEntityId", id.toString()));
            record.priceLabelEntityId()
                    .ifPresent(id -> yaml.set(path + ".priceLabelEntityId", id.toString()));
        }
        try {
            File parent = file.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Failed to save shops.yml", ex);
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

    public synchronized void put(ShopRecord record) {
        ShopRecord previous = byId.put(record.shopId(), record);
        if (previous != null) {
            bySignKey.remove(key(previous.worldName(), previous.signX(), previous.signY(), previous.signZ()));
            byChestKey.remove(key(previous.worldName(), previous.chestX(), previous.chestY(), previous.chestZ()));
        }
        index(record);
        save();
    }

    public synchronized boolean remove(UUID shopId) {
        ShopRecord previous = byId.remove(shopId);
        if (previous == null) {
            return false;
        }
        bySignKey.remove(key(previous.worldName(), previous.signX(), previous.signY(), previous.signZ()));
        byChestKey.remove(key(previous.worldName(), previous.chestX(), previous.chestY(), previous.chestZ()));
        save();
        return true;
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

    private void index(ShopRecord record) {
        byId.put(record.shopId(), record);
        bySignKey.put(key(record.worldName(), record.signX(), record.signY(), record.signZ()), record.shopId());
        byChestKey.put(
                key(record.worldName(), record.chestX(), record.chestY(), record.chestZ()), record.shopId());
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
                priceLabelId);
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
