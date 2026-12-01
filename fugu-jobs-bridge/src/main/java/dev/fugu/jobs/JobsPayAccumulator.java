package dev.fugu.jobs;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coalesces per-action Jobs money and tracks how much was already posted to Core so the batched
 * {@code JobsPaymentEvent} can post only the remainder (FastPayment / missed instance events).
 *
 * <p>Reconciliation accounts for both already-credited and still-pending amounts atomically so
 * {@code flush > reconcile} configurations can never double-pay (BUG-044), and failed Core posts
 * can be rolled back if not persisted for retry (BUG-045).
 */
public final class JobsPayAccumulator {
    public record Drain(UUID playerId, String name, long minor) {}

    private static final class Slot {
        String name;
        long pending;
        long credited;
    }

    private final ConcurrentHashMap<UUID, Slot> slots = new ConcurrentHashMap<>();

    public void add(UUID playerId, String name, long minor) {
        Objects.requireNonNull(playerId, "playerId");
        if (minor <= 0L) {
            return;
        }
        Slot slot = slots.computeIfAbsent(playerId, id -> new Slot());
        synchronized (slot) {
            if (name != null) {
                slot.name = name;
            }
            slot.pending = saturatingAdd(slot.pending, minor);
        }
    }

    public List<Drain> drainPending() {
        List<Drain> out = new ArrayList<>();
        slots.forEach(
                (playerId, slot) -> {
                    long minor;
                    String name;
                    synchronized (slot) {
                        minor = slot.pending;
                        if (minor <= 0L) {
                            return;
                        }
                        slot.pending = 0L;
                        slot.credited = saturatingAdd(slot.credited, minor);
                        name = slot.name != null ? slot.name : playerId.toString();
                    }
                    out.add(new Drain(playerId, name, minor));
                });
        return out;
    }

    /**
     * Reverts optimistically credited amount when a drained payout failed and was not durably
     * queued for retry (BUG-045).
     */
    public long markFailed(UUID playerId, long minor) {
        Objects.requireNonNull(playerId, "playerId");
        if (minor <= 0L) {
            return 0L;
        }
        Slot slot = slots.get(playerId);
        if (slot == null) {
            return 0L;
        }
        synchronized (slot) {
            long reverted = Math.min(slot.credited, minor);
            slot.credited -= reverted;
            return reverted;
        }
    }

    /**
     * Consumes already-posted Core credit and un-flushed pending credit against a Jobs batch.
     * Pending covered by {@code batchMinor} is consumed here so the batch settles it once and the
     * later periodic flush will not double-pay (BUG-044).
     */
    public long remainderAfterBatch(UUID playerId, long batchMinor) {
        Objects.requireNonNull(playerId, "playerId");
        if (batchMinor <= 0L) {
            return 0L;
        }
        Slot slot = slots.get(playerId);
        if (slot == null) {
            return batchMinor;
        }
        synchronized (slot) {
            long fromCredited = Math.min(slot.credited, batchMinor);
            slot.credited -= fromCredited;
            long remainder = batchMinor - fromCredited;
            if (remainder > 0L && slot.pending > 0L) {
                long fromPending = Math.min(slot.pending, remainder);
                slot.pending -= fromPending;
            }
            return remainder;
        }
    }

    private static long saturatingAdd(long a, long b) {
        long sum = a + b;
        if (((a ^ sum) & (b ^ sum)) < 0L) {
            return Long.MAX_VALUE;
        }
        return sum;
    }
}
