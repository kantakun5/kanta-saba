package dev.fugu.raid;

import dev.fugu.raid.RaidMailboxFallback.DeliveryOutcome;
import dev.fugu.raid.RaidRecoveryStore.StoredPendingItem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.inventory.ItemStack;

/**
 * Pure-Java crash-atomic reconciliation engine (R3-P0-02 + R4-P0-02 + R4-P1-01).
 *
 * <p>Consults the player PDC {@link ClaimLedger} before replaying or inserting to guarantee
 * at-most-once inventory grants across crash boundaries, replays the exact stored idempotency
 * key and payload to the mail gateway before attempting {@code addItem()}, flushes playerdata via
 * {@link StateFlusher} before removing/advancing queue entries, retains {@code CORRUPT_PAYLOAD}
 * entries without silent loss, and abolishes non-atomic ground drops.
 *
 * <p>B-230 §3.3 outcome-unknown resolution: a previously unknown entry is resolved only by an
 * authoritative same-key check. A confirmed success ({@code DELIVERED} replay or
 * {@link InquiryOutcome#COMMITTED}) is dropped without any inventory return. Only an explicit
 * rejection / confirmed non-payment that excludes a delayed success clears the unknown flag and
 * proceeds to inventory. If the outcome still cannot be determined, the entry is retained with
 * the same key and payload (never reissued under a new id) and counted in
 * {@link ReconcileResult#retainedUnknownCount()} so the caller can notify the player.
 */
public final class RaidRecoveryReconciler {
    private RaidRecoveryReconciler() {}

    public enum PutStatus {
        ADDED_ALL,
        PARTIAL,
        NO_SPACE,
        CORRUPT_PAYLOAD
    }

    @FunctionalInterface
    public interface MailReplayGateway {
        DeliveryOutcome send(String idempotencyKey, String itemB64, int count);
    }

    /** Authoritative same-key outcome verdicts for previously unknown deliveries. */
    public enum InquiryOutcome {
        /** Core confirms the original grant committed; never return to inventory. */
        COMMITTED,
        /** Core confirms no grant exists for this key (delayed success excluded); inventory return is allowed. */
        NOT_COMMITTED_CONFIRMED,
        /** Inquiry failed or is inconclusive; retain the unknown entry unchanged. */
        UNKNOWN
    }

    /**
     * Authoritative inquiry for the original operation identified by the exact stored
     * idempotency key. Implementations must be read-only: an inquiry must never mint a new
     * operation id or reissue payment/delivery under a different key.
     */
    @FunctionalInterface
    public interface OutcomeInquirer {
        InquiryOutcome inquire(String idempotencyKey, String itemB64, int count);
    }

    public record PutResult(
            PutStatus status, int addedAmount, StoredPendingItem remainderOrNull) {
        public PutResult {
            Objects.requireNonNull(status, "status");
            if (addedAmount < 0) {
                throw new IllegalArgumentException("addedAmount must be >= 0");
            }
        }

        public static PutResult addedAll(int addedAmount) {
            return new PutResult(PutStatus.ADDED_ALL, Math.max(0, addedAmount), null);
        }

        public static PutResult partial(int addedAmount, StoredPendingItem remainder) {
            return new PutResult(
                    PutStatus.PARTIAL,
                    Math.max(0, addedAmount),
                    Objects.requireNonNull(remainder, "remainder"));
        }

        public static PutResult noSpace() {
            return new PutResult(PutStatus.NO_SPACE, 0, null);
        }

        public static PutResult corrupt() {
            return new PutResult(PutStatus.CORRUPT_PAYLOAD, 0, null);
        }
    }

    @FunctionalInterface
    public interface InventoryPutHandler {
        PutResult tryPut(StoredPendingItem item);
    }

    public interface ClaimLedger {
        int claimedAmount(String idempotencyKey);

        void recordClaimed(String idempotencyKey, int addedAmount);
    }

    @FunctionalInterface
    public interface StateFlusher {
        boolean flush();
    }

    @FunctionalInterface
    public interface CountAdjuster {
        String adjustCount(String itemB64, int newCount);
    }

