package dev.fugu.api.trader;

import dev.fugu.contracts.ids.PlayerId;
import java.time.Instant;
import java.util.Set;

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
}
