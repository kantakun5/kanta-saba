package dev.fugu.rpg;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
    private boolean loaded;

    public LifetimeXpStore(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public synchronized void load() {
        totals.clear();
        loaded = true;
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

    /** True once the store has been read into memory. TAB uses this as the "value is available" gate. */
    public synchronized boolean isLoaded() {
        return loaded;
    }

    /** True when this player has a stored total. Zero without this is not reported as a real zero. */
    public synchronized boolean known(UUID id) {
        return totals.containsKey(id);
    }

    public synchronized void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, Long> e : totals.entrySet()) {
            yaml.set(e.getKey().toString(), e.getValue());
        }
        try {
            Files.createDirectories(file.getParent());
            yaml.save(file.toFile());
        } catch (IOException ex) {
            logger.log(Level.WARNING, "lifetime xp save failed", ex);
        }
    }

    public synchronized long get(UUID id) {
        return totals.getOrDefault(id, 0L);
    }

    public synchronized long add(UUID id, long delta) {
        if (delta <= 0) {
            return get(id);
        }
        long next = get(id) + delta;
        totals.put(id, next);
        return next;
    }

    public synchronized void set(UUID id, long value) {
        totals.put(id, Math.max(0L, value));
    }
}
