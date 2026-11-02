package dev.fugu.bags;

import java.io.File;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** YAML-backed bag contents. Instance UUID is the source of truth. */
public final class BagStore {
    private final JavaPlugin plugin;
    private final File storeFile;
    private final ConcurrentHashMap<UUID, BagInstance> bags = new ConcurrentHashMap<>();

    public BagStore(JavaPlugin plugin) {
        this.plugin = plugin;
        this.storeFile = new File(plugin.getDataFolder(), "bags.yml");
        load();
    }

    public BagInstance create(BagRarity rarity) {
        UUID id = UUID.randomUUID();
        BagInstance instance = new BagInstance(id, rarity);
        bags.put(id, instance);
        saveAsync();
        return instance;
    }

    public BagInstance get(UUID id) {
        return id == null ? null : bags.get(id);
    }

    public void remove(UUID id) {
        if (id != null) {
            bags.remove(id);
        }
    }

    public BagInstance getOrMissing(UUID id, BagRarity fallback) {
        if (id == null) {
            return null;
        }
        return bags.computeIfAbsent(id, key -> new BagInstance(key, fallback == null ? BagRarity.COMMON : fallback));
    }

    public void saveAsync() {
        if (!plugin.isEnabled()) {
            saveSync();
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, this::saveSync);
    }

    public synchronized void saveSync() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (BagInstance bag : bags.values()) {
            String base = "bags." + bag.id();
            yaml.set(base + ".rarity", bag.rarity().name());
            yaml.set(base + ".generation", bag.generation());
            yaml.set(base + ".revision", bag.revision());
            yaml.set(base + ".lock", bag.lock().name());
            yaml.set(base + ".lock-reason", bag.lockReason());
            for (int i = 0; i < bag.slotCount(); i++) {
                BagSlot slot = bag.slot(i);
                if (slot == null || slot.isEmpty()) {
                    continue;
                }
                String row = base + ".slots." + i;
                yaml.set(row + ".count", slot.count());
                yaml.set(row + ".item-bytes", encode(slot.prototype()));
            }
        }
        try {
            if (!plugin.getDataFolder().exists()) {
                plugin.getDataFolder().mkdirs();
            }
            saveAtomically(yaml, storeFile.toPath());
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to save bags.yml", ex);
        }
    }

    private static void saveAtomically(YamlConfiguration yaml, Path target) throws Exception {
        Path dir = target.toAbsolutePath().getParent();
        if (dir == null) {
            throw new IllegalStateException("bags.yml has no parent directory");
        }
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, "bags.yml.", ".tmp");
        try {
            yaml.save(tmp.toFile());
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private void load() {
        if (!storeFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storeFile);
        ConfigurationSection root = yaml.getConfigurationSection("bags");
        if (root == null) {
            return;
        }
        for (String idStr : root.getKeys(false)) {
            try {
                UUID id = UUID.fromString(idStr);
                ConfigurationSection sec = root.getConfigurationSection(idStr);
                if (sec == null) {
                    continue;
                }
                BagRarity rarity = BagRarity.parse(sec.getString("rarity")).orElse(BagRarity.COMMON);
                int generation = sec.getInt("generation", 0);
                long revision = sec.getLong("revision", 0L);
                BagInstance instance = new BagInstance(id, rarity, generation, revision);
                String lockName = sec.getString("lock", "NONE");
                if ("ESCROW".equals(lockName)) {
                    instance.lockEscrow();
                }
                ConfigurationSection slots = sec.getConfigurationSection("slots");
                if (slots != null) {
                    for (String key : slots.getKeys(false)) {
                        int index = Integer.parseInt(key);
                        ConfigurationSection row = slots.getConfigurationSection(key);
                        if (row == null) {
                            continue;
                        }
                        long count = row.getLong("count");
                        ItemStack proto = decode(row.getString("item-bytes"));
                        instance.setSlot(index, proto, count);
                    }
                }
                bags.put(id, instance);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Skipping corrupt bag " + idStr, ex);
            }
        }
    }

    private static String encode(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return "";
        }
        return Base64.getEncoder().encodeToString(stack.serializeAsBytes());
    }

    private static ItemStack decode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(raw));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    Map<UUID, BagInstance> snapshot() {
        return Map.copyOf(bags);
    }
}
