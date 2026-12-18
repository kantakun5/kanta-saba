package dev.fugu.api.trader;

import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.PlayerId;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Per-player, per-trader reputation and daily limits.
 *
 * <p>Period ids use the 02:00 Asia/Tokyo day key, matching trader restock.
 */
public interface TraderStateService {
    /** Reserved counter key for today's sell-reputation grant count. */
    String SALE_REP_KEY = "@sale-rep";

    /** Empty state when the player has never traded with this trader. */
    State get(PlayerId playerId, String traderId);

    /** Adds reputation (delta may be positive; negative is clamped at zero). Returns the new total. */
    int addReputation(PlayerId playerId, String traderId, int delta, Instant nowUtc);

    /**
     * Marks today's delivery complete. Returns false when the same period and order are already
     * complete, so the caller must not pay twice.
     */
    boolean completeDelivery(
            PlayerId playerId,
            String traderId,
            String periodId,
            String orderKey,
            Instant nowUtc);

    /** Number of this item bought today for this trader. */
    int purchased(PlayerId playerId, String traderId, String itemKey, String periodId);

    /**
     * Atomically increments the purchase count when it is below {@code limit}. Returns false when
     * the player already reached the limit or {@code limit <= 0}.
     */
    boolean tryRecordPurchase(
            PlayerId playerId,
            String traderId,
            String itemKey,
            String periodId,
            int limit,
            Instant nowUtc);

    /** Admin/testing reset: removes reputation, delivery, and purchase counters for this trader. */
    void reset(PlayerId playerId, String traderId);

    /** Number of sell-reputation grants used today for this trader. */
    default int saleRepCount(PlayerId playerId, String traderId, String periodId) {
        return purchased(playerId, traderId, SALE_REP_KEY, periodId);
    }

    /**
     * Atomically records one sell-reputation grant when today's count is below {@code limit}.
     * The counter is separate from per-item purchase counts.
     */
    default boolean tryRecordSaleRep(
            PlayerId playerId,
            String traderId,
            String periodId,
            int limit,
            Instant nowUtc) {
        return tryRecordPurchase(playerId, traderId, SALE_REP_KEY, periodId, limit, nowUtc);
    }

    /** Whether this player has visited and unlocked remote access to {@code traderId}. */
    default boolean isUnlocked(PlayerId playerId, String traderId) {
        return false;
    }

    /** All trader ids unlocked by this player. */
    default Set<String> unlockedTraders(PlayerId playerId) {
        return Set.of();
    }

    /** Unlocks this trader for the player. Returns true on first unlock, false if already unlocked. */
    default boolean unlockTrader(PlayerId playerId, String traderId, Instant nowUtc) {
        return false;
    }

    /** Total units of {@code itemKey} reserved/bought globally from {@code traderId} in {@code periodId}. */
    default int globalUsed(String traderId, String itemKey, String periodId) {
        return 0;
    }

    /**
     * Atomically reserves 1 unit of global stock when {@code used < maxStock}. Returns false when
     * {@code maxStock <= 0} or global stock is exhausted.
     */
    default boolean tryReserveGlobalStock(
            String traderId, String itemKey, String periodId, int maxStock, Instant nowUtc) {
        return maxStock > 0;
    }

    /** Rolls back 1 unit of global stock (decrements only when {@code used > 0}). */
    default void releaseGlobalStock(
            String traderId, String itemKey, String periodId, Instant nowUtc) {}

    /**
     * Clears global stock counters for {@code periodId}. If {@code traderId} is null or blank,
     * clears all traders for that period.
     */
    default void resetGlobalStock(String traderId, String periodId) {}

    /** Rolls back 1 unit of per-player purchase count (decrements only when {@code count > 0}). */
    default void releasePurchase(
            PlayerId playerId, String traderId, String itemKey, String periodId, Instant nowUtc) {}

    // ---------------------------------------------------------------------------------------------
    // B-238 async shop-view / encounter-unlock API (design §3.6)
    //
    // All four methods are default-throwing so out-of-scope test doubles keep compiling; the Core
    // implementation answers them from the single-writer queue without ever blocking the main
    // thread. Callers re-check (playerUuid, connectionEpoch, openEpoch, latestRequestSeq,
    // catalogGeneration, dailyPeriodKey) before applying a snapshot (design §5.3).
    // ---------------------------------------------------------------------------------------------

