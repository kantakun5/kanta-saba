package dev.fugu.playerux;

import java.io.File;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Crash-atomic persistent transaction & refund log ({@code upgrade-transactions.yml}) for
 * DeathKeep and Pet upgrades.
 */
public final class UpgradeTransactionStore {
    public enum Kind {
        DEATHKEEP,
        PET
    }

    public enum State {
        PENDING_CHARGE,
        PENDING_REFUND
    }

    public record UpgradeTx(
            UUID txId,
            String idem,
            String refundIdem,
            Kind kind,
            UUID playerId,
            UUID petId,
            String upgradeType,
            int fromLevel,
            int targetLevel,
            long costMinor,
            State state,
            long createdAtMs) {
        public boolean matchesTarget(
                Kind kind,
                UUID petId,
                String upgradeType,
                int fromLevel,
                int targetLevel,
                long costMinor) {
            return this.kind == kind
                    && Objects.equals(this.petId, petId)
                    && Objects.equals(this.upgradeType, upgradeType)
                    && this.fromLevel == fromLevel
                    && this.targetLevel == targetLevel
                    && this.costMinor == costMinor;
        }

        public String reason() {
            return kind == Kind.DEATHKEEP ? "deathkeep_upgrade" : "pet_upgrade";
        }

        public UpgradeTx withState(State nextState) {
            return new UpgradeTx(
                    txId,
                    idem,
                    refundIdem,
                    kind,
                    playerId,
                    petId,
                    upgradeType,
                    fromLevel,
                    targetLevel,
                    costMinor,
                    nextState,
                    createdAtMs);
        }
    }

    @FunctionalInterface
    interface SyncPersistence {
        boolean write(YamlConfiguration yaml, File target) throws Exception;
    }

    private final File storeFile;
    private final Logger logger;
    private final SyncPersistence persistence;
    private final ConcurrentHashMap<UUID, UpgradeTx> transactions = new ConcurrentHashMap<>();
    private final Set<UUID> inFlightRefunds = ConcurrentHashMap.newKeySet();

    public UpgradeTransactionStore(JavaPlugin plugin) {
        this(
                new File(plugin.getDataFolder(), "upgrade-transactions.yml"),
                plugin.getLogger(),
                UpgradeTransactionStore::writeAtomicWithBackup);
    }

    UpgradeTransactionStore(File storeFile, Logger logger) {
        this(storeFile, logger, UpgradeTransactionStore::writeAtomicWithBackup);
    }

    UpgradeTransactionStore(File storeFile, Logger logger, SyncPersistence persistence) {
        this.storeFile = storeFile;
        this.logger = logger;
        this.persistence =
                persistence == null ? UpgradeTransactionStore::writeAtomicWithBackup : persistence;
        load();
    }

    public synchronized Optional<UpgradeTx> pendingChargeFor(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        for (UpgradeTx tx : transactions.values()) {
            if (tx.state() == State.PENDING_CHARGE && playerId.equals(tx.playerId())) {
                return Optional.of(tx);
            }
        }
        return Optional.empty();
    }

    public synchronized boolean hasPendingRefund(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (UpgradeTx tx : transactions.values()) {
            if (tx.state() == State.PENDING_REFUND && playerId.equals(tx.playerId())) {
                return true;
            }
        }
        return false;
    }

    public synchronized List<UpgradeTx> pendingRefundsFor(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        List<UpgradeTx> out = new ArrayList<>();
        for (UpgradeTx tx : transactions.values()) {
            if (tx.state() == State.PENDING_REFUND && playerId.equals(tx.playerId())) {
                out.add(tx);
            }
        }
        return out;
    }

    public synchronized List<UpgradeTx> allPendingRefunds() {
        List<UpgradeTx> out = new ArrayList<>();
        for (UpgradeTx tx : transactions.values()) {
            if (tx.state() == State.PENDING_REFUND) {
                out.add(tx);
            }
        }
        return out;
    }

    public synchronized List<UpgradeTx> allPendingCharges() {
        List<UpgradeTx> out = new ArrayList<>();
        for (UpgradeTx tx : transactions.values()) {
            if (tx.state() == State.PENDING_CHARGE) {
                out.add(tx);
            }
        }
        return out;
    }

    public synchronized List<UpgradeTx> pendingChargesFor(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        List<UpgradeTx> out = new ArrayList<>();
        for (UpgradeTx tx : transactions.values()) {
            if (tx.state() == State.PENDING_CHARGE && playerId.equals(tx.playerId())) {
                out.add(tx);
            }
        }
        return out;
    }

    public boolean completeCharge(UpgradeTx tx) {
        return tx != null && completeCharge(tx.txId());
    }

