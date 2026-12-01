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
 * Durable atomic YAML store for gacha refund compensations (P-007, P-010, P-013)
 * and write-ahead reroll capture intents.
 */
final class GachaCompensationStore {
    record RefundEntry(
            String idempotencyKey,
            UUID playerId,
            long amountMinor,
            String reason,
            long createdAtMs) {}

    record RerollIntent(
            String operationId,
            UUID playerId,
            long costMinor,
            long sessionCreatedAtMs,
            String modeName,
            String releaseIdemKey,
            String refundIdemKey,
            long createdAtMs) {}

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final Map<String, RefundEntry> refunds = new LinkedHashMap<>();
    private final Map<String, RerollIntent> rerollIntents = new LinkedHashMap<>();

    GachaCompensationStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder, "dataFolder"), "pending-compensations.yml");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.yaml = YamlConfiguration.loadConfiguration(file);
        loadAll();
    }

    synchronized boolean enqueueRefund(RefundEntry entry) {
        Objects.requireNonNull(entry, "entry");
        if (entry.amountMinor() <= 0L) {
            return true;
        }
        if (refunds.containsKey(entry.idempotencyKey())) {
            return true;
        }
        refunds.put(entry.idempotencyKey(), entry);
        writeRefund(entry);
        return saveAtomic();
    }

    synchronized boolean hasRefund(String idempotencyKey) {
        return idempotencyKey != null && refunds.containsKey(idempotencyKey);
    }

    synchronized boolean removeRefund(String idempotencyKey) {
        if (idempotencyKey == null) {
            return false;
        }
        RefundEntry prev = refunds.get(idempotencyKey);
        if (prev == null) {
            return true;
        }
        String sec = sectionKey(idempotencyKey);
        yaml.set("refunds." + sec, null);
        if (!saveAtomic()) {
            writeRefund(prev);
            return false;
        }
        refunds.remove(idempotencyKey);
        return true;
    }

    synchronized List<RefundEntry> allRefunds() {
        return new ArrayList<>(refunds.values());
    }

    synchronized boolean recordRerollIntent(RerollIntent intent) {
        Objects.requireNonNull(intent, "intent");
        RerollIntent prev = rerollIntents.get(intent.operationId());
        writeRerollIntent(intent);
        if (!saveAtomic()) {
            if (prev != null) {
                writeRerollIntent(prev);
            } else {
                yaml.set("rerollIntents." + sectionKey(intent.operationId()), null);
            }
            return false;
        }
        rerollIntents.put(intent.operationId(), intent);
        return true;
    }

    synchronized boolean removeRerollIntent(String operationId) {
        if (operationId == null) {
            return false;
        }
        RerollIntent prev = rerollIntents.get(operationId);
        if (prev == null) {
            return true;
        }
        yaml.set("rerollIntents." + sectionKey(operationId), null);
        if (!saveAtomic()) {
            writeRerollIntent(prev);
            return false;
        }
        rerollIntents.remove(operationId);
        return true;
    }

    synchronized List<RerollIntent> allRerollIntents() {
        return new ArrayList<>(rerollIntents.values());
    }

    synchronized boolean promoteRerollIntentToRefund(String operationId, RefundEntry refund) {
        Objects.requireNonNull(refund, "refund");
        RerollIntent prevIntent = rerollIntents.get(operationId);
        boolean hadRefund = refunds.containsKey(refund.idempotencyKey());
        if (prevIntent != null) {
            yaml.set("rerollIntents." + sectionKey(operationId), null);
        }
        if (!hadRefund && refund.amountMinor() > 0L) {
            writeRefund(refund);
        }
        boolean ok = saveAtomic();
        if (ok) {
            if (prevIntent != null) {
                rerollIntents.remove(operationId);
            }
            if (!hadRefund && refund.amountMinor() > 0L) {
                refunds.put(refund.idempotencyKey(), refund);
            }
            return true;
        }
        if (prevIntent != null) {
            writeRerollIntent(prevIntent);
        }
        if (!hadRefund) {
            yaml.set("refunds." + sectionKey(refund.idempotencyKey()), null);
            if (refund.amountMinor() > 0L) {
                refunds.put(refund.idempotencyKey(), refund);
            }
        }
        return false;
    }

    void save() {
        saveAtomic();
    }

    synchronized boolean saveAtomic() {
        return GachaAtomicYaml.save(file, yaml, logger, "pending-compensations.yml");
    }

    private void loadAll() {
        refunds.clear();
        rerollIntents.clear();
        ConfigurationSection refSec = yaml.getConfigurationSection("refunds");
        if (refSec != null) {
            for (String key : refSec.getKeys(false)) {
                ConfigurationSection row = refSec.getConfigurationSection(key);
                if (row == null) {
                    continue;
                }
                String idem = row.getString("idempotencyKey", key);
                String playerRaw = row.getString("playerId");
                long amount = row.getLong("amountMinor", 0L);
                String reason = row.getString("reason", "gacha_refund");
                long created = row.getLong("createdAtMs", 0L);
                if (idem == null || idem.isBlank() || playerRaw == null || amount <= 0L) {
                    continue;
                }
                try {
                    refunds.put(idem, new RefundEntry(idem, UUID.fromString(playerRaw), amount, reason, created));
                } catch (IllegalArgumentException ignored) {
                    logger.warning("pending-compensations.yml bad refund playerId=" + playerRaw);
                }
            }
        }
        ConfigurationSection intSec = yaml.getConfigurationSection("rerollIntents");
        if (intSec != null) {
            for (String key : intSec.getKeys(false)) {
                ConfigurationSection row = intSec.getConfigurationSection(key);
                if (row == null) {
                    continue;
                }
                String opId = row.getString("operationId", key);
                String playerRaw = row.getString("playerId");
                long cost = row.getLong("costMinor", 0L);
                long sessionCreated = row.getLong("sessionCreatedAtMs", 0L);
                String modeName = row.getString("modeName", "FULL");
                String relKey = row.getString("releaseIdemKey");
                String refKey = row.getString("refundIdemKey");
                long created = row.getLong("createdAtMs", 0L);
                if (opId == null || opId.isBlank() || playerRaw == null || relKey == null || refKey == null) {
                    continue;
                }
                try {
                    rerollIntents.put(
                            opId,
                            new RerollIntent(
                                    opId,
                                    UUID.fromString(playerRaw),
                                    cost,
                                    sessionCreated,
                                    modeName,
                                    relKey,
                                    refKey,
                                    created));
                } catch (IllegalArgumentException ignored) {
                    logger.warning("pending-compensations.yml bad intent playerId=" + playerRaw);
                }
            }
        }
    }

    private void writeRefund(RefundEntry entry) {
        String path = "refunds." + sectionKey(entry.idempotencyKey());
        yaml.set(path + ".idempotencyKey", entry.idempotencyKey());
        yaml.set(path + ".playerId", entry.playerId().toString());
        yaml.set(path + ".amountMinor", entry.amountMinor());
        yaml.set(path + ".reason", entry.reason());
        yaml.set(path + ".createdAtMs", entry.createdAtMs());
    }

    private void writeRerollIntent(RerollIntent intent) {
        String path = "rerollIntents." + sectionKey(intent.operationId());
        yaml.set(path + ".operationId", intent.operationId());
        yaml.set(path + ".playerId", intent.playerId().toString());
        yaml.set(path + ".costMinor", intent.costMinor());
        yaml.set(path + ".sessionCreatedAtMs", intent.sessionCreatedAtMs());
        yaml.set(path + ".modeName", intent.modeName());
        yaml.set(path + ".releaseIdemKey", intent.releaseIdemKey());
        yaml.set(path + ".refundIdemKey", intent.refundIdemKey());
        yaml.set(path + ".createdAtMs", intent.createdAtMs());
    }

    private static String sectionKey(String raw) {
        return raw.replace('.', '_');
    }
}
