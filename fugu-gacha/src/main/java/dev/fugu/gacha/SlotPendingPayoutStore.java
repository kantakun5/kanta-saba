package dev.fugu.gacha;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Durable atomic YAML store for slot active/settling holds and pending win payouts (P-008, P-009).
 */
final class SlotPendingPayoutStore {
    record PendingSpinRecord(
            String operationId,
            UUID playerId,
            long stakeMinor,
            long profitMultiplier,
            boolean coinWin,
            long extraMinor,
            boolean settling,
            boolean holdSettled,
            long createdAtMs) {
        PendingSpinRecord withSettling() {
            return new PendingSpinRecord(
                    operationId,
                    playerId,
                    stakeMinor,
                    profitMultiplier,
                    coinWin,
                    extraMinor,
                    true,
                    holdSettled,
                    createdAtMs);
        }

        PendingSpinRecord withHoldSettled() {
            return new PendingSpinRecord(
                    operationId,
                    playerId,
                    stakeMinor,
                    profitMultiplier,
                    coinWin,
                    extraMinor,
                    true,
                    true,
                    createdAtMs);
        }
    }

    record PendingPayout(
            String idempotencyKey,
            UUID playerId,
            String holdOperationId,
            long amountMinor,
            long createdAtMs) {}

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final BooleanSupplier saveHook;
    private final Map<String, PendingSpinRecord> spins = new LinkedHashMap<>();
    private final Map<String, PendingPayout> payouts = new LinkedHashMap<>();

    SlotPendingPayoutStore(File dataFolder, Logger logger) {
        this(dataFolder, logger, null);
    }

    SlotPendingPayoutStore(File dataFolder, Logger logger, BooleanSupplier saveHook) {
        this.file = new File(Objects.requireNonNull(dataFolder, "dataFolder"), "slot-pending.yml");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.saveHook = saveHook;
        this.yaml = YamlConfiguration.loadConfiguration(file);
        loadAll();
    }

    synchronized boolean putSpin(PendingSpinRecord record) {
        Objects.requireNonNull(record, "record");
        PendingSpinRecord prev = spins.get(record.operationId());
        writeSpin(record);
        if (!saveAtomic()) {
            if (prev != null) {
                writeSpin(prev);
            } else {
                yaml.set("spins." + sectionKey(record.operationId()), null);
            }
            return false;
        }
        spins.put(record.operationId(), record);
        return true;
    }

    synchronized boolean removeSpin(String operationId) {
        if (operationId == null) {
            return false;
        }
        PendingSpinRecord prev = spins.get(operationId);
        if (prev == null) {
            return true;
        }
        yaml.set("spins." + sectionKey(operationId), null);
        if (!saveAtomic()) {
            writeSpin(prev);
            return false;
        }
        spins.remove(operationId);
        return true;
    }

    synchronized boolean isTrackedHold(String operationId) {
        return operationId != null && spins.containsKey(operationId);
    }

    synchronized List<PendingSpinRecord> allSpins() {
        return new ArrayList<>(spins.values());
    }

    synchronized boolean enqueuePayout(PendingPayout payout) {
        Objects.requireNonNull(payout, "payout");
        if (payout.amountMinor() <= 0L) {
            return true;
        }
        if (payouts.containsKey(payout.idempotencyKey())) {
            return true;
        }
        writePayout(payout);
        if (!saveAtomic()) {
            yaml.set("payouts." + sectionKey(payout.idempotencyKey()), null);
            return false;
        }
        payouts.put(payout.idempotencyKey(), payout);
        return true;
    }

    /**
     * Atomically removes the spin hold record and persists the pending win payout in a single YAML
     * write, rolling back both in-memory maps and YAML state on persistence failure (P-008).
     */
    synchronized boolean transitionSpinToPayout(String operationId, PendingPayout payout) {
        Objects.requireNonNull(payout, "payout");
        PendingSpinRecord prevSpin = operationId == null ? null : spins.get(operationId);
        boolean needPayout = payout.amountMinor() > 0L && !payouts.containsKey(payout.idempotencyKey());
        if (prevSpin == null && !needPayout) {
            return true;
        }
        if (prevSpin != null) {
            yaml.set("spins." + sectionKey(operationId), null);
        }
        if (needPayout) {
            writePayout(payout);
        }
        if (!saveAtomic()) {
            if (prevSpin != null) {
                writeSpin(prevSpin);
            }
            if (needPayout) {
                yaml.set("payouts." + sectionKey(payout.idempotencyKey()), null);
            }
            return false;
        }
        if (prevSpin != null) {
            spins.remove(operationId);
        }
        if (needPayout) {
            payouts.put(payout.idempotencyKey(), payout);
        }
        return true;
    }

