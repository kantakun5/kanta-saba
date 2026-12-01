package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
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
    private static final String RECORDED_OPS_KEY = "recorded-ops";
    private static final int MAX_RECORDED_OPS = 4096;

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final java.util.function.BooleanSupplier saveHook;
    private final ConcurrentHashMap<String, Integer> cache = new ConcurrentHashMap<>();
    private final Set<String> recordedOps = new LinkedHashSet<>();

    public GachaTicketShopStore(File dataFolder, Logger logger) {
        this(dataFolder, logger, null);
    }

    GachaTicketShopStore(File dataFolder, Logger logger, java.util.function.BooleanSupplier saveHook) {
        this.file = new File(Objects.requireNonNull(dataFolder), "ticket-shop.yml");
        this.logger = Objects.requireNonNull(logger);
        this.saveHook = saveHook;
        this.yaml = YamlConfiguration.loadConfiguration(file);
        for (String op : yaml.getStringList(RECORDED_OPS_KEY)) {
            if (op != null && !op.isBlank()) {
                recordedOps.add(op);
            }
        }
    }

    public int boughtToday(UUID playerId, String periodId) {
        return cache.computeIfAbsent(
                key(playerId, periodId), k -> yaml.getInt(k, 0));
    }

    public synchronized boolean hasPurchaseOp(String opId) {
        return opId != null && !opId.isBlank() && recordedOps.contains(opId);
    }

    public void recordPurchase(UUID playerId, String periodId, int amount) {
        recordPurchaseAtomic(playerId, periodId, amount);
    }

    public synchronized boolean recordPurchaseAtomic(UUID playerId, String periodId, int amount) {
        return recordPurchaseAtomic(playerId, periodId, amount, null);
    }

    public synchronized boolean recordPurchaseAtomic(
            UUID playerId, String periodId, int amount, String opId) {
        String k = key(playerId, periodId);
        int prev = boughtToday(playerId, periodId);
        boolean hadYaml = yaml.contains(k);
        int next = prev + amount;
        List<String> prevOps = new ArrayList<>(recordedOps);
        boolean opsChanged = false;
        if (opId != null && !opId.isBlank() && recordedOps.add(opId)) {
            opsChanged = true;
            while (recordedOps.size() > MAX_RECORDED_OPS) {
                var it = recordedOps.iterator();
                it.next();
                it.remove();
            }
            yaml.set(RECORDED_OPS_KEY, new ArrayList<>(recordedOps));
        }
        cache.put(k, next);
        yaml.set(k, next);
        if (!saveAtomic()) {
            if (prev == 0 && !hadYaml) {
                cache.remove(k);
                yaml.set(k, null);
            } else {
                cache.put(k, prev);
                yaml.set(k, prev);
            }
            if (opsChanged) {
                recordedOps.clear();
                recordedOps.addAll(prevOps);
                yaml.set(RECORDED_OPS_KEY, prevOps.isEmpty() ? null : prevOps);
            }
            return false;
        }
        return true;
    }

    public synchronized boolean rollbackPurchaseAtomic(
            UUID playerId, String periodId, int amount, String opId) {
        String k = key(playerId, periodId);
        int prev = boughtToday(playerId, periodId);
        int next = Math.max(0, prev - amount);
        List<String> prevOps = new ArrayList<>(recordedOps);
        boolean opsChanged = opId != null && !opId.isBlank() && recordedOps.remove(opId);
        if (opsChanged) {
            yaml.set(RECORDED_OPS_KEY, recordedOps.isEmpty() ? null : new ArrayList<>(recordedOps));
        }
        if (next == 0) {
            cache.remove(k);
            yaml.set(k, null);
        } else {
            cache.put(k, next);
            yaml.set(k, next);
        }
        if (!saveAtomic()) {
            cache.put(k, prev);
            yaml.set(k, prev);
            if (opsChanged) {
                recordedOps.clear();
                recordedOps.addAll(prevOps);
                yaml.set(RECORDED_OPS_KEY, prevOps.isEmpty() ? null : prevOps);
            }
            return false;
        }
        return true;
    }

    public void save() {
        saveAtomic();
    }

    public synchronized boolean saveAtomic() {
        if (saveHook != null && !saveHook.getAsBoolean()) {
            return false;
        }
        return GachaAtomicYaml.save(file, yaml, logger, "ticket-shop.yml");
    }

    private static String key(UUID playerId, String periodId) {
        return playerId + "." + periodId.toLowerCase(Locale.ROOT);
    }
}
