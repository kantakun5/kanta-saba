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
    private volatile GachaLedgerDb ledger;

    public GachaTicketShopStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "ticket-shop.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    /** B-248: ticket_shop_daily ledger is the authority; YAML is never dual-written. */
    public void bindLedger(GachaLedgerDb ledgerDb) {
        this.ledger = ledgerDb;
        cache.clear();
    }

    public synchronized int boughtToday(UUID playerId, String periodId) {
        if (ledger != null) {
            if (!ledger.isOpen() || ledger.isFailClosed()) {
                throw new IllegalStateException("gacha ledger unavailable for ticket shop (fail-closed)");
            }
            return ledger.getTicketShopBought(playerId.toString(), periodId);
        }
        return cache.computeIfAbsent(
                key(playerId, periodId), k -> yaml.getInt(k, 0));
    }

    public synchronized void recordPurchase(UUID playerId, String periodId, int amount) {
        if (ledger != null) {
            if (!ledger.isOpen() || ledger.isFailClosed()) {
                throw new IllegalStateException("gacha ledger unavailable for ticket shop (fail-closed)");
            }
            int next = ledger.getTicketShopBought(playerId.toString(), periodId) + amount;
            ledger.upsertTicketShopDaily(
                    new GachaLedgerDb.TicketShopDailyRow(
                            playerId.toString(), periodId, next, null, System.currentTimeMillis()));
            return;
        }
        String k = key(playerId, periodId);
        int next = boughtToday(playerId, periodId) + amount;
        cache.put(k, next);
        yaml.set(k, next);
        save();
    }

    public synchronized void save() {
        if (ledger != null) {
            return;
        }
        if (file.getParentFile() != null
                && new File(file.getParentFile(), "gacha-ledger.db").isFile()) {
            return; // migrated to ledger ticket_shop_daily; do not recreate legacy YAML
        }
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