    public boolean isChargeAlreadyApplied(
            UpgradeTx tx, DeathKeepUpgradeStore dkStore, PetUpgradeStore petStore) {
        if (tx == null || tx.state() != State.PENDING_CHARGE) {
            return false;
        }
        if (tx.kind() == Kind.DEATHKEEP) {
            if (dkStore == null) {
                return false;
            }
            DeathKeepUpgradeType type = DeathKeepUpgradeType.fromString(tx.upgradeType());
            return type != null && dkStore.get(tx.playerId()).level(type) >= tx.targetLevel();
        }
        if (tx.kind() == Kind.PET) {
            if (petStore == null || tx.petId() == null) {
                return false;
            }
            PetUpgradeType type = PetUpgradeType.fromString(tx.upgradeType());
            if (type == null) {
                return false;
            }
            var server = Bukkit.getServer();
            if (server == null) {
                return false;
            }
            Entity pet = server.getEntity(tx.petId());
            return pet != null
                    && !pet.isDead()
                    && pet.isValid()
                    && petStore.level(pet, type) >= tx.targetLevel();
        }
        return false;
    }

    public int reconcileAppliedCharges(DeathKeepUpgradeStore dkStore, PetUpgradeStore petStore) {
        int healed = 0;
        for (UpgradeTx tx : allPendingCharges()) {
            if (isChargeAlreadyApplied(tx, dkStore, petStore) && completeCharge(tx.txId())) {
                healed++;
            }
        }
        return healed;
    }

    public int reconcileAppliedChargesFor(
            UUID playerId, DeathKeepUpgradeStore dkStore, PetUpgradeStore petStore) {
        int healed = 0;
        for (UpgradeTx tx : pendingChargesFor(playerId)) {
            if (isChargeAlreadyApplied(tx, dkStore, petStore) && completeCharge(tx.txId())) {
                healed++;
            }
        }
        return healed;
    }

    public synchronized UpgradeTx recordPendingCharge(
            Kind kind,
            UUID playerId,
            UUID petId,
            String upgradeType,
            int fromLevel,
            int targetLevel,
            long costMinor) {
        if (kind == null
                || playerId == null
                || upgradeType == null
                || upgradeType.isBlank()
                || costMinor <= 0L
                || hasPendingRefund(playerId)
                || pendingChargeFor(playerId).isPresent()) {
            return null;
        }
        UUID txId = UUID.randomUUID();
        String idem = txId.toString();
        String refundIdem = idem + ":refund";
        UpgradeTx tx =
                new UpgradeTx(
                        txId,
                        idem,
                        refundIdem,
                        kind,
                        playerId,
                        petId,
                        upgradeType,
                        fromLevel,
                        targetLevel,
                        costMinor,
                        State.PENDING_CHARGE,
                        System.currentTimeMillis());
        transactions.put(txId, tx);
        if (!saveSync()) {
            transactions.remove(txId, tx);
            return null;
        }
        return tx;
    }

    public synchronized boolean completeCharge(UUID txId) {
        if (txId == null) {
            return false;
        }
        UpgradeTx removed = transactions.get(txId);
        if (removed == null || removed.state() != State.PENDING_CHARGE) {
            return false;
        }
        transactions.remove(txId);
        if (!saveSync()) {
            transactions.putIfAbsent(txId, removed);
            return false;
        }
        return true;
    }

    public synchronized UpgradeTx transitionToPendingRefund(UUID txId) {
        if (txId == null) {
            return null;
        }
        UpgradeTx existing = transactions.get(txId);
        if (existing == null) {
            return null;
        }
        if (existing.state() == State.PENDING_REFUND) {
            return existing;
        }
        UpgradeTx updated = existing.withState(State.PENDING_REFUND);
        transactions.put(txId, updated);
        if (!saveSync() && logger != null) {
            logger.warning(
                    "Failed to persist PENDING_REFUND for tx " + txId + "; keeping in memory for retry");
        }
        return updated;
    }

    public synchronized boolean completeRefund(UUID txId) {
        if (txId == null) {
            return false;
        }
        UpgradeTx existing = transactions.get(txId);
        if (existing == null || existing.state() != State.PENDING_REFUND) {
            return false;
        }
        transactions.remove(txId);
        if (!saveSync()) {
            transactions.putIfAbsent(txId, existing);
            return false;
        }
        return true;
    }

