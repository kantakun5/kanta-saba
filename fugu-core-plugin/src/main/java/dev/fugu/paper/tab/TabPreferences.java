package dev.fugu.paper.tab;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Core-owned TAB privacy store (B-134 L-2 / §7.2). Cash is public by default and only an explicit
 * opt-out hides it, on the server side.
 *
 * <p>Safety rules:
 *
 * <ul>
 *   <li>A missing file is the public default; an unreadable or corrupt file makes every value
 *       HIDDEN until an admin repairs it. A broken store never publishes more.
 *   <li>A stored value that is not a boolean is treated as an opt-out for that player.
 *   <li>Saving is tmp + atomic move, so a crash cannot leave a half-written privacy file.
 * </ul>
 *
 * <p>This class holds no tab values, only the visibility flags. It is safe to read from an async
 * placeholder thread.
 */
public final class TabPreferences {
    public static final String FILE_NAME = "tab-preferences.yml";
    private static final String CASH_KEY = "cash-visible";

    private final Path file;
    private final Logger logger;
    private final Map<UUID, Boolean> cashVisible = new ConcurrentHashMap<>();
    private volatile boolean degraded;

    public TabPreferences(Path dataFolder, Logger logger) {
        this.file = Objects.requireNonNull(dataFolder, "dataFolder").resolve(FILE_NAME);
        this.logger = Objects.requireNonNull(logger, "logger");
        reload();
    }

    /** Re-reads the file. A corrupt file degrades to "everything hidden". */
    public synchronized void reload() {
        cashVisible.clear();
        degraded = false;
        if (!Files.exists(file)) {
            return;
        }
        YamlConfiguration yaml;
        try {
            yaml = YamlConfiguration.loadConfiguration(file.toFile());
        } catch (RuntimeException ex) {
            degraded = true;
            logger.log(
                    Level.WARNING,
                    "TAB privacy store unreadable; cash is HIDDEN for everyone until it is fixed",
                    ex);
            return;
        }
        ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players == null) {
            return;
        }
        for (String rawKey : players.getKeys(false)) {
            UUID id;
            try {
                id = UUID.fromString(rawKey);
            } catch (IllegalArgumentException ex) {
                degraded = true;
                logger.warning("TAB privacy store has a non-UUID key: " + rawKey);
                continue;
            }
            ConfigurationSection entry = players.getConfigurationSection(rawKey);
            if (entry == null) {
                // "players.<uuid>: false" style corruption: hide rather than guess.
                degraded = true;
                cashVisible.put(id, Boolean.FALSE);
                continue;
            }
            Object value = entry.get(CASH_KEY);
            if (value == null) {
                continue;
            }
            if (value instanceof Boolean visible) {
                cashVisible.put(id, visible);
            } else {
                degraded = true;
                cashVisible.put(id, Boolean.FALSE);
            }
        }
    }

    /** True when the value must be masked. A degraded store hides everyone. */
    public boolean cashHidden(UUID playerId) {
        if (playerId == null) {
            return true;
        }
        if (degraded) {
            return true;
        }
        return Boolean.FALSE.equals(cashVisible.get(playerId));
    }

    public boolean cashVisible(UUID playerId) {
        return !cashHidden(playerId);
    }

    public boolean degraded() {
        return degraded;
    }

    /** Persists an explicit opt-out (or opt-in). Returns false when the write failed. */
    public synchronized boolean setCashVisible(UUID playerId, boolean visible) {
        Objects.requireNonNull(playerId, "playerId");
        cashVisible.put(playerId, visible);
        return save();
    }

    public Path file() {
        return file;
    }

    private boolean save() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(
                        java.util.List.of(
                                "B-134 TAB privacy. Cash is public unless 'cash-visible: false'.",
                                "A corrupt file hides every value until it is repaired."));
        Map<UUID, Boolean> snapshot = new HashMap<>(cashVisible);
        for (Map.Entry<UUID, Boolean> entry : snapshot.entrySet()) {
            yaml.set("players." + entry.getKey() + "." + CASH_KEY, entry.getValue());
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            yaml.save(tmp.toFile());
            try {
                Files.move(
                        tmp,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to save " + FILE_NAME, ex);
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort
            }
            return false;
        }
    }
}
