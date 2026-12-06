package dev.fugu.playerux;

import java.io.File;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/** Atomic YAML store ({@code deathkeep-upgrades.yml}) for DeathKeep player upgrades. */
public final class DeathKeepUpgradeStore {
    @FunctionalInterface
    interface SyncPersistence {
        boolean write(YamlConfiguration yaml, File target) throws Exception;
    }

    private final File storeFile;
    private final Logger logger;
    private final DeathKeepUpgradeConfig config;
    private final SyncPersistence persistence;
    private final ConcurrentHashMap<UUID, DeathKeepUpgradeProfile> profiles = new ConcurrentHashMap<>();

    public DeathKeepUpgradeStore(JavaPlugin plugin, DeathKeepUpgradeConfig config) {
        this(
                new File(plugin.getDataFolder(), "deathkeep-upgrades.yml"),
                plugin.getLogger(),
                config,
                DeathKeepUpgradeStore::writeAtomicWithBackup);
    }

    DeathKeepUpgradeStore(File storeFile, Logger logger, DeathKeepUpgradeConfig config) {
        this(storeFile, logger, config, DeathKeepUpgradeStore::writeAtomicWithBackup);
    }

    DeathKeepUpgradeStore(
            File storeFile,
            Logger logger,
            DeathKeepUpgradeConfig config,
            SyncPersistence persistence) {
        this.storeFile = storeFile;
        this.logger = logger;
        this.config = config == null ? DeathKeepUpgradeConfig.defaults() : config;
        this.persistence = persistence == null ? DeathKeepUpgradeStore::writeAtomicWithBackup : persistence;
        load();
    }

    public DeathKeepUpgradeConfig config() {
        return config;
    }

    public DeathKeepUpgradeProfile get(UUID playerId) {
        if (playerId == null) {
            return DeathKeepUpgradeProfile.EMPTY;
        }
        return profiles.getOrDefault(playerId, DeathKeepUpgradeProfile.EMPTY);
    }

    public synchronized boolean setLevel(UUID playerId, DeathKeepUpgradeType type, int level) {
        if (playerId == null || type == null) {
            return false;
        }
        int clamped = config.clampLevel(type, level);
        DeathKeepUpgradeProfile prev = profiles.get(playerId);
        DeathKeepUpgradeProfile base = prev == null ? DeathKeepUpgradeProfile.EMPTY : prev;
        DeathKeepUpgradeProfile next = base.withLevel(type, clamped);
        if (next.isEmpty()) {
            profiles.remove(playerId);
        } else {
            profiles.put(playerId, next);
        }
        if (!saveSync()) {
            if (prev == null) {
                profiles.remove(playerId);
            } else {
                profiles.put(playerId, prev);
            }
            return false;
        }
        return true;
    }

    public synchronized boolean incrementLevel(UUID playerId, DeathKeepUpgradeType type) {
        if (playerId == null || type == null) {
            return false;
        }
        int current = get(playerId).level(type);
        if (current >= config.maxLevel(type)) {
            return false;
        }
        return setLevel(playerId, type, current + 1);
    }

    public synchronized boolean saveSync() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (var entry : profiles.entrySet()) {
            DeathKeepUpgradeProfile p = entry.getValue();
            if (p == null || p.isEmpty()) {
                continue;
            }
            String base = "players." + entry.getKey();
            yaml.set(base + ".discount", config.clampLevel(DeathKeepUpgradeType.DISCOUNT, p.discountLevel()));
            yaml.set(base + ".ttl", config.clampLevel(DeathKeepUpgradeType.TTL, p.ttlLevel()));
            yaml.set(base + ".free-slots", config.clampLevel(DeathKeepUpgradeType.FREE_SLOTS, p.freeSlotsLevel()));
        }
        try {
            return persistence.write(yaml, storeFile);
        } catch (Exception ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "Failed to save deathkeep-upgrades.yml", ex);
            }
            return false;
        }
    }

    static boolean writeAtomicWithBackup(YamlConfiguration yaml, File target) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, target.getName() + ".tmp");
        File bak = new File(parent, target.getName() + ".bak");
        yaml.save(tmp);
        if (target.exists()) {
            Files.copy(target.toPath(), bak.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    private void load() {
        File source = storeFile;
        if (!source.exists()) {
            File bak = new File(storeFile.getParentFile(), storeFile.getName() + ".bak");
            if (!bak.exists()) {
                return;
            }
            source = bak;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(source);
        ConfigurationSection root = yaml.getConfigurationSection("players");
        if (root == null) {
            return;
        }
        for (String idStr : root.getKeys(false)) {
            try {
                UUID playerId = UUID.fromString(idStr);
                ConfigurationSection sec = root.getConfigurationSection(idStr);
                if (sec == null) {
                    continue;
                }
                int discount = config.clampLevel(DeathKeepUpgradeType.DISCOUNT, sec.getInt("discount", 0));
                int ttl = config.clampLevel(DeathKeepUpgradeType.TTL, sec.getInt("ttl", 0));
                int freeSlotsRaw = sec.contains("free-slots") ? sec.getInt("free-slots", 0) : sec.getInt("free_slots", 0);
                int freeSlots = config.clampLevel(DeathKeepUpgradeType.FREE_SLOTS, freeSlotsRaw);
                DeathKeepUpgradeProfile profile = new DeathKeepUpgradeProfile(discount, ttl, freeSlots);
                if (!profile.isEmpty()) {
                    profiles.put(playerId, profile);
                }
            } catch (RuntimeException ex) {
                if (logger != null) {
                    logger.log(Level.WARNING, "Skipping corrupt deathkeep-upgrades entry " + idStr, ex);
                }
            }
        }
    }
}