    public record ReconcileResult(
            List<StoredPendingItem> remainingItems,
            int deliveredByMailCount,
            int addedToInventoryCount,
            int retainedUnknownCount,
            int corruptCount) {
        public ReconcileResult {
            remainingItems = remainingItems == null ? List.of() : List.copyOf(remainingItems);
        }

        /** True when at least one entry stays outcome-unknown and must be surfaced to the player. */
        public boolean hasRetainedUnknown() {
            return retainedUnknownCount > 0;
        }

        /**
         * True when the caller should notify the player: retained unknowns (delivery outcome
         * still unresolved) or corrupt payloads (manual/admin follow-up required).
         */
        public boolean requiresPlayerNotification() {
            return retainedUnknownCount > 0 || corruptCount > 0;
        }
    }

    public static String nextRemainderKey(String currentKey, int nextRemSeq) {
        if (currentKey == null || currentKey.isBlank()) {
            return "raid:p4:unknown:rem" + nextRemSeq;
        }
        int idx = currentKey.lastIndexOf(":rem");
        if (idx >= 0 && idx + 4 < currentKey.length()) {
            String suffix = currentKey.substring(idx + 4);
            boolean allDigits = !suffix.isEmpty();
            for (int i = 0; i < suffix.length(); i++) {
                if (!Character.isDigit(suffix.charAt(i))) {
                    allDigits = false;
                    break;
                }
            }
            if (allDigits) {
                return currentKey.substring(0, idx) + ":rem" + nextRemSeq;
            }
        }
        return currentKey + ":rem" + nextRemSeq;
    }

    private static final Logger DEFAULT_LOGGER =
            Logger.getLogger(RaidRecoveryReconciler.class.getName());

    /**
     * Original entry point. No authoritative inquirer is available, so a previously unknown
     * entry is resolved by the same-key replay alone: {@code DELIVERED} drops it, an explicit
     * rejection clears the unknown flag for inventory return (delayed success excluded by the
     * same-key explicit rejection, B-230 §3.3), and {@code CORE_UNAVAILABLE} /
     * {@code OUTCOME_UNKNOWN} retain it unchanged.
     */
    public static ReconcileResult reconcile(
            List<StoredPendingItem> pendingItems,
            MailReplayGateway replay,
            InventoryPutHandler inventoryPut,
            ClaimLedger claimLedger,
            StateFlusher stateFlusher,
            CountAdjuster countAdjuster) {
        return reconcile(
                pendingItems, replay, inventoryPut, claimLedger, stateFlusher, countAdjuster, null);
    }

    /**
     * Reconcile with an authoritative same-key inquirer. When {@code inquirer} is non-null its
     * verdict wins over the replay classification for unknown entries: {@code COMMITTED} drops
     * without inventory return, {@code NOT_COMMITTED_CONFIRMED} allows inventory return, and
     * {@code UNKNOWN} (inquiry failure) retains the entry with the same key/payload.
     */
    public static ReconcileResult reconcile(
            List<StoredPendingItem> pendingItems,
            MailReplayGateway replay,
            InventoryPutHandler inventoryPut,
            ClaimLedger claimLedger,
            StateFlusher stateFlusher,
            CountAdjuster countAdjuster,
            OutcomeInquirer inquirer) {
        return reconcile(
                pendingItems,
                replay,
                inventoryPut,
                claimLedger,
                stateFlusher,
                countAdjuster,
                inquirer,
                DEFAULT_LOGGER);
    }

