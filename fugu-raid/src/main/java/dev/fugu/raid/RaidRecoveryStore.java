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
 *
 * <p>B-230 §3.3 load classification: {@link LoadStatus#EMPTY_NORMAL} (missing/blank/empty file),
 * {@link LoadStatus#OK}, {@link LoadStatus#PARTIAL_REJECTED} (valid entries kept; the original
 * file is copy-preserved to a {@code .corrupt-*} sibling first, and only then may a later save
 * replace it), {@link LoadStatus#ALL_REJECTED_DEGRADED} and {@link LoadStatus#UNREADABLE_DEGRADED}
 * (original file left untouched, {@link #isDegraded()} stays true so shutdown auto-save is
 * refused until an operator repairs the file).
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

        /** Copies a file (preserving the original in place); used for partial-load quarantine. */
        default void copy(Path source, Path target) throws IOException {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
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

    /** B-230 load outcome classification; see class javadoc. */
    public enum LoadStatus {
        EMPTY_NORMAL,
        OK,
        PARTIAL_REJECTED,
        ALL_REJECTED_DEGRADED,
        UNREADABLE_DEGRADED
    }

    /** Summary of the most recent {@link #load()} call. */
    public record LoadReport(
            LoadStatus status, int acceptedCount, int rejectedCount, Path quarantinedPathOrNull) {
        public LoadReport {
            Objects.requireNonNull(status, "status");
        }

        public boolean degraded() {
            return status == LoadStatus.ALL_REJECTED_DEGRADED
                    || status == LoadStatus.UNREADABLE_DEGRADED
                    || (status == LoadStatus.PARTIAL_REJECTED && quarantinedPathOrNull == null);
        }
    }

    private final Path storeFile;
    private final Logger logger;
    private final FileOps fileOps;
    private volatile boolean readOnlyDegraded;
    private volatile Path lastQuarantinedPath;
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;
    private volatile LoadReport lastLoadReport =
            new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);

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

    /** Classification of the most recent load; {@code EMPTY_NORMAL} before any load. */
    public synchronized LoadReport lastLoadReport() {
        return lastLoadReport;
    }

    public synchronized Map<UUID, StoredRecoveryEntry> load() {
        if (!fileOps.exists(storeFile)) {
            readOnlyDegraded = false;
            loadedSuccessfully = true;
            loadGeneration++;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return new LinkedHashMap<>();
        }
        String content;
        try {
            content = fileOps.readString(storeFile);
        } catch (Exception ex) {
            unreadableDegraded(ex, "read failure");
            return new LinkedHashMap<>();
        }
        if (content != null && content.isEmpty()) {
            // Zero-length file = truncated write (crash mid-save): corrupt, moved aside to
            // quarantine (B-243a semantics kept). Whitespace-only content below stays main's
            // EMPTY_NORMAL classification.
            quarantineZeroLengthStore();
            return new LinkedHashMap<>();
        }
        if (content == null || content.isBlank()) {
            readOnlyDegraded = false;
            loadedSuccessfully = true;
            loadGeneration++;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return new LinkedHashMap<>();
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(content);
            if (yaml.contains("version") && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
                throw new CorruptStoreException("Unsupported pending-recoveries.yml version");
            }
        } catch (Exception ex) {
            unreadableDegraded(ex, "parse failure");
            return new LinkedHashMap<>();
        }
        if (!yaml.contains("players")) {
            readOnlyDegraded = false;
            loadedSuccessfully = true;
            loadGeneration++;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return new LinkedHashMap<>();
        }
        if (!yaml.isConfigurationSection("players")) {
            unreadableDegraded(
                    new CorruptStoreException("Invalid 'players' section"), "invalid root schema");
            return new LinkedHashMap<>();
        }
        ConfigurationSection playersSec = yaml.getConfigurationSection("players");
        if (playersSec == null) {
            unreadableDegraded(
                    new CorruptStoreException("Missing 'players' section"), "invalid root schema");
            return new LinkedHashMap<>();
        }
        if (playersSec.getKeys(false).isEmpty()) {
            readOnlyDegraded = false;
            loadedSuccessfully = true;
            loadGeneration++;
            lastLoadReport = new LoadReport(LoadStatus.EMPTY_NORMAL, 0, 0, null);
            return new LinkedHashMap<>();
        }

        Map<UUID, StoredRecoveryEntry> loaded = new LinkedHashMap<>();
        int rejected = 0;
        for (String key : playersSec.getKeys(false)) {
            UUID uuid;
            try {
                uuid = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                rejected++;
                logger.warning(
                        "Skipping pending-recovery entry with invalid UUID key: " + key);
                continue;
            }
            if (!playersSec.isConfigurationSection(key)) {
                rejected++;
                logger.warning("Skipping non-section pending-recovery entry: " + key);
                continue;
            }
            ConfigurationSection entrySec = playersSec.getConfigurationSection(key);
            if (entrySec == null) {
                rejected++;
                logger.warning("Skipping missing pending-recovery section: " + key);
                continue;
            }
            if ((entrySec.contains("worldName") && !entrySec.isString("worldName"))
                    || (entrySec.contains("settledRunId") && !entrySec.isString("settledRunId"))
                    || !isNumericField(entrySec, "x")
                    || !isNumericField(entrySec, "y")
                    || !isNumericField(entrySec, "z")
                    || !isNumericField(entrySec, "yaw")
                    || !isNumericField(entrySec, "pitch")) {
                rejected++;
                logger.warning("Skipping malformed pending-recovery entry: " + key);
                continue;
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
                    rejected++;
                    logger.warning(
                            "Skipping pending-recovery entry with non-section items: " + uuid);
                    continue;
                }
                ConfigurationSection itemsSec = entrySec.getConfigurationSection("items");
                if (itemsSec != null) {
                    for (String itemKey : itemsSec.getKeys(false)) {
                        StoredPendingItem parsed =
                                parsePendingItem(itemsSec, itemKey, uuid);
                        if (parsed == null) {
                            rejected++;
                        } else {
                            items.add(parsed);
                        }
                    }
                }
            }
            loaded.put(
                    uuid,
                    new StoredRecoveryEntry(
                            uuid, worldName, x, y, z, yaw, pitch, settledRunId, items));
        }

        if (rejected == 0) {
            readOnlyDegraded = false;
            loadedSuccessfully = true;
            loadGeneration++;
            lastLoadReport = new LoadReport(LoadStatus.OK, loaded.size(), 0, null);
            return loaded;
        }
        if (loaded.isEmpty()) {
            readOnlyDegraded = true;
            loadedSuccessfully = false;
            loadGeneration = 0;
            lastLoadReport =
                    new LoadReport(LoadStatus.ALL_REJECTED_DEGRADED, 0, rejected, null);
            logger.log(
                    Level.SEVERE,
                    "All "
                            + rejected
                            + " pending-recoveries.yml entries were rejected; leaving the original"
                            + " file untouched and entering readOnlyDegraded mode at "
                            + storeFile);
            return loaded;
        }
        // Partial rejection: preserve the original bytes first (copy, original stays in place).
        // Only a successful preservation allows a later save to replace the file with the
        // accepted subset; on failure we still return the accepted rows in memory but refuse saves.
        Path quarantine = nextQuarantinePath();
        try {
            fileOps.copy(storeFile, quarantine);
            lastQuarantinedPath = quarantine;
            readOnlyDegraded = false;
            // Quarantine occurred, so this is not a clean successful load (generation resets).
            loadedSuccessfully = false;
            loadGeneration = 0;
            lastLoadReport =
                    new LoadReport(LoadStatus.PARTIAL_REJECTED, loaded.size(), rejected, quarantine);
            logger.log(
                    Level.WARNING,
                    "Rejected "
                            + rejected
                            + " invalid pending-recoveries.yml row(s); kept "
                            + loaded.size()
                            + " valid entries. Original preserved at "
                            + quarantine);
        } catch (Exception quarantineEx) {
            readOnlyDegraded = true;
            loadedSuccessfully = false;
            loadGeneration = 0;
            lastLoadReport =
                    new LoadReport(LoadStatus.PARTIAL_REJECTED, loaded.size(), rejected, null);
            logger.log(
                    Level.SEVERE,
                    "Rejected "
                            + rejected
                            + " pending-recoveries.yml row(s) but failed to preserve the original at "
                            + quarantine
                            + "; entering readOnlyDegraded mode (refusing saves/deletes)",
                    quarantineEx);
        }
        return loaded;
    }

    private StoredPendingItem parsePendingItem(
            ConfigurationSection itemsSec, String itemKey, UUID owner) {
        if (!itemsSec.isConfigurationSection(itemKey)) {
            logger.warning(
                    "Skipping non-section pending item " + itemKey + " for " + owner);
            return null;
        }
        ConfigurationSection itemSec = itemsSec.getConfigurationSection(itemKey);
        if (itemSec == null
                || !itemSec.isString("idempotencyKey")
                || !itemSec.isString("itemB64")
                || !itemSec.isInt("count")
                || (itemSec.contains("remSeq") && !itemSec.isInt("remSeq"))
                || (itemSec.contains("outcomeUnknown") && !itemSec.isBoolean("outcomeUnknown"))
                || (itemSec.contains("overworld") && !itemSec.isBoolean("overworld"))) {
            logger.warning(
                    "Skipping malformed pending item " + itemKey + " for " + owner);
            return null;
        }
        String idempotencyKey = itemSec.getString("idempotencyKey", "");
        String itemB64 = itemSec.getString("itemB64", "");
        int count = itemSec.getInt("count", 0);
        boolean outcomeUnknown = itemSec.getBoolean("outcomeUnknown", false);
        boolean overworld = itemSec.getBoolean("overworld", false);
        int remSeq = itemSec.getInt("remSeq", 0);
        if (idempotencyKey.isBlank() || itemB64.isBlank() || count < 1 || remSeq < 0) {
            logger.warning(
                    "Skipping pending item with invalid values " + itemKey + " for " + owner);
            return null;
        }
        return new StoredPendingItem(
                idempotencyKey, itemB64, count, outcomeUnknown, overworld, remSeq);
    }

    private static boolean isNumericField(ConfigurationSection section, String field) {
        return !section.contains(field)
                || section.isDouble(field)
                || section.isInt(field)
                || section.isLong(field);
    }

    /**
     * Zero-length store file (truncated write): moved aside to quarantine and failed closed.
     * Unlike {@link #unreadableDegraded} (main's leave-untouched classification), a 0-byte
     * file carries no recoverable bytes, so moving it aside mirrors the B-243a corrupt path.
     */
    private void quarantineZeroLengthStore() {
        loadedSuccessfully = false;
        loadGeneration = 0;
        readOnlyDegraded = true;
        Path quarantine = nextQuarantinePath();
        try {
            fileOps.moveAtomicOrReplace(storeFile, quarantine);
            lastQuarantinedPath = quarantine;
            lastLoadReport = new LoadReport(LoadStatus.UNREADABLE_DEGRADED, 0, 0, quarantine);
            logger.log(
                    Level.SEVERE,
                    "Zero-length pending-recoveries.yml quarantined from "
                            + storeFile
                            + " to "
                            + quarantine);
        } catch (Exception quarantineEx) {
            lastLoadReport = new LoadReport(LoadStatus.UNREADABLE_DEGRADED, 0, 0, null);
            logger.log(
                    Level.SEVERE,
                    "Failed to quarantine zero-length pending-recoveries.yml at "
                            + storeFile
                            + "; entering readOnlyDegraded mode (refusing saves/deletes)",
                    quarantineEx);
        }
    }

    private void unreadableDegraded(Exception cause, String phase) {
        readOnlyDegraded = true;
        loadedSuccessfully = false;
        loadGeneration = 0;
        lastLoadReport = new LoadReport(LoadStatus.UNREADABLE_DEGRADED, 0, 0, null);
        logger.log(
                Level.SEVERE,
                "pending-recoveries.yml unreadable ("
                        + phase
                        + ") at "
                        + storeFile
                        + "; leaving the original file untouched and entering readOnlyDegraded"
                        + " mode (refusing saves/deletes, including shutdown auto-save)",
                cause);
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
