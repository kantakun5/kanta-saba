package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/** Per-player per-ticket-rarity non-upside streak for D-028 pity. */
public final class GachaPityStore {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final int threshold;

    public GachaPityStore(File dataFolder, Logger logger, int threshold) {
        this.file = new File(Objects.requireNonNull(dataFolder), "pity.yml");
        this.logger = Objects.requireNonNull(logger);
        this.threshold = Math.max(1, threshold);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    public int threshold() {
        return threshold;
    }

    public synchronized int get(UUID playerId, GachaTicketItems.Rarity rarity) {
        return yaml.getInt(key(playerId, rarity), 0);
    }

    public synchronized void set(UUID playerId, GachaTicketItems.Rarity rarity, int count) {
        yaml.set(key(playerId, rarity), Math.max(0, count));
        save();
    }

    /** @return true if this pull must force upside */
    public boolean shouldForceUpside(UUID playerId, GachaTicketItems.Rarity rarity) {
        return get(playerId, rarity) >= threshold;
    }

    /** Update streak after a roll; resets on upside. */
    public synchronized void afterRoll(UUID playerId, GachaTicketItems.Rarity rarity, boolean upside) {
        if (upside) {
            set(playerId, rarity, 0);
        } else {
            set(playerId, rarity, get(playerId, rarity) + 1);
        }
    }

    public synchronized void save() {
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "pity.yml save failed", ex);
        }
    }

    private static String key(UUID playerId, GachaTicketItems.Rarity rarity) {
        return playerId + "." + rarity.name().toLowerCase(Locale.ROOT);
    }
}