    public static ReconcileResult reconcile(
            List<StoredPendingItem> pendingItems,
            MailReplayGateway replay,
            InventoryPutHandler inventoryPut,
            ClaimLedger claimLedger,
            StateFlusher stateFlusher,
            CountAdjuster countAdjuster,
            OutcomeInquirer inquirer,
            Logger logger) {
        Objects.requireNonNull(replay, "replay");
        Objects.requireNonNull(inventoryPut, "inventoryPut");
        Objects.requireNonNull(claimLedger, "claimLedger");
        Objects.requireNonNull(stateFlusher, "stateFlusher");
        Objects.requireNonNull(countAdjuster, "countAdjuster");
        Logger log = logger == null ? DEFAULT_LOGGER : logger;
        if (pendingItems == null || pendingItems.isEmpty()) {
            return new ReconcileResult(List.of(), 0, 0, 0, 0);
        }

        List<StoredPendingItem> remaining = new ArrayList<>();
        int deliveredByMail = 0;
        int addedToInventory = 0;
        int retainedUnknown = 0;
        int corruptCount = 0;

        for (StoredPendingItem item : pendingItems) {
            if (item == null) {
                continue;
            }

            // Crash-Atomic check: if playerdata already committed this key to PDC+inventory,
            // never replay mail or re-run inventoryPut.
            int priorClaimed = claimLedger.claimedAmount(item.idempotencyKey());
            if (priorClaimed > 0) {
                if (priorClaimed >= item.count()) {
                    if (!safeFlush(stateFlusher, log)) {
                        remaining.add(item);
                        continue;
                    }
                    addedToInventory++;
                    continue;
                }
                int remCount = item.count() - priorClaimed;
                String remB64;
                try {
                    remB64 = countAdjuster.adjustCount(item.itemB64(), remCount);
                } catch (RuntimeException | LinkageError ex) {
                    log.log(
                            Level.WARNING,
                            "Count adjustment threw for key=" + item.idempotencyKey() + "; retaining entry",
                            ex);
                    remB64 = null;
                }
                if (remB64 == null || remB64.isBlank()) {
                    corruptCount++;
                    remaining.add(item);
                    continue;
                }
                if (!safeFlush(stateFlusher, log)) {
                    remaining.add(item);
                    continue;
                }
                int nextSeq = item.remSeq() + 1;
                String nextKey = nextRemainderKey(item.idempotencyKey(), nextSeq);
                remaining.add(
                        new StoredPendingItem(
                                nextKey,
                                remB64,
                                remCount,
                                false,
                                item.overworld(),
                                nextSeq));
                continue;
            }

            DeliveryOutcome outcome;
            try {
                outcome = replay.send(item.idempotencyKey(), item.itemB64(), item.count());
            } catch (RuntimeException | LinkageError ex) {
                log.log(
                        Level.WARNING,
                        "Mail replay threw for key="
                                + item.idempotencyKey()
                                + "; treating outcome as unknown",
                        ex);
                outcome = DeliveryOutcome.OUTCOME_UNKNOWN;
            }
            if (outcome == null) {
                outcome = DeliveryOutcome.OUTCOME_UNKNOWN;
            }

            if (outcome == DeliveryOutcome.DELIVERED) {
                deliveredByMail++;
                continue;
            }

            // B-230 §3.3: resolve unknown outcomes by authoritative same-key check only.
            // Success confirmed -> never inventory-return. Explicit rejection / confirmed
            // non-payment (delayed success excluded) -> inventory return with the same key.
            // Still unknown -> retain unchanged (same key/payload, unknown=true) and count it
            // for caller notification; never reissue under a new id.
            if (inquirer != null && (item.outcomeUnknown() || outcome == DeliveryOutcome.OUTCOME_UNKNOWN)) {
                InquiryOutcome inquiry;
                try {
                    inquiry =
                            inquirer.inquire(item.idempotencyKey(), item.itemB64(), item.count());
                } catch (RuntimeException | LinkageError ex) {
                    log.log(
                            Level.WARNING,
                            "Authoritative outcome inquiry threw for key="
                                    + item.idempotencyKey()
                                    + "; retaining unknown entry",
                            ex);
                    inquiry = InquiryOutcome.UNKNOWN;
                }
                if (inquiry == null) {
                    inquiry = InquiryOutcome.UNKNOWN;
                }
                if (inquiry == InquiryOutcome.COMMITTED) {
                    deliveredByMail++;
                    continue;
                }
                if (inquiry == InquiryOutcome.UNKNOWN) {
                    remaining.add(retainedUnknownItem(item));
                    retainedUnknown++;
                    continue;
                }
                // NOT_COMMITTED_CONFIRMED: fall through to inventory return below.
            } else if (item.outcomeUnknown()) {
                if (outcome != DeliveryOutcome.EXPLICIT_REJECTED) {
                    remaining.add(retainedUnknownItem(item));
                    retainedUnknown++;
                    continue;
                }
                // Same-key explicit rejection: delayed success excluded -> inventory return.
            } else if (outcome == DeliveryOutcome.OUTCOME_UNKNOWN) {
                remaining.add(retainedUnknownItem(item));
                retainedUnknown++;
                continue;
            }

            // Guaranteed uncommitted: known-uncommitted entry, same-key explicit rejection of a
            // previously unknown entry, or authoritative NOT_COMMITTED_CONFIRMED.
            StoredPendingItem resolvedUncommitted =
                    new StoredPendingItem(
                            item.idempotencyKey(),
                            item.itemB64(),
                            item.count(),
                            false,
                            item.overworld(),
                            item.remSeq());
            PutResult put;
            try {
                put = inventoryPut.tryPut(resolvedUncommitted);
            } catch (RuntimeException | LinkageError ex) {
                log.log(
                        Level.WARNING,
                        "Inventory put threw for key="
                                + resolvedUncommitted.idempotencyKey()
                                + "; retaining entry",
                        ex);
                put = null;
            }
            if (put == null) {
                remaining.add(resolvedUncommitted);
                continue;
            }
            switch (put.status()) {
                case CORRUPT_PAYLOAD -> {
                    corruptCount++;
                    remaining.add(resolvedUncommitted);
                }
                case NO_SPACE -> remaining.add(resolvedUncommitted);
                case ADDED_ALL -> {
                    int added =
                            put.addedAmount() > 0
                                    ? put.addedAmount()
                                    : resolvedUncommitted.count();
                    claimLedger.recordClaimed(resolvedUncommitted.idempotencyKey(), added);
                    if (safeFlush(stateFlusher, log)) {
                        addedToInventory++;
                    } else {
                        remaining.add(resolvedUncommitted);
                    }
                }
                case PARTIAL -> {
                    int added = put.addedAmount();
                    StoredPendingItem rem = put.remainderOrNull();
                    if (added <= 0) {
                        remaining.add(resolvedUncommitted);
                    } else if (rem == null || rem.count() <= 0) {
                        claimLedger.recordClaimed(resolvedUncommitted.idempotencyKey(), added);
                        if (safeFlush(stateFlusher, log)) {
                            addedToInventory++;
                        } else {
                            remaining.add(resolvedUncommitted);
                        }
                    } else {
                        claimLedger.recordClaimed(resolvedUncommitted.idempotencyKey(), added);
                        if (safeFlush(stateFlusher, log)) {
                            int nextSeq = resolvedUncommitted.remSeq() + 1;
                            String nextKey =
                                    nextRemainderKey(resolvedUncommitted.idempotencyKey(), nextSeq);
                            remaining.add(
                                    new StoredPendingItem(
                                            nextKey,
                                            rem.itemB64(),
                                            rem.count(),
                                            false,
                                            resolvedUncommitted.overworld(),
                                            nextSeq));
                        } else {
                            remaining.add(resolvedUncommitted);
                        }
                    }
                }
            }
        }

        return new ReconcileResult(
                remaining, deliveredByMail, addedToInventory, retainedUnknown, corruptCount);
    }