    /** Loads one consistent shop-view snapshot: unlocks, per-trader state, and daily counters. */
    default CompletableFuture<ShopViewSnapshot> loadShopViewSnapshotAsync(
            PlayerId playerId,
            String periodKey,
            Set<String> traderIds,
            Map<String, Set<String>> itemKeysByTrader,
            long requestSeq,
            long catalogGeneration) {
        throw new UnsupportedOperationException("loadShopViewSnapshotAsync");
    }

    /** Asynchronous {@link #isUnlocked} backed by the Core reader. */
    default CompletableFuture<Boolean> isUnlockedAsync(PlayerId playerId, String traderId) {
        throw new UnsupportedOperationException("isUnlockedAsync");
    }

    /**
     * Face-to-face unlock in one Core TX (design §3.6/§5.2): re-verifies the connection epoch and
     * the NPC authority mirror at TX begin, separates NEWLY from ALREADY unlocked by changed-row
     * count, and appends the V15 encounter result in the same transaction.
     */
    default CompletableFuture<UnlockTraderResult> unlockTraderAsync(UnlockTraderRequest req) {
        throw new UnsupportedOperationException("unlockTraderAsync");
    }

    /**
     * Principal-verified variant of {@link #unlockTraderAsync(UnlockTraderRequest)}: only the
     * registered {@code FuguVillagerBridge} principal may commit a face-to-face unlock. The
     * default delegates to the legacy no-handle entry point so existing test doubles keep
     * compiling; the Core implementation overrides it with a fail-closed owner check.
     */
    default CompletableFuture<UnlockTraderResult> unlockTraderAsync(
            PrincipalHandle principal, UnlockTraderRequest req) {
        Objects.requireNonNull(principal, "principal");
        return unlockTraderAsync(req);
    }

    /**
     * Read-only encounter recovery: returns the durable V15 encounter result for {@code encounterId}
     * only when the stored fingerprint matches. Unlock state alone never reconstructs an outcome.
     */
    default CompletableFuture<Optional<EncounterCoreResult>> findEncounterResultAsync(
            String encounterId, String expectedRequestFingerprintSha256) {
        throw new UnsupportedOperationException("findEncounterResultAsync");
    }

    record State(
            int reputation,
            String deliveryPeriod,
            String deliveryKey,
            String deliveryCompletedAtUtc) {
        public boolean deliveryCompleted(String periodId, String orderKey) {
            return deliveryCompletedAtUtc != null
                    && periodId != null
                    && periodId.equals(deliveryPeriod)
                    && orderKey != null
                    && orderKey.equals(deliveryKey);
        }
    }

    /**
     * Consistent read snapshot for one shop open (design §3.6). Counter maps are keyed by {@code
     * traderId + "|" + itemKey}; accessors below hide that encoding from callers.
     */
    record ShopViewSnapshot(
            PlayerId playerId,
            String periodKey,
            long requestSeq,
            long catalogGeneration,
            Set<String> unlockedTraderIds,
            Map<String, State> stateByTraderId,
            Map<String, Integer> purchasedByTraderItemKey,
            Map<String, Integer> globalUsedByTraderItemKey) {

        public ShopViewSnapshot {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(periodKey, "periodKey");
            unlockedTraderIds = unlockedTraderIds == null ? Set.of() : Set.copyOf(unlockedTraderIds);
            stateByTraderId = stateByTraderId == null ? Map.of() : Map.copyOf(stateByTraderId);
            purchasedByTraderItemKey =
                    purchasedByTraderItemKey == null ? Map.of() : Map.copyOf(purchasedByTraderItemKey);
            globalUsedByTraderItemKey =
                    globalUsedByTraderItemKey == null ? Map.of() : Map.copyOf(globalUsedByTraderItemKey);
        }

        public boolean isUnlocked(String traderId) {
            return traderId != null && unlockedTraderIds.contains(traderId);
        }

        public State stateOrEmpty(String traderId) {
            State state = traderId == null ? null : stateByTraderId.get(traderId);
            return state != null ? state : new State(0, null, null, null);
        }

        public int purchasedCount(String traderId, String itemKey) {
            return purchasedByTraderItemKey.getOrDefault(traderId + "|" + itemKey, 0);
        }

        public int globalUsedCount(String traderId, String itemKey) {
            return globalUsedByTraderItemKey.getOrDefault(traderId + "|" + itemKey, 0);
        }
    }

