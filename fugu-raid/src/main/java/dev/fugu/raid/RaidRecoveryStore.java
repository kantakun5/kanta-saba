package dev.fugu.raid;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Crash-safe atomic YAML persistence for raid pending recoveries
 * ({@code plugins/FuguRaid/pending-recoveries.yml}). ItemStack-free for pure unit testing.
 */
public final class RaidRecoveryStore {
    public record StoredPendingItem(
            String idempotencyKey,
            String itemB64,
            int count,
            boolean outcomeUnknown,
            boolean overworld,
            int remSeq) {
        public StoredPendingItem {
            if (idempotencyKey == null || idempotencyKey.isBlank()) {
                throw new IllegalArgumentException("idempotencyKey must not be blank");
            }
            if (itemB64 == null || itemB64.isBlank()) {
                throw new IllegalArgumentException("itemB64 must not be blank");
            }
            if (count < 1) {
                throw new IllegalArgumentException("count must be >= 1");
            }
            if (remSeq < 0) {
                throw new IllegalArgumentException("remSeq must be >= 0");
            }
        }
    }

    public record StoredRecoveryEntry(
            UUID playerId,
            String worldName,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String settledRunId,
            List<StoredPendingItem> items) {
        public StoredRecoveryEntry {
            Objects.requireNonNull(playerId, "playerId");
            worldName = worldName == null ? "" : worldName;
            settledRunId = settledRunId == null ? "recovery" : settledRunId;
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    interface FileOps {
        void write(Path path, String content) throws IOException;

        void moveAtomicOrReplace(Path source, Path target) throws IOException;

        boolean deleteIfExists(Path path) throws IOException;

        boolean exists(Path path);

        String readString(Path path) throws IOException;

        void createDirectories(Path dir) throws IOException;
    }

    private static final FileOps DEFAULT_FILE_OPS =
            new FileOps() {
                @Override
                public void write(Path path, String content) throws IOException {
                    Files.writeString(path, content, StandardCharsets.UTF_8);
                }

                @Override
                public void moveAtomicOrReplace(Path source, Path target) throws IOException {
                    try {
                        Files.move(
                                source,
                                target,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException ex) {
                        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }

                @Override
                public boolean deleteIfExists(Path path) throws IOException {
                    return Files.deleteIfExists(path);
                }

                @Override
                public boolean exists(Path path) {
                    return Files.exists(path);
                }

                @Override
                public String readString(Path path) throws IOException {
                    return Files.readString(path, StandardCharsets.UTF_8);
                }

                @Override
                public void createDirectories(Path dir) throws IOException {
                    Files.createDirectories(dir);
                }
            };

    private static final class CorruptStoreException extends Exception {
        CorruptStoreException(String message) {
            super(message);
        }

        CorruptStoreException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final Path storeFile;
    private final Logger logger;
    private final FileOps fileOps;
    private volatile boolean readOnlyDegraded;
    private volatile Path lastQuarantinedPath;
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;

    public RaidRecoveryStore(Path storeFile) {
        this(storeFile, Logger.getLogger(RaidRecoveryStore.class.getName()), DEFAULT_FILE_OPS);
    }

    public RaidRecoveryStore(Path storeFile, Logger logger) {
        this(storeFile, logger, DEFAULT_FILE_OPS);
    }

    RaidRecoveryStore(Path storeFile, Logger logger, FileOps fileOps) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.fileOps = Objects.requireNonNull(fileOps, "fileOps");
    }

    public Path storeFile() {
        return storeFile;
    }

    public synchronized boolean isDegraded() {
        return readOnlyDegraded;
    }

    public synchronized Path lastQuarantinedPath() {
        return lastQuarantinedPath;
    }

    /** True only when the most recent {@link #load()} completed without quarantine/degradation. */
    public synchronized boolean loadedSuccessfully() {
        return loadedSuccessfully;
    }

    /** Monotonically increasing generation, incremented only on a successful {@link #load()}. */
    public synchronized long loadGeneration() {
        return loadGeneration;
    }

    public synchronized Map<UUID, StoredRecoveryEntry> load() {
        if (!fileOps.exists(storeFile)) {
            readOnlyDegraded = false;
            loadedSuccessfully = true;
            loadGeneration++;
            return new LinkedHashMap<>();
        }
        try {
            String content = fileOps.readString(storeFile);
            if (content == null || content.isBlank()) {
                throw new CorruptStoreException(
                        "Empty or whitespace-only pending-recoveries.yml is corrupt (truncated)");
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(content);
            if (yaml.contains("version") && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
                throw new CorruptStoreException("Unsupported pending-recoveries.yml version");
            }
            if (!yaml.isConfigurationSection("players")) {
                throw new CorruptStoreException("Missing or invalid 'players' section");
            }
            ConfigurationSection playersSec = yaml.getConfigurationSection("players");
            if (playersSec == null) {
                throw new CorruptStoreException("Missing 'players' section");
            }
            Map<UUID, StoredRecoveryEntry> loaded = new LinkedHashMap<>();
            for (String key : playersSec.getKeys(false)) {
                UUID uuid;
                try {
                    uuid = UUID.fromString(key);
                } catch (IllegalArgumentException ex) {
                    throw new CorruptStoreException("Invalid UUID key: " + key, ex);
                }
                if (!playersSec.isConfigurationSection(key)) {
                    throw new CorruptStoreException("Player entry is not a section: " + key);
                }
                ConfigurationSection entrySec = playersSec.getConfigurationSection(key);
                if (entrySec == null) {
                    throw new CorruptStoreException("Missing player section: " + key);
                }
                String worldName = entrySec.getString("worldName", "");
                double x = entrySec.getDouble("x", 0.0);
                double y = entrySec.getDouble("y", 64.0);
                double z = entrySec.getDouble("z", 0.0);
                float yaw = (float) entrySec.getDouble("yaw", 0.0);
                float pitch = (float) entrySec.getDouble("pitch", 0.0);
                String settledRunId = entrySec.getString("settledRunId", "recovery");

                List<StoredPendingItem> items = new ArrayList<>();
                if (entrySec.contains("items")) {
                    if (!entrySec.isConfigurationSection("items")) {
                        throw new CorruptStoreException(
                                "Player items entry is not a section for " + uuid);
                    }
                    ConfigurationSection itemsSec = entrySec.getConfigurationSection("items");
                    if (itemsSec != null) {
                        for (String itemKey : itemsSec.getKeys(false)) {
                            if (!itemsSec.isConfigurationSection(itemKey)) {
                                throw new CorruptStoreException(
                                        "Pending item is not a section: "
                                                + itemKey
                                                + " for "
                                                + uuid);
                            }
                            ConfigurationSection itemSec =
                                    itemsSec.getConfigurationSection(itemKey);
                            if (itemSec == null
                                    || !itemSec.isString("idempotencyKey")
                                    || !itemSec.isString("itemB64")
                                    || !itemSec.isInt("count")
                                    || (itemSec.contains("remSeq") && !itemSec.isInt("remSeq"))) {
                                throw new CorruptStoreException(
                                        "Malformed pending item schema: "
                                                + itemKey
                                                + " for "
                                                + uuid);
                            }
                            String idempotencyKey = itemSec.getString("idempotencyKey", "");
                            String itemB64 = itemSec.getString("itemB64", "");
                            int count = itemSec.getInt("count", 0);
                            boolean outcomeUnknown = itemSec.getBoolean("outcomeUnknown", false);
                            boolean overworld = itemSec.getBoolean("overworld", false);
                            int remSeq = itemSec.getInt("remSeq", 0);
                            if (idempotencyKey.isBlank()
                                    || itemB64.isBlank()
                                    || count < 1
                                    || remSeq < 0) {
                                throw new CorruptStoreException(
                                        "Invalid pending item values: "
                                                + itemKey
                                                + " for "
                                                + uuid);
                            }
                            items.add(
                                    new StoredPendingItem(
                                            idempotencyKey,
                                            itemB64,
                                            count,
                                            outcomeUnknown,
                                            overworld,
                                            remSeq));
                        }
                    }
                }
                loaded.put(
                        uuid,
                        new StoredRecoveryEntry(
                                uuid,
                                worldName,
                                x,
                                y,
                                z,
                                yaw,
                                pitch,
                                settledRunId,
                                items));
            }
            readOnlyDegraded = false;
            loadedSuccessfully = true;
            loadGeneration++;
            return loaded;
        } catch (Exception ex) {
            loadedSuccessfully = false;
            loadGeneration = 0;
            quarantineCorruptStore(ex);
            return new LinkedHashMap<>();
        }
    }

    private void quarantineCorruptStore(Exception cause) {
        Path quarantine = nextQuarantinePath();
        try {
            fileOps.moveAtomicOrReplace(storeFile, quarantine);
            lastQuarantinedPath = quarantine;
            logger.log(
                    Level.SEVERE,
                    "Corrupt or unreadable pending-recoveries.yml quarantined from "
                            + storeFile
                            + " to "
                            + quarantine,
                    cause);
        } catch (Exception quarantineEx) {
            readOnlyDegraded = true;
            logger.log(
                    Level.SEVERE,
                    "Failed to load AND failed to quarantine pending-recoveries.yml at "
                            + storeFile
                            + "; entering readOnlyDegraded mode (refusing saves/deletes)",
                    quarantineEx);
            logger.log(Level.SEVERE, "Original pending-recoveries.yml load failure:", cause);
        }
    }

    private Path nextQuarantinePath() {
        String baseName = storeFile.getFileName().toString() + ".corrupt-" + System.currentTimeMillis();
        Path candidate = storeFile.resolveSibling(baseName);
        int seq = 1;
        while (fileOps.exists(candidate)) {
            candidate = storeFile.resolveSibling(baseName + "-" + seq++);
        }
        return candidate;
    }

    public synchronized boolean save(Map<UUID, StoredRecoveryEntry> entries) {
        if (readOnlyDegraded) {
            logger.severe(
                    "Refusing to overwrite or delete pending-recoveries.yml while in readOnlyDegraded mode: "
                            + storeFile);
            return false;
        }
        Path tmpFile = storeFile.resolveSibling(storeFile.getFileName().toString() + ".tmp");
        try {
            if (entries == null || entries.isEmpty()) {
                fileOps.deleteIfExists(tmpFile);
                fileOps.deleteIfExists(storeFile);
                return true;
            }
            Path parent = storeFile.getParent();
            if (parent != null) {
                fileOps.createDirectories(parent);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("version", 1);
            for (Map.Entry<UUID, StoredRecoveryEntry> entry : entries.entrySet()) {
                UUID uuid = entry.getKey();
                StoredRecoveryEntry value = entry.getValue();
                if (uuid == null || value == null) {
                    continue;
                }
                String base = "players." + uuid;
                yaml.set(base + ".worldName", value.worldName());
                yaml.set(base + ".x", value.x());
                yaml.set(base + ".y", value.y());
                yaml.set(base + ".z", value.z());
                yaml.set(base + ".yaw", value.yaw());
                yaml.set(base + ".pitch", value.pitch());
                yaml.set(base + ".settledRunId", value.settledRunId());
                List<StoredPendingItem> items = value.items();
                for (int i = 0; i < items.size(); i++) {
                    StoredPendingItem item = items.get(i);
                    String itemBase = base + ".items." + i;
                    yaml.set(itemBase + ".idempotencyKey", item.idempotencyKey());
                    yaml.set(itemBase + ".itemB64", item.itemB64());
                    yaml.set(itemBase + ".count", item.count());
                    yaml.set(itemBase + ".outcomeUnknown", item.outcomeUnknown());
                    yaml.set(itemBase + ".overworld", item.overworld());
                    yaml.set(itemBase + ".remSeq", item.remSeq());
                }
            }
            fileOps.write(tmpFile, yaml.saveToString());
            fileOps.moveAtomicOrReplace(tmpFile, storeFile);
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "Failed to save pending-recoveries.yml to " + storeFile, ex);
            return false;
        }
    }
}