    public void attemptRefund(
            UpgradeTx tx,
            EconomyClient economy,
            UUID treasuryUuid,
            JavaPlugin plugin,
            String interactiveFailureReason) {
        if (tx == null
                || tx.state() != State.PENDING_REFUND
                || economy == null
                || treasuryUuid == null
                || !inFlightRefunds.add(tx.txId())) {
            return;
        }
        economy.refundWithOutcomeAsync(
                tx.playerId(),
                treasuryUuid,
                tx.costMinor(),
                tx.reason(),
                tx.refundIdem(),
                ok -> {
                    inFlightRefunds.remove(tx.txId());
                    if (Boolean.TRUE.equals(ok)) {
                        completeRefund(tx.txId());
                        if (plugin != null) {
                            String prefix =
                                    interactiveFailureReason != null && !interactiveFailureReason.isBlank()
                                            ? interactiveFailureReason
                                            : "保留していた";
                            FuguPlayerUxPlugin.syncMessage(
                                    plugin,
                                    tx.playerId(),
                                    "§a" + prefix + "強化費用（"
                                            + CoinText.format(plugin, tx.costMinor())
                                            + " coin）を返金しました");
                        }
                    } else if (interactiveFailureReason != null
                            && !interactiveFailureReason.isBlank()
                            && plugin != null) {
                        FuguPlayerUxPlugin.syncMessage(
                                plugin,
                                tx.playerId(),
                                "§e" + interactiveFailureReason
                                        + "強化を中止しました。返金を保留中です（自動再試行します）");
                    }
                });
    }

    public void sweepAllPendingRefunds(
            EconomyClient economy, UUID treasuryUuid, JavaPlugin plugin) {
        for (UpgradeTx tx : allPendingRefunds()) {
            attemptRefund(tx, economy, treasuryUuid, plugin, null);
        }
    }

    public void sweepPendingRefundsFor(
            UUID playerId, EconomyClient economy, UUID treasuryUuid, JavaPlugin plugin) {
        for (UpgradeTx tx : pendingRefundsFor(playerId)) {
            attemptRefund(tx, economy, treasuryUuid, plugin, null);
        }
    }

    public synchronized boolean saveSync() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (UpgradeTx tx : transactions.values()) {
            String base = "transactions." + tx.txId();
            yaml.set(base + ".idem", tx.idem());
            yaml.set(base + ".refund-idem", tx.refundIdem());
            yaml.set(base + ".kind", tx.kind().name());
            yaml.set(base + ".player", tx.playerId().toString());
            if (tx.petId() != null) {
                yaml.set(base + ".pet", tx.petId().toString());
            }
            yaml.set(base + ".upgrade-type", tx.upgradeType());
            yaml.set(base + ".from-level", tx.fromLevel());
            yaml.set(base + ".target-level", tx.targetLevel());
            yaml.set(base + ".cost-minor", tx.costMinor());
            yaml.set(base + ".state", tx.state().name());
            yaml.set(base + ".created", tx.createdAtMs());
        }
        try {
            return persistence.write(yaml, storeFile);
        } catch (Exception ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "Failed to save upgrade-transactions.yml", ex);
            }
            return false;
        }
    }

    static boolean writeAtomicWithBackup(YamlConfiguration yaml, File target) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, target.getName() + ".tmp");
        File bak = new File(parent, target.getName() + ".bak");
        yaml.save(tmp);
        if (target.exists()) {
            Files.copy(target.toPath(), bak.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    private void load() {
        File source = storeFile;
        if (!source.exists()) {
            File bak = new File(storeFile.getParentFile(), storeFile.getName() + ".bak");
            if (!bak.exists()) {
                return;
            }
            source = bak;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(source);
        ConfigurationSection root = yaml.getConfigurationSection("transactions");
        if (root == null) {
            return;
        }
        for (String idStr : root.getKeys(false)) {
            try {
                UUID txId = UUID.fromString(idStr);
                ConfigurationSection sec = root.getConfigurationSection(idStr);
                if (sec == null) {
                    continue;
                }
                String idem = sec.getString("idem");
                String refundIdem = sec.getString("refund-idem");
                Kind kind = Kind.valueOf(sec.getString("kind"));
                UUID playerId = UUID.fromString(sec.getString("player"));
                String petRaw = sec.getString("pet");
                UUID petId = (petRaw == null || petRaw.isBlank()) ? null : UUID.fromString(petRaw);
                String upgradeType = sec.getString("upgrade-type");
                int fromLevel = sec.getInt("from-level");
                int targetLevel = sec.getInt("target-level");
                long costMinor = sec.getLong("cost-minor");
                State state = State.valueOf(sec.getString("state"));
                long created = sec.getLong("created");
                if (idem == null || idem.isBlank() || upgradeType == null || costMinor <= 0L) {
                    continue;
                }
                if (refundIdem == null || refundIdem.isBlank()) {
                    refundIdem = idem + ":refund";
                }
                transactions.put(
                        txId,
                        new UpgradeTx(
                                txId,
                                idem,
                                refundIdem,
                                kind,
                                playerId,
                                petId,
                                upgradeType,
                                fromLevel,
                                targetLevel,
                                costMinor,
                                state,
                                created));
            } catch (RuntimeException ex) {
                if (logger != null) {
                    logger.log(Level.WARNING, "Skipping corrupt upgrade tx " + idStr, ex);
                }
            }
        }
    }
}