    synchronized boolean removePayout(String idempotencyKey) {
        if (idempotencyKey == null) {
            return false;
        }
        PendingPayout prev = payouts.get(idempotencyKey);
        if (prev == null) {
            return true;
        }
        yaml.set("payouts." + sectionKey(idempotencyKey), null);
        if (!saveAtomic()) {
            writePayout(prev);
            return false;
        }
        payouts.remove(idempotencyKey);
        return true;
    }

    synchronized List<PendingPayout> allPayouts() {
        return new ArrayList<>(payouts.values());
    }

    void save() {
        saveAtomic();
    }

    synchronized boolean saveAtomic() {
        if (saveHook != null && !saveHook.getAsBoolean()) {
            return false;
        }
        return GachaAtomicYaml.save(file, yaml, logger, "slot-pending.yml");
    }

    private void loadAll() {
        spins.clear();
        payouts.clear();
        ConfigurationSection spinSec = yaml.getConfigurationSection("spins");
        if (spinSec != null) {
            for (String key : spinSec.getKeys(false)) {
                ConfigurationSection row = spinSec.getConfigurationSection(key);
                if (row == null) {
                    continue;
                }
                String opId = row.getString("operationId", key);
                String playerRaw = row.getString("playerId");
                if (opId == null || opId.isBlank() || playerRaw == null) {
                    continue;
                }
                try {
                    spins.put(
                            opId,
                            new PendingSpinRecord(
                                    opId,
                                    UUID.fromString(playerRaw),
                                    row.getLong("stakeMinor", 0L),
                                    row.getLong("profitMultiplier", 0L),
                                    row.getBoolean("coinWin", false),
                                    row.getLong("extraMinor", 0L),
                                    row.getBoolean("settling", false),
                                    row.getBoolean("holdSettled", false),
                                    row.getLong("createdAtMs", 0L)));
                } catch (IllegalArgumentException ignored) {
                    logger.warning("slot-pending.yml bad spin playerId=" + playerRaw);
                }
            }
        }
        ConfigurationSection paySec = yaml.getConfigurationSection("payouts");
        if (paySec != null) {
            for (String key : paySec.getKeys(false)) {
                ConfigurationSection row = paySec.getConfigurationSection(key);
                if (row == null) {
                    continue;
                }
                String idem = row.getString("idempotencyKey", key);
                String playerRaw = row.getString("playerId");
                String holdOp = row.getString("holdOperationId", "");
                long amount = row.getLong("amountMinor", 0L);
                long created = row.getLong("createdAtMs", 0L);
                if (idem == null || idem.isBlank() || playerRaw == null || amount <= 0L) {
                    continue;
                }
                try {
                    payouts.put(
                            idem,
                            new PendingPayout(idem, UUID.fromString(playerRaw), holdOp, amount, created));
                } catch (IllegalArgumentException ignored) {
                    logger.warning("slot-pending.yml bad payout playerId=" + playerRaw);
                }
            }
        }
    }

    private void writeSpin(PendingSpinRecord record) {
        String path = "spins." + sectionKey(record.operationId());
        yaml.set(path + ".operationId", record.operationId());
        yaml.set(path + ".playerId", record.playerId().toString());
        yaml.set(path + ".stakeMinor", record.stakeMinor());
        yaml.set(path + ".profitMultiplier", record.profitMultiplier());
        yaml.set(path + ".coinWin", record.coinWin());
        yaml.set(path + ".extraMinor", record.extraMinor());
        yaml.set(path + ".settling", record.settling());
        yaml.set(path + ".holdSettled", record.holdSettled());
        yaml.set(path + ".createdAtMs", record.createdAtMs());
    }

    private void writePayout(PendingPayout payout) {
        String path = "payouts." + sectionKey(payout.idempotencyKey());
        yaml.set(path + ".idempotencyKey", payout.idempotencyKey());
        yaml.set(path + ".playerId", payout.playerId().toString());
        yaml.set(path + ".holdOperationId", payout.holdOperationId());
        yaml.set(path + ".amountMinor", payout.amountMinor());
        yaml.set(path + ".createdAtMs", payout.createdAtMs());
    }

    private static String sectionKey(String raw) {
        return raw.replace('.', '_');
    }
}
