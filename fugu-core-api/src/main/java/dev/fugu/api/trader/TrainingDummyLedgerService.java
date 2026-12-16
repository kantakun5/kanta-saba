package dev.fugu.api.trader;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Placed training-dummy ledger SPI (B-238 design §2.1 source 1).
 *
 * <p>Implemented by {@code FuguCombat}'s {@code TrainingDummyPlacementStore} and registered in the
 * Bukkit {@code ServicesManager}. The villager-bridge coordinator reads placed origins through
 * this interface only; service absence or ledger abnormality fails the purchase closed. All
 * ledger writes happen on the combat plugin's dedicated async worker — this read SPI never waits
 * on SQLite from the main thread.
 */
public interface TrainingDummyLedgerService {

    /**
     * Returns every placed dummy origin for the player ({@code PLACING}/{@code ACTIVE}/{@code
     * REMOVING}, loaded and unloaded chunks) plus the backfill-completion gate. While the backfill
     * scan is unverified, or while any {@code PLACING}/{@code REMOVING} row is unconfirmed, callers
     * must treat the ownership union as over the limit.
     */
    default CompletableFuture<PlacedDummySnapshot> inspectPlacedDummyOriginsAsync(UUID playerUuid) {
        throw new UnsupportedOperationException("inspectPlacedDummyOriginsAsync");
    }

    /**
     * Ledger snapshot for one player. {@code activeOriginKeys} includes pending-transition rows so
     * an in-flight placement/removal can never be double-counted as free capacity.
     */
    record PlacedDummySnapshot(
            boolean backfillComplete, boolean hasPendingTransition, Set<String> activeOriginKeys) {

        public PlacedDummySnapshot {
            activeOriginKeys = activeOriginKeys == null ? Set.of() : Set.copyOf(activeOriginKeys);
        }

        /** Fail-closed snapshot: unverified backfill, pending transition, no trusted origins. */
        public static PlacedDummySnapshot unavailable() {
            return new PlacedDummySnapshot(false, true, Set.of());
        }

        /** Phase A capacity check: complete backfill, no pending transition, room for one more origin. */
        public boolean hasCapacityForNewDummy(int maxOwned) {
            return backfillComplete
                    && !hasPendingTransition
                    && activeOriginKeys.size() + 1 <= maxOwned;
        }

        /**
         * Phase C capacity check: the current order's {@code "order:<orderId>"} origin is added
         * before comparing (design §2.1 forbids the double {@code +1} of combining both checks).
         */
        public boolean hasCapacityIncludingOrder(String orderId, int maxOwned) {
            Objects.requireNonNull(orderId, "orderId");
            if (!backfillComplete || hasPendingTransition) {
                return false;
            }
            Set<String> union = Set.copyOf(activeOriginKeys);
            return union.contains("order:" + orderId)
                    ? union.size() <= maxOwned
                    : union.size() + 1 <= maxOwned;
        }
    }
}
