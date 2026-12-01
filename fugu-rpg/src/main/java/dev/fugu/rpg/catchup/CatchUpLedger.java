package dev.fugu.rpg.catchup;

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

/** Base mob XP credited at death, so ignoring orbs still closes the gap. */
public final class CatchUpLedger {
    private final Path file;
    private final Logger logger;
    private final Map<UUID, Long> killXp = new LinkedHashMap<>();
    private boolean dirty;

    public CatchUpLedger(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public synchronized void load() {
        killXp.clear();
        dirty = false;
        if (!Files.isRegularFile(file)) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        for (String key : yaml.getKeys(false)) {
            try {
                killXp.put(UUID.fromString(key), Math.max(0L, yaml.getLong(key)));
            } catch (IllegalArgumentException ignored) {
                // skip
            }
        }
    }

    public synchronized void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Long> e : killXp.entrySet()) {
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
            logger.log(Level.WARNING, "catch-up save failed", ex);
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
        return killXp.getOrDefault(id, 0L);
    }

    public synchronized long add(UUID id, long delta) {
        if (delta <= 0) {
            return get(id);
        }
        long cur = get(id);
        long next = cur > Long.MAX_VALUE - delta ? Long.MAX_VALUE : cur + delta;
        killXp.put(id, next);
        dirty = true;
        return next;
    }

    public synchronized void set(UUID id, long value) {
        killXp.put(id, Math.max(0L, value));
        dirty = true;
    }
}
