package dev.fugu.gacha;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-player FIFO queue serializing delivery dispatches (B-248 follow-up).
 *
 * <p>A dispatch snapshots the inventory fingerprint and later re-checks it on the main thread, so
 * concurrent dispatches for the same player would snapshot the same pre-delivery inventory and all
 * but the first would fail the re-check. Queueing per player ensures each dispatch starts only
 * after the previous one finished, making its snapshot reflect the delivered items.
 *
 * <p>All operations are synchronized so enqueue/finish/release are atomic even when a release
 * happens from a non-main thread (see {@code release} fallback in {@code GachaPullService}).
 */
final class DeliveryDispatchQueue<E> {
    private final Map<UUID, ArrayDeque<E>> queues = new ConcurrentHashMap<>();
    private final Set<UUID> dispatchingPlayers = ConcurrentHashMap.newKeySet();

    /**
     * Registers {@code item} for {@code playerId}.
     *
     * @return {@code true} when no dispatch is running for the player and the caller must start
     *     {@code item} immediately; {@code false} when the item was queued behind the running
     *     dispatch and will be handed out by {@link #finish(UUID)}.
     */
    synchronized boolean enqueue(UUID playerId, E item) {
        if (dispatchingPlayers.contains(playerId)) {
            queues.computeIfAbsent(playerId, k -> new ArrayDeque<>()).addLast(item);
            return false;
        }
        dispatchingPlayers.add(playerId);
        return true;
    }

    /**
     * Marks the running dispatch for {@code playerId} as finished.
     *
     * @return the next queued item (the player stays in the dispatching set), or {@code null} when
     *     the queue is empty (the player leaves the dispatching set).
     */
    synchronized E finish(UUID playerId) {
        ArrayDeque<E> queue = queues.get(playerId);
        if (queue != null && !queue.isEmpty()) {
            E next = queue.pollFirst();
            if (queue.isEmpty()) {
                queues.remove(playerId);
            }
            return next;
        }
        queues.remove(playerId);
        dispatchingPlayers.remove(playerId);
        return null;
    }

    /**
     * Drops all in-memory state for {@code playerId} without handing out a next item. Used when
     * the main thread cannot be reached (e.g. {@code runOnMain} returned {@code false}); the
     * queued items remain PENDING_DELIVERY in the ledger and can be claimed again later.
     */
    synchronized void release(UUID playerId) {
        queues.remove(playerId);
        dispatchingPlayers.remove(playerId);
    }

    synchronized boolean isDispatching(UUID playerId) {
        return dispatchingPlayers.contains(playerId);
    }

    synchronized int queuedCount(UUID playerId) {
        ArrayDeque<E> queue = queues.get(playerId);
        return queue == null ? 0 : queue.size();
    }
}