    /** Same key/payload/count with the unknown flag set; never a freshly minted id. */
    private static StoredPendingItem retainedUnknownItem(StoredPendingItem item) {
        return new StoredPendingItem(
                item.idempotencyKey(),
                item.itemB64(),
                item.count(),
                true,
                item.overworld(),
                item.remSeq());
    }

    private static boolean safeFlush(StateFlusher stateFlusher, Logger log) {
        try {
            return stateFlusher.flush();
        } catch (RuntimeException | LinkageError ex) {
            log.log(Level.WARNING, "State flush threw; treating as not flushed", ex);
            return false;
        }
    }

    // --------------------------------------------------------------------------------------------------------
    // B-230 §3.3 timeout retention plan (shared by online/offline settlement; L6 wiring point)
    // --------------------------------------------------------------------------------------------------------

    /**
     * One retention candidate unit group. {@code retentionEligible} units (raid loot and
     * temporarily held boss tomes alike) enter the {@code floor(total * keepRatio)} draw;
     * non-eligible units (self-owned gear) are always kept in full and never enter the draw.
     */
    public record RetentionUnit(String retentionKey, int amount, boolean retentionEligible) {
        public RetentionUnit {
            Objects.requireNonNull(retentionKey, "retentionKey");
            if (retentionKey.isBlank()) {
                throw new IllegalArgumentException("retentionKey must not be blank");
            }
            if (amount < 0) {
                throw new IllegalArgumentException("amount must be >= 0");
            }
        }
    }

