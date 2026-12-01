package dev.fugu.gacha;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Durable write-ahead atomic YAML store for Coinflip dual-hold settlements (P-009).
 */
final class CoinflipSettlementStore {
    record PendingCoinflip(
            String id,
            UUID challengerId,
            UUID targetId,
            long amountMinor,
            String challengerHoldOp,
            String targetHoldOp,
            boolean challengerWins,
            String captureIdemKey,
            String releaseIdemKey,
            boolean captureDone,
            boolean releaseDone,
            long createdAtMs) {
        boolean tracksOperationId(String opId) {
            return opId != null && (opId.equals(challengerHoldOp) || opId.equals(targetHoldOp));
        }

        PendingCoinflip withProgress(boolean newCaptureDone, boolean newReleaseDone) {
            return new PendingCoinflip(
                    id,
                    challengerId,
                    targetId,
                    amountMinor,
                    challengerHoldOp,
                    targetHoldOp,
                    challengerWins,
                    captureIdemKey,
                    releaseIdemKey,
                    newCaptureDone,
                    newReleaseDone,
                    createdAtMs);
        }
    }

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final Map<String, PendingCoinflip> pending = new LinkedHashMap<>();

    CoinflipSettlementStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder, "dataFolder"), "coinflip-settlements.yml");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.yaml = YamlConfiguration.loadConfiguration(file);
        loadAll();
    }

    synchronized boolean put(PendingCoinflip entry) {
        Objects.requireNonNull(entry, "entry");
        PendingCoinflip prev = pending.get(entry.id());
        writeSection(entry);
        if (!saveAtomic()) {
            if (prev != null) {
                writeSection(prev);
            } else {
                yaml.set("settlements." + sectionKey(entry.id()), null);
            }
            return false;
        }
        pending.put(entry.id(), entry);
        return true;
    }

    synchronized boolean remove(String id) {
        if (id == null) {
            return false;
        }
        PendingCoinflip prev = pending.get(id);
        if (prev == null) {
            return true;
        }
        yaml.set("settlements." + sectionKey(id), null);
        if (!saveAtomic()) {
            writeSection(prev);
            return false;
        }
        pending.remove(id);
        return true;
    }

    synchronized boolean isTrackedHold(String operationId) {
        if (operationId == null) {
            return false;
        }
        for (PendingCoinflip entry : pending.values()) {
            if (entry.tracksOperationId(operationId)) {
                return true;
            }
        }
        return false;
    }

    synchronized List<PendingCoinflip> all() {
        return new ArrayList<>(pending.values());
    }

    void save() {
        saveAtomic();
    }

    synchronized boolean saveAtomic() {
        return GachaAtomicYaml.save(file, yaml, logger, "coinflip-settlements.yml");
    }

    private void loadAll() {
        pending.clear();
        ConfigurationSection sec = yaml.getConfigurationSection("settlements");
        if (sec == null) {
            return;
        }
        for (String key : sec.getKeys(false)) {
            ConfigurationSection row = sec.getConfigurationSection(key);
            if (row == null) {
                continue;
            }
            String id = row.getString("id", key);
            String cRaw = row.getString("challengerId");
            String tRaw = row.getString("targetId");
            String cOp = row.getString("challengerHoldOp");
            String tOp = row.getString("targetHoldOp");
            String capKey = row.getString("captureIdemKey");
            String relKey = row.getString("releaseIdemKey");
            if (id == null || cRaw == null || tRaw == null || cOp == null || tOp == null || capKey == null || relKey == null) {
                continue;
            }
            try {
                pending.put(
                        id,
                        new PendingCoinflip(
                                id,
                                UUID.fromString(cRaw),
                                UUID.fromString(tRaw),
                                row.getLong("amountMinor", 0L),
                                cOp,
                                tOp,
                                row.getBoolean("challengerWins", false),
                                capKey,
                                relKey,
                                row.getBoolean("captureDone", false),
                                row.getBoolean("releaseDone", false),
                                row.getLong("createdAtMs", 0L)));
            } catch (IllegalArgumentException ignored) {
                logger.warning("coinflip-settlements.yml skip corrupt key=" + key);
            }
        }
    }

    private void writeSection(PendingCoinflip entry) {
        String path = "settlements." + sectionKey(entry.id());
        yaml.set(path + ".id", entry.id());
        yaml.set(path + ".challengerId", entry.challengerId().toString());
        yaml.set(path + ".targetId", entry.targetId().toString());
        yaml.set(path + ".amountMinor", entry.amountMinor());
        yaml.set(path + ".challengerHoldOp", entry.challengerHoldOp());
        yaml.set(path + ".targetHoldOp", entry.targetHoldOp());
        yaml.set(path + ".challengerWins", entry.challengerWins());
        yaml.set(path + ".captureIdemKey", entry.captureIdemKey());
        yaml.set(path + ".releaseIdemKey", entry.releaseIdemKey());
        yaml.set(path + ".captureDone", entry.captureDone());
        yaml.set(path + ".releaseDone", entry.releaseDone());
        yaml.set(path + ".createdAtMs", entry.createdAtMs());
    }

    private static String sectionKey(String raw) {
        return raw.replace('.', '_');
    }
}
