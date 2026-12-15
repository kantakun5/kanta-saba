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
    private volatile GachaLedgerDb ledger;

    public GachaPityStore(File dataFolder, Logger logger, int threshold) {
        this.file = new File(Objects.requireNonNull(dataFolder), "pity.yml");
        this.logger = Objects.requireNonNull(logger);
        this.threshold = Math.max(1, threshold);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    /** B-248: ledger becomes the upside-pity authority; YAML file is no longer written. */
    public void bindLedger(GachaLedgerDb ledgerDb) {
        this.ledger = ledgerDb;
    }

    private boolean ledgerActive() {
        File parent = file.getParentFile();
        return ledger != null
                && (ledger.isOpen() || (parent != null && new File(parent, "gacha-ledger.db").isFile()));
    }

    public int threshold() {
        return threshold;
    }

    public synchronized int get(UUID playerId, GachaTicketItems.Rarity rarity) {
        if (ledger != null) {
            if (!ledger.isOpen() || ledger.isFailClosed()) {
                throw new IllegalStateException("gacha ledger unavailable (fail-closed)");
            }
            return ledger.getUpsideStreak(playerId, rarity.name());
        }
        return yaml.getInt(key(playerId, rarity), 0);
    }

    public synchronized void set(UUID playerId, GachaTicketItems.Rarity rarity, int count) {
        int value = Math.max(0, count);
        if (ledger != null) {
            if (!ledger.isOpen() || ledger.isFailClosed()) {
                throw new IllegalStateException("gacha ledger unavailable (fail-closed)");
            }
            ledger.setUpsideStreak(playerId, rarity.name(), value, 0L);
            return;
        }
        yaml.set(key(playerId, rarity), value);
        save();
    }

    /** @return true if this pull must force upside: the threshold-th pull (streak+1 == threshold). */
    public boolean shouldForceUpside(UUID playerId, GachaTicketItems.Rarity rarity) {
        return get(playerId, rarity) + 1 >= threshold;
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
        if (ledgerActive()) {
            return; // migrated: YAML must not be recreated next to gacha-ledger.db
        }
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