    /**
     * Face-unlock request (design §3.6). The fingerprint binds distance (&lt;= 6.0m), survival, and
     * same-world facts sampled on the main thread at encounter time; Core re-verifies the
     * connection epoch and NPC registry generation at TX begin.
     */
    record UnlockTraderRequest(
            String encounterId,
            PlayerId playerId,
            String traderId,
            String npcEntityUuid,
            long npcRegGen,
            long connectionEpoch,
            String requestFingerprintSha256) {

        public UnlockTraderRequest {
            encounterId = requireText(encounterId, "encounterId");
            Objects.requireNonNull(playerId, "playerId");
            traderId = requireText(traderId, "traderId");
            npcEntityUuid = requireText(npcEntityUuid, "npcEntityUuid");
            if (npcRegGen < 0L) {
                throw new IllegalArgumentException("npcRegGen must be >= 0");
            }
            if (connectionEpoch < 0L) {
                throw new IllegalArgumentException("connectionEpoch must be >= 0");
            }
            requestFingerprintSha256 =
                    requireText(requestFingerprintSha256, "requestFingerprintSha256");
        }

        private static String requireText(String value, String field) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(field + " must not be blank");
            }
            return value;
        }
    }

    /** Durable first-encounter outcome (V15 {@code trader_npc_encounter_results.outcome}). */
    enum EncounterOutcome {
        NEWLY_UNLOCKED,
        ALREADY_UNLOCKED,
        REJECTED_STALE_PRECONDITION
    }

    /**
     * Unlock verdict. A durable {@code REJECTED_STALE_PRECONDITION} is still an {@code OK} Core
     * result (the rejection itself was committed); only fingerprint conflicts and lookup failures
     * carry a non-OK error code with a null outcome.
     */
    record UnlockTraderResult(
            FuguErrorCode errorCode, String encounterId, EncounterOutcome outcomeOrNull) {

        public UnlockTraderResult {
            Objects.requireNonNull(errorCode, "errorCode");
            Objects.requireNonNull(encounterId, "encounterId");
            if (errorCode.isOk() && outcomeOrNull == null) {
                throw new IllegalArgumentException("successful unlock must carry an outcome");
            }
            if (!errorCode.isOk() && outcomeOrNull != null) {
                throw new IllegalArgumentException("failed unlock must not carry an outcome");
            }
        }

        public static UnlockTraderResult ok(String encounterId, EncounterOutcome outcome) {
            Objects.requireNonNull(outcome, "outcome");
            return new UnlockTraderResult(FuguErrorCode.OK, encounterId, outcome);
        }

        public static UnlockTraderResult conflict(String encounterId) {
            return new UnlockTraderResult(FuguErrorCode.IDEMPOTENCY_CONFLICT, encounterId, null);
        }

        public boolean newlyUnlocked() {
            return outcomeOrNull == EncounterOutcome.NEWLY_UNLOCKED;
        }

        public boolean alreadyUnlocked() {
            return outcomeOrNull == EncounterOutcome.ALREADY_UNLOCKED;
        }
    }

    /** Durable encounter row (V15), returned only by {@link #findEncounterResultAsync}. */
    record EncounterCoreResult(
            String encounterId,
            String playerId,
            String traderId,
            String npcEntityUuid,
            long npcRegGen,
            long connectionEpoch,
            String requestFingerprintSha256,
            EncounterOutcome outcome,
            String recordedAtUtc) {

        public EncounterCoreResult {
            encounterId = requireText(encounterId, "encounterId");
            playerId = requireText(playerId, "playerId");
            traderId = requireText(traderId, "traderId");
            npcEntityUuid = requireText(npcEntityUuid, "npcEntityUuid");
            requestFingerprintSha256 = requireText(requestFingerprintSha256, "requestFingerprintSha256");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(recordedAtUtc, "recordedAtUtc");
        }

        private static String requireText(String value, String field) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(field + " must not be blank");
            }
            return value;
        }
    }

    /**
     * Core mirror of one authoritative NPC registry row (design §3.1 item 5), synced by {@code
     * FuguVillagerBridge} through {@code OperationAuthorizationService.syncNpcAuthority}.
     * {@code active == false} marks a deregistration and is accepted with the last known UUID.
     */
    record CoreNpcAuthority(String traderId, String npcEntityUuid, long regGen, boolean active) {

        public CoreNpcAuthority {
            if (traderId == null || traderId.isBlank()) {
                throw new IllegalArgumentException("traderId must not be blank");
            }
            Objects.requireNonNull(npcEntityUuid, "npcEntityUuid");
            if (active && npcEntityUuid.isBlank()) {
                throw new IllegalArgumentException("active authority must carry an npcEntityUuid");
            }
            if (regGen < 0L) {
                throw new IllegalArgumentException("regGen must be >= 0");
            }
        }
    }
}