    /**
     * Durable-once timeout retention decision. {@code keptByKey} holds the kept amount per
     * retention key (eligible subset after the draw plus every non-eligible unit). Persist the
     * whole plan (via the caller's recovery store) before applying any settlement effect: on
     * re-entry the stored plan must be reused verbatim instead of re-drawing.
     */
    public record TimeoutRetentionPlan(
            String settlementId,
            Map<String, Integer> keptByKey,
            int totalEligibleUnits,
            int keptEligibleUnits,
            int lostEligibleUnits) {
        public TimeoutRetentionPlan {
            Objects.requireNonNull(settlementId, "settlementId");
            if (settlementId.isBlank()) {
                throw new IllegalArgumentException("settlementId must not be blank");
            }
            keptByKey = keptByKey == null ? Map.of() : Map.copyOf(keptByKey);
            if (totalEligibleUnits < 0 || keptEligibleUnits < 0 || lostEligibleUnits < 0) {
                throw new IllegalArgumentException("eligible unit counts must be >= 0");
            }
        }

        public int keptFor(String retentionKey) {
            return keptByKey.getOrDefault(retentionKey, 0);
        }
    }

    /**
     * Durable store for {@link TimeoutRetentionPlan}s, keyed by settlement id. Implementations
     * must persist before returning {@code true} from {@link #saveIfAbsent}; {@code false} means
     * a plan already exists (or persistence failed) and the caller must re-read via
     * {@link #find} instead of applying a freshly drawn plan.
     */
    public interface RetentionDecisionStore {
        Optional<TimeoutRetentionPlan> find(String settlementId);

        boolean saveIfAbsent(TimeoutRetentionPlan plan);
    }

    /** Process-local store for tests/fallbacks. NOT durable across restarts; do not use in prod. */
    public static final class InMemoryRetentionDecisionStore implements RetentionDecisionStore {
        private final ConcurrentHashMap<String, TimeoutRetentionPlan> plans = new ConcurrentHashMap<>();

        @Override
        public Optional<TimeoutRetentionPlan> find(String settlementId) {
            Objects.requireNonNull(settlementId, "settlementId");
            return Optional.ofNullable(plans.get(settlementId));
        }

        @Override
        public boolean saveIfAbsent(TimeoutRetentionPlan plan) {
            Objects.requireNonNull(plan, "plan");
            return plans.putIfAbsent(plan.settlementId(), plan) == null;
        }
    }

    /** Deterministic settlement id for one timeout/stop settlement of one player in one run. */
    public static String buildTimeoutSettlementId(String runId, UUID playerId, String reason) {
        String effectiveRun = runId == null || runId.isBlank() ? "unknown" : runId.trim();
        String effectivePlayer = playerId == null ? "unknown" : playerId.toString();
        String effectiveReason = reason == null || reason.isBlank() ? "timeout" : reason.trim();
        return "raid:timeout:" + effectiveRun + ":" + effectivePlayer + ":" + effectiveReason;
    }

