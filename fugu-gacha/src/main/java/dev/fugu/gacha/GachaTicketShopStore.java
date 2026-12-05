package dev.fugu.gacha;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Daily Common ticket shop purchases (D-026): 100 coin, 5/day Tokyo period. */
public final class GachaTicketShopStore {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final ConcurrentHashMap<String, Integer> cache = new ConcurrentHashMap<>();

    public GachaTicketShopStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "ticket-shop.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    public synchronized int boughtToday(UUID playerId, String periodId) {
        return cache.computeIfAbsent(
                key(playerId, periodId), k -> yaml.getInt(k, 0));
    }

    public synchronized void recordPurchase(UUID playerId, String periodId, int amount) {
        String k = key(playerId, periodId);
        int next = boughtToday(playerId, periodId) + amount;
        cache.put(k, next);
        yaml.set(k, next);
        save();
    }

    public synchronized void save() {
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "ticket-shop.yml save failed", ex);
        }
    }

    private static String key(UUID playerId, String periodId) {
        return playerId + "." + periodId.toLowerCase(Locale.ROOT);
    }
}
