package dev.fugu.raid;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Atomic, idempotent overflow delivery via FuguCore RewardGrantService (item_b64 mailbox).
 * Distinguishes 4 delivery outcomes so callers never double-grant after OUTCOME_UNKNOWN.
 *
 * <p>B-230 §3.3: when a {@link MailWal} is configured, the recipient, payload and the exact
 * idempotency key are persisted <em>before</em> the gateway is called (write-ahead). The
 * mail-side receipt ({@code DELIVERED} returned by the gateway) and this side's own result
 * record are tracked separately: a {@code DELIVERED} that could not be recorded locally is
 * reported to the caller as {@link DeliveryOutcome#OUTCOME_UNKNOWN} so the caller retains the
 * pending entry and reconciles later by replaying the same key instead of granting twice.
 * If the intent cannot be persisted, nothing is sent at all
 * ({@link DeliveryOutcome#CORE_UNAVAILABLE}).
 */
public final class RaidMailboxFallback {
    public enum DeliveryOutcome {
        DELIVERED,
        CORE_UNAVAILABLE,
        EXPLICIT_REJECTED,
        OUTCOME_UNKNOWN
    }

    @FunctionalInterface
    interface MailGateway {
        DeliveryOutcome send(UUID playerId, String idempotencyKey, String itemB64, int count);
    }

    /** Result of persisting a delivery intent in the write-ahead log. */
    public enum IntentResult {
        /** New intent durably recorded; the caller may send. */
        RECORDED,
        /** Identical intent already recorded; the caller may send/replay with the same key. */
        ALREADY_RECORDED,
        /** Same key already recorded with a different recipient/payload; must not send. */
        CONFLICT,
        /** WAL unavailable/corrupt/unwritable; must not send. */
        UNAVAILABLE
    }

    /**
     * One write-ahead mail delivery record. {@code outcomeOrNull == null} means only the intent
     * was persisted and no outcome has been recorded yet (crash or lost response window); such a
     * record must be reconciled by replaying the same idempotency key, never by minting a new
     * key or by returning the item to the inventory.
     */
    public record RecordedDelivery(
            UUID playerId,
            String idempotencyKey,
            String itemB64,
            int count,
            DeliveryOutcome outcomeOrNull) {
        public RecordedDelivery {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(itemB64, "itemB64");
            if (count < 1) {
                throw new IllegalArgumentException("count must be >= 1");
            }
        }

        /** True when only the intent exists and the outcome was never recorded locally. */
        public boolean intentOnly() {
            return outcomeOrNull == null;
        }

        /** True only when the gateway receipt was also recorded in this side's own WAL. */
        public boolean mailConfirmed() {
            return outcomeOrNull == DeliveryOutcome.DELIVERED;
        }

        public RecordedDelivery withOutcome(DeliveryOutcome outcome) {
            return new RecordedDelivery(playerId, idempotencyKey, itemB64, count, outcome);
        }
    }

    /**
     * Write-ahead log for mail deliveries. Implementations must make {@link #recordIntent}
     * durable before returning {@link IntentResult#RECORDED} /
     * {@link IntentResult#ALREADY_RECORDED}.
     */
    public interface MailWal {
        IntentResult recordIntent(UUID playerId, String idempotencyKey, String itemB64, int count);

        boolean recordResult(String idempotencyKey, DeliveryOutcome outcome);

        java.util.Optional<RecordedDelivery> lookup(String idempotencyKey);
    }

    private final Logger logger;
    private final MailGateway gateway;
    private final java.util.function.Consumer<ItemStack> deliveredItemObserver;
    private final MailWal mailWal;

    public RaidMailboxFallback(JavaPlugin plugin) {
        this(Objects.requireNonNull(plugin, "plugin").getLogger(), null, null, null);
    }

    public RaidMailboxFallback(JavaPlugin plugin, MailWal mailWal) {
        this(
                Objects.requireNonNull(plugin, "plugin").getLogger(),
                null,
                null,
                Objects.requireNonNull(mailWal, "mailWal"));
    }

    RaidMailboxFallback(Logger logger, MailGateway gateway) {
        this(logger, gateway, null, null);
    }

    RaidMailboxFallback(Logger logger, MailGateway gateway, MailWal mailWal) {
        this(logger, gateway, null, mailWal);
    }

    RaidMailboxFallback(
            Logger logger,
            MailGateway gateway,
            java.util.function.Consumer<ItemStack> deliveredItemObserver) {
        this(logger, gateway, deliveredItemObserver, null);
    }

    RaidMailboxFallback(
            Logger logger,
            MailGateway gateway,
            java.util.function.Consumer<ItemStack> deliveredItemObserver,
            MailWal mailWal) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.gateway = gateway;
        this.deliveredItemObserver = deliveredItemObserver;
        this.mailWal = mailWal;
    }

    /** The configured WAL, or {@code null} when write-ahead recording is disabled. */
    public MailWal mailWal() {
        return mailWal;
    }

    /** Own-side recorded outcome for a key (empty when absent or no WAL is configured). */
    public java.util.Optional<RecordedDelivery> lookupRecordedDelivery(String idempotencyKey) {
        if (mailWal == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return java.util.Optional.empty();
        }
        try {
            return mailWal.lookup(idempotencyKey);
        } catch (RuntimeException | LinkageError ex) {
            logger.warning(
                    "Raid mailbox WAL lookup failed; treating as unrecorded key="
                            + idempotencyKey
                            + ": "
                            + ex.getMessage());
            return java.util.Optional.empty();
        }
    }

    public static String buildIdempotencyKey(
            String runId, UUID playerId, String settlementType, String slotKey) {
        String effectiveRunId = (runId == null || runId.isBlank()) ? "unknown" : runId;
        String effectivePlayer = playerId == null ? "unknown" : playerId.toString();
        String effectiveType =
                (settlementType == null || settlementType.isBlank()) ? "extract" : settlementType;
        String effectiveSlotKey = (slotKey == null || slotKey.isBlank()) ? "slot0" : slotKey;
        return "raid:p4:"
                + effectiveRunId
                + ":"
                + effectivePlayer
                + ":"
                + effectiveType
                + ":"
                + effectiveSlotKey;
    }

    public DeliveryOutcome deliverByKey(
            UUID playerId, String idempotencyKey, String itemB64, int count) {
        if (playerId == null
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || itemB64 == null
                || itemB64.isBlank()
                || count < 1) {
            return DeliveryOutcome.EXPLICIT_REJECTED;
        }
        if (mailWal != null) {
            // Own-side record already confirms this exact delivery: never resend.
            java.util.Optional<RecordedDelivery> recorded = lookupRecordedDelivery(idempotencyKey);
            if (recorded.isPresent() && recorded.get().mailConfirmed()) {
                RecordedDelivery prior = recorded.get();
                if (prior.playerId().equals(playerId)
                        && prior.itemB64().equals(itemB64)
                        && prior.count() == count) {
                    return DeliveryOutcome.DELIVERED;
                }
                logger.warning(
                        "Raid mailbox WAL key reuse with different payload; refusing to resend"
                                + " player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
            IntentResult intent;
            try {
                intent = mailWal.recordIntent(playerId, idempotencyKey, itemB64, count);
            } catch (RuntimeException | LinkageError ex) {
                logger.warning(
                        "Raid mailbox WAL intent failed; not sending player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + ": "
                                + ex.getMessage());
                return DeliveryOutcome.CORE_UNAVAILABLE;
            }
            if (intent == null || intent == IntentResult.UNAVAILABLE) {
                logger.warning(
                        "Raid mailbox WAL unavailable; not sending player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.CORE_UNAVAILABLE;
            }
            if (intent == IntentResult.CONFLICT) {
                logger.warning(
                        "Raid mailbox WAL idempotency conflict; refusing to send player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
        }
        DeliveryOutcome outcome = deliverByKeyDirect(playerId, idempotencyKey, itemB64, count);
        if (mailWal != null) {
            boolean recordedResult;
            try {
                recordedResult = mailWal.recordResult(idempotencyKey, outcome);
            } catch (RuntimeException | LinkageError ex) {
                logger.warning(
                        "Raid mailbox WAL result recording threw player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + " outcome="
                                + outcome
                                + ": "
                                + ex.getMessage());
                recordedResult = false;
            }
            if (!recordedResult) {
                if (outcome == DeliveryOutcome.DELIVERED) {
                    // Mail-side receipt confirmed but our own record is missing: report UNKNOWN
                    // so the caller retains the entry and reconciles by same-key replay.
                    logger.warning(
                            "Raid mailbox delivered but own WAL result not recorded; reporting"
                                    + " OUTCOME_UNKNOWN player="
                                    + playerId
                                    + " key="
                                    + idempotencyKey);
                    return DeliveryOutcome.OUTCOME_UNKNOWN;
                }
                logger.warning(
                        "Raid mailbox WAL result not recorded (non-delivered outcome kept) player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + " outcome="
                                + outcome);
            }
        }
        return outcome;
    }

    private DeliveryOutcome deliverByKeyDirect(
            UUID playerId, String idempotencyKey, String itemB64, int count) {
        if (gateway != null) {
            try {
                DeliveryOutcome outcome =
                        gateway.send(playerId, idempotencyKey, itemB64, count);
                return outcome == null ? DeliveryOutcome.OUTCOME_UNKNOWN : outcome;
            } catch (RuntimeException | LinkageError ex) {
                logger.warning(
                        "Raid mailbox gateway threw exception; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + ": "
                                + ex.getMessage());
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
        }
        if (!isCorePluginEnabled()) {
            logger.warning(
                    "Raid mailbox unavailable (FuguCore not enabled); retaining item player="
                            + playerId
                            + " key="
                            + idempotencyKey);
            return DeliveryOutcome.CORE_UNAVAILABLE;
        }
        try {
            return CoreBridge.tryMail(playerId, idempotencyKey, itemB64, count, logger);
        } catch (LinkageError | RuntimeException ex) {
            logger.warning(
                    "Raid mailbox bridge error; outcome unknown player="
                            + playerId
                            + " key="
                            + idempotencyKey
                            + ": "
                            + ex.getMessage());
            return DeliveryOutcome.OUTCOME_UNKNOWN;
        }
    }

    public DeliveryOutcome deliverByKey(
            UUID playerId, String idempotencyKey, ItemStack untaggedClone) {
        if (playerId == null
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || untaggedClone == null
                || untaggedClone.getType().isAir()) {
            return DeliveryOutcome.EXPLICIT_REJECTED;
        }
        ItemStack clean = untaggedClone.clone();
        RaidLootTag.clearToVanilla(clean);
        if (deliveredItemObserver != null) {
            deliveredItemObserver.accept(clean.clone());
        }
        String encoded;
        try {
            encoded = Base64.getEncoder().encodeToString(clean.serializeAsBytes());
        } catch (RuntimeException ex) {
            logger.warning(
                    "Raid overflow item serialize failed; RPC not sent player="
                            + playerId
                            + " key="
                            + idempotencyKey
                            + ": "
                            + ex.getMessage());
            return DeliveryOutcome.CORE_UNAVAILABLE;
        }
        int count = Math.max(1, clean.getAmount());
        return deliverByKey(playerId, idempotencyKey, encoded, count);
    }

    public DeliveryOutcome deliverOverflowDetailed(
            UUID playerId,
            String runId,
            String settlementType,
            String slotKey,
            ItemStack untaggedClone) {
        if (playerId == null || untaggedClone == null || untaggedClone.getType().isAir()) {
            return DeliveryOutcome.EXPLICIT_REJECTED;
        }
        String idempotencyKey =
                buildIdempotencyKey(runId, playerId, settlementType, slotKey);
        return deliverByKey(playerId, idempotencyKey, untaggedClone);
    }

    public boolean deliverToMailbox(
            UUID playerId,
            String runId,
            String settlementType,
            int slotIndex,
            ItemStack untaggedClone) {
        return deliverOverflow(playerId, runId, settlementType, "slot" + slotIndex, untaggedClone);
    }

    public boolean deliverOverflow(
            Player player,
            String runId,
            String settlementType,
            String slotKey,
            ItemStack untaggedClone) {
        if (player == null) {
            return false;
        }
        return deliverOverflow(player.getUniqueId(), runId, settlementType, slotKey, untaggedClone);
    }

    public boolean deliverOverflow(
            UUID playerId,
            String runId,
            String settlementType,
            String slotKey,
            ItemStack untaggedClone) {
        return deliverOverflowDetailed(playerId, runId, settlementType, slotKey, untaggedClone)
                == DeliveryOutcome.DELIVERED;
    }

    static DeliveryOutcome mapErrorCode(dev.fugu.contracts.error.FuguErrorCode code) {
        if (code == null
                || code == dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN
                || code == dev.fugu.contracts.error.FuguErrorCode.INTERNAL) {
            // INTERNAL is classified OUTCOME_UNKNOWN here, matching RaidEntryBillingService and
            // RaidArtifactExchangeService (B-230 §3.3): an internal Core failure may hide a
            // committed grant, so it must never be treated as a confirmed non-delivery.
            return DeliveryOutcome.OUTCOME_UNKNOWN;
        }
        if (code == dev.fugu.contracts.error.FuguErrorCode.OK) {
            return DeliveryOutcome.DELIVERED;
        }
        return DeliveryOutcome.EXPLICIT_REJECTED;
    }

    /**
     * File-backed {@link MailWal} (atomic YAML rewrite per update, same discipline as
     * {@link RaidRecoveryStore}). An unreadable/corrupt WAL file fails closed: intents are
     * refused ({@link IntentResult#UNAVAILABLE}) so nothing is sent without a durable record.
     * Records are append-like by design and are never pruned by this class; callers that resolve
     * an intent to an inventory return keep retaining it as an explicit non-delivery record.
     */
    public static final class FileMailWal implements MailWal {
        private final Path walFile;
        private final Logger logger;
        private final Map<String, RecordedDelivery> byKey = new LinkedHashMap<>();
        private boolean loaded;
        private boolean broken;

        public FileMailWal(Path walFile) {
            this(walFile, Logger.getLogger(FileMailWal.class.getName()));
        }

        public FileMailWal(Path walFile, Logger logger) {
            this.walFile = Objects.requireNonNull(walFile, "walFile");
            this.logger = Objects.requireNonNull(logger, "logger");
        }

        public Path walFile() {
            return walFile;
        }

        /** True when the WAL file could not be read/parsed; all sends are refused. */
        public synchronized boolean isBroken() {
            loadLocked();
            return broken;
        }

        @Override
        public synchronized IntentResult recordIntent(
                UUID playerId, String idempotencyKey, String itemB64, int count) {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(itemB64, "itemB64");
            loadLocked();
            if (broken) {
                return IntentResult.UNAVAILABLE;
            }
            RecordedDelivery existing = byKey.get(idempotencyKey);
            if (existing != null) {
                boolean same =
                        existing.playerId().equals(playerId)
                                && existing.itemB64().equals(itemB64)
                                && existing.count() == count;
                return same ? IntentResult.ALREADY_RECORDED : IntentResult.CONFLICT;
            }
            byKey.put(
                    idempotencyKey,
                    new RecordedDelivery(playerId, idempotencyKey, itemB64, count, null));
            if (!saveLocked()) {
                byKey.remove(idempotencyKey);
                return IntentResult.UNAVAILABLE;
            }
            return IntentResult.RECORDED;
        }

        @Override
        public synchronized boolean recordResult(String idempotencyKey, DeliveryOutcome outcome) {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            Objects.requireNonNull(outcome, "outcome");
            loadLocked();
            if (broken) {
                return false;
            }
            RecordedDelivery existing = byKey.get(idempotencyKey);
            if (existing == null) {
                logger.warning(
                        "Raid mail WAL result without intent; refusing to fabricate key="
                                + idempotencyKey);
                return false;
            }
            RecordedDelivery previous = existing;
            byKey.put(idempotencyKey, existing.withOutcome(outcome));
            if (!saveLocked()) {
                byKey.put(idempotencyKey, previous);
                return false;
            }
            return true;
        }

        @Override
        public synchronized java.util.Optional<RecordedDelivery> lookup(String idempotencyKey) {
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
            loadLocked();
            if (broken) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.ofNullable(byKey.get(idempotencyKey));
        }

        private void loadLocked() {
            if (loaded) {
                return;
            }
            loaded = true;
            if (!Files.exists(walFile)) {
                return;
            }
            try {
                String content = Files.readString(walFile, StandardCharsets.UTF_8);
                if (content == null || content.isBlank()) {
                    return;
                }
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.loadFromString(content);
                if (yaml.contains("version")
                        && (!yaml.isInt("version") || yaml.getInt("version") != 1)) {
                    throw new IllegalStateException("Unsupported raid mail WAL version");
                }
                ConfigurationSection records = yaml.getConfigurationSection("records");
                if (records == null) {
                    if (yaml.contains("records")) {
                        throw new IllegalStateException("Invalid records section in mail WAL");
                    }
                    return;
                }
                for (String index : records.getKeys(false)) {
                    ConfigurationSection row = records.getConfigurationSection(index);
                    if (row == null
                            || !row.isString("key")
                            || !row.isString("playerId")
                            || !row.isString("itemB64")
                            || !row.isInt("count")) {
                        throw new IllegalStateException("Malformed mail WAL row: " + index);
                    }
                    UUID playerId = UUID.fromString(row.getString("playerId", ""));
                    String key = row.getString("key", "");
                    String itemB64 = row.getString("itemB64", "");
                    int count = row.getInt("count", 0);
                    DeliveryOutcome outcome = null;
                    if (row.contains("outcome")) {
                        outcome = DeliveryOutcome.valueOf(row.getString("outcome", ""));
                    }
                    if (key.isBlank() || itemB64.isBlank() || count < 1) {
                        throw new IllegalStateException("Invalid mail WAL row values: " + index);
                    }
                    byKey.put(
                            key, new RecordedDelivery(playerId, key, itemB64, count, outcome));
                }
            } catch (Exception ex) {
                broken = true;
                byKey.clear();
                logger.log(
                        Level.SEVERE,
                        "Raid mail WAL unreadable at "
                                + walFile
                                + "; refusing all mail sends until repaired",
                        ex);
            }
        }

        private boolean saveLocked() {
            Path tmpFile = walFile.resolveSibling(walFile.getFileName().toString() + ".tmp");
            try {
                Path parent = walFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.set("version", 1);
                int index = 0;
                for (RecordedDelivery delivery : byKey.values()) {
                    String base = "records." + index++;
                    yaml.set(base + ".key", delivery.idempotencyKey());
                    yaml.set(base + ".playerId", delivery.playerId().toString());
                    yaml.set(base + ".itemB64", delivery.itemB64());
                    yaml.set(base + ".count", delivery.count());
                    if (delivery.outcomeOrNull() != null) {
                        yaml.set(base + ".outcome", delivery.outcomeOrNull().name());
                    }
                }
                Files.writeString(tmpFile, yaml.saveToString(), StandardCharsets.UTF_8);
                try {
                    Files.move(
                            tmpFile,
                            walFile,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmpFile, walFile, StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } catch (IOException | RuntimeException ex) {
                logger.log(
                        Level.SEVERE,
                        "Failed saving raid mail WAL to " + walFile + "; treating as unavailable",
                        ex);
                return false;
            }
        }
    }

    private static boolean isCorePluginEnabled() {
        Plugin core = Bukkit.getPluginManager().getPlugin("FuguCore");
        return core != null && core.isEnabled();
    }

    private static final class CoreBridge {
        private CoreBridge() {}

        static DeliveryOutcome tryMail(
                UUID playerId,
                String idempotencyKey,
                String itemB64,
                int count,
                Logger logger) {
            dev.fugu.api.operation.OperationService operations =
                    service(dev.fugu.api.operation.OperationService.class);
            dev.fugu.contracts.control.ControlContext context = activeContext();
            if (operations == null || context == null) {
                logger.warning(
                        "Raid mailbox skipped (Core inactive); retaining item player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.CORE_UNAVAILABLE;
            }
            String payload =
                    "{\"id\":\"fugu:raid_loot\",\"count\":"
                            + Math.max(1, count)
                            + ",\"item_b64\":\""
                            + itemB64
                            + "\"}";
            dev.fugu.rewards.RewardDefinition definition =
                    new dev.fugu.rewards.RewardDefinition(
                            "raid_extract_overflow", 1, "fugu_coin", 0L, "item", payload);
            dev.fugu.api.operation.OperationService.OperationResult result;
            try {
                result =
                        new dev.fugu.rewards.RewardGrantService(operations)
                                .grant(
                                        new dev.fugu.contracts.ids.IdempotencyKey(idempotencyKey),
                                        new dev.fugu.contracts.ids.PlayerId(playerId.toString()),
                                        definition,
                                        context);
            } catch (RuntimeException | LinkageError ex) {
                logger.warning(
                        "Raid mailbox executeReward threw exception; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + ": "
                                + ex.getMessage());
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
            if (result == null) {
                logger.warning(
                        "Raid mailbox executeReward returned null; outcome unknown player="
                                + playerId
                                + " key="
                                + idempotencyKey);
                return DeliveryOutcome.OUTCOME_UNKNOWN;
            }
            DeliveryOutcome mapped = mapErrorCode(result.errorCode());
            if (mapped == DeliveryOutcome.OUTCOME_UNKNOWN) {
                logger.warning(
                        "Raid mailbox grant outcome unknown (COMMIT_UNKNOWN/INTERNAL) player="
                                + playerId
                                + " key="
                                + idempotencyKey);
            } else if (mapped == DeliveryOutcome.EXPLICIT_REJECTED) {
                logger.warning(
                        "Raid mailbox grant rejected; retaining item player="
                                + playerId
                                + " key="
                                + idempotencyKey
                                + " code="
                                + result.errorCode());
            }
            return mapped;
        }

        private static dev.fugu.contracts.control.ControlContext activeContext() {
            dev.fugu.api.control.ControlPlaneService plane =
                    service(dev.fugu.api.control.ControlPlaneService.class);
            if (plane == null
                    || plane.status().localState()
                            != dev.fugu.contracts.state.CoreLocalState.ACTIVE) {
                return null;
            }
            return plane.status().adoptedContext().orElse(null);
        }

        private static <T> T service(Class<T> type) {
            RegisteredServiceProvider<T> registration =
                    Bukkit.getServicesManager().getRegistration(type);
            return registration == null ? null : registration.getProvider();
        }
    }
}
