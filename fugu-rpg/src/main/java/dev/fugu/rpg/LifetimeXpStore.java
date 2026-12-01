package dev.fugu.rpg;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

public final class LifetimeXpStore {
    private final Path file;
    private final Logger logger;
    private final Map<UUID, Long> totals = new LinkedHashMap<>();
    private boolean dirty;

    public LifetimeXpStore(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public synchronized void load() {
        totals.clear();
        dirty = false;
        if (!Files.isRegularFile(file)) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        for (String key : yaml.getKeys(false)) {
            try {
                totals.put(UUID.fromString(key), yaml.getLong(key));
            } catch (IllegalArgumentException ignored) {
                // skip
            }
        }
    }

    public synchronized void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Long> e : totals.entrySet()) {
            yaml.set(e.getKey().toString(), e.getValue());
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            yaml.save(tmp.toFile());
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "lifetime xp save failed", ex);
        }
    }

    public synchronized void flushIfDirty() {
        if (dirty) {
            save();
        }
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized long get(UUID id) {
        return totals.getOrDefault(id, 0L);
    }

    public synchronized long add(UUID id, long delta) {
        if (delta <= 0) {
            return get(id);
        }
        long cur = get(id);
        long next = cur > Long.MAX_VALUE - delta ? Long.MAX_VALUE : cur + delta;
        totals.put(id, next);
        dirty = true;
        return next;
    }

    public synchronized void set(UUID id, long value) {
        totals.put(id, Math.max(0L, value));
        dirty = true;
    }
}