    /**
     * Draws the timeout retention plan. Uses the exact same unit-level
     * {@code floor(totalEligible * keepRatio)} uniform-without-replacement rule as
     * {@link RaidLootSettlement#splitForTimeout} so online and offline/no-longer-present
     * participants settle under one identical rule. Boss tomes held in run custody participate
     * simply by being passed with {@code retentionEligible=true}.
     */
    public static TimeoutRetentionPlan planTimeoutRetention(
            String settlementId, List<RetentionUnit> units, double keepRatio, Random random) {
        Objects.requireNonNull(settlementId, "settlementId");
        Objects.requireNonNull(units, "units");
        Objects.requireNonNull(random, "random");

        List<RaidLootSettlement.LootSlot> eligibleSlots = new ArrayList<>();
        Map<Integer, String> keyBySlotIndex = new LinkedHashMap<>();
        Map<String, Integer> kept = new LinkedHashMap<>();
        for (int i = 0; i < units.size(); i++) {
            RetentionUnit unit = units.get(i);
            if (unit == null || unit.amount() <= 0) {
                continue;
            }
            if (unit.retentionEligible()) {
                eligibleSlots.add(new RaidLootSettlement.LootSlot(i, unit.amount()));
                keyBySlotIndex.put(i, unit.retentionKey());
            } else {
                kept.merge(unit.retentionKey(), unit.amount(), Integer::sum);
            }
        }
        RaidLootSettlement.TimeoutSplit split =
                RaidLootSettlement.splitForTimeout(eligibleSlots, keepRatio, random);
        for (Map.Entry<Integer, Integer> entry : split.keptBySlot().entrySet()) {
            String key = keyBySlotIndex.get(entry.getKey());
            if (key != null && entry.getValue() > 0) {
                kept.merge(key, entry.getValue(), Integer::sum);
            }
        }
        return new TimeoutRetentionPlan(
                settlementId, kept, split.totalUnits(), split.keptUnits(), split.lostUnits());
    }

    /** Convenience overload deriving the settlement id from run/player/reason. */
    public static TimeoutRetentionPlan planTimeoutRetention(
            String runId,
            UUID playerId,
            String reason,
            List<RetentionUnit> units,
            double keepRatio,
            Random random) {
        return planTimeoutRetention(
                buildTimeoutSettlementId(runId, playerId, reason), units, keepRatio, random);
    }

    /**
     * Draw-once variant: returns the durably stored plan when one exists (no re-draw on
     * re-login/restart), otherwise draws, persists, and returns the new plan. Throws
     * {@link IllegalStateException} when the plan can neither be stored nor re-read, in which
     * case the caller must abort settlement instead of applying an undurable draw.
     */
    public static TimeoutRetentionPlan planTimeoutRetentionOnce(
            String settlementId,
            List<RetentionUnit> units,
            double keepRatio,
            Random random,
            RetentionDecisionStore store) {
        Objects.requireNonNull(store, "store");
        Objects.requireNonNull(settlementId, "settlementId");
        Optional<TimeoutRetentionPlan> existing = store.find(settlementId);
        if (existing.isPresent()) {
            return existing.get();
        }
        TimeoutRetentionPlan drawn = planTimeoutRetention(settlementId, units, keepRatio, random);
        if (store.saveIfAbsent(drawn)) {
            return drawn;
        }
        Optional<TimeoutRetentionPlan> raced = store.find(settlementId);
        if (raced.isPresent()) {
            return raced.get();
        }
        throw new IllegalStateException(
                "Timeout retention plan could not be persisted for settlement "
                        + settlementId
                        + "; settle must abort instead of applying an undurable draw");
    }

    /**
     * Clears raid loot tags from a recovered item stack via
     * {@link RaidLootTag#clearToVanilla(ItemStack)}, normalizing clean P5 treasure to pure vanilla
     * while preserving custom metadata on player-owned gear (P0-01).
     */
    public static boolean clearRecoveredLoot(ItemStack stack) {
        return RaidLootTag.clearToVanilla(stack);
    }

    /**
     * Adjusts {@code stack} to {@code count} and clears raid loot tags via
     * {@link RaidLootTag#clearToVanilla(ItemStack)} whenever the recovered item is raid loot
     * ({@code !overworldSelfGear}) or still carries raid tags.
     */
    public static ItemStack prepareRecoveredStack(
            ItemStack stack, int count, boolean overworldSelfGear) {
        if (stack == null || stack.getType().isAir() || count < 1) {
            return null;
        }
        stack.setAmount(count);
        if (!overworldSelfGear || RaidLootTag.isRaidLoot(stack)) {
            RaidLootTag.clearToVanilla(stack);
        }
        return stack;
    }
}
