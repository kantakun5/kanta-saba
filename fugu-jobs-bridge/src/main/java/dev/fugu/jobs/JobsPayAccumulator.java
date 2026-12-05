package dev.fugu.jobs;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coalesces per-action Jobs money and tracks how much was already posted to Core so the batched
 * {@code JobsPaymentEvent} can post only the remainder (FastPayment / missed instance events).
 */
public final class JobsPayAccumulator {
    public record Drain(UUID playerId, String name, long minor) {}

    private static final class Slot {
        volatile String name;
        final AtomicLong pending = new AtomicLong();
        final AtomicLong credited = new AtomicLong();
    }

    private final ConcurrentHashMap<UUID, Slot> slots = new ConcurrentHashMap<>();

    public void add(UUID playerId, String name, long minor) {
        Objects.requireNonNull(playerId, "playerId");
        if (minor <= 0L) {
            return;
        }
        Slot slot = slots.computeIfAbsent(playerId, id -> new Slot());
        if (name != null) {
            slot.name = name;
        }
        slot.pending.addAndGet(minor);
    }

    public List<Drain> drainPending() {
        List<Drain> out = new ArrayList<>();
        slots.forEach(
                (playerId, slot) -> {
                    long minor = slot.pending.getAndSet(0L);
                    if (minor > 0L) {
                        slot.credited.addAndGet(minor);
                        String name = slot.name != null ? slot.name : playerId.toString();
                        out.add(new Drain(playerId, name, minor));
                    }
                });
        return out;
    }

    /**
     * Rolls back optimistic Core credit when an async drained payout fails before landing, so a
     * subsequent {@link #remainderAfterBatch(UUID, long)} can compensate the unpaid amount.
     */
    public void uncredit(UUID playerId, long minor) {
        Objects.requireNonNull(playerId, "playerId");
        if (minor <= 0L) {
            return;
        }
        Slot slot = slots.get(playerId);
        if (slot == null) {
            return;
        }
        while (true) {
            long credited = slot.credited.get();
            long rollback = Math.min(credited, minor);
            if (rollback == 0L || slot.credited.compareAndSet(credited, credited - rollback)) {
                return;
            }
        }
    }

    /**
     * Consumes already-posted Core credit against a Jobs batch. Returns the leftover batch amount
     * that still needs a Core SOURCE post (0 if instance/fast path already covered it).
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
        while (true) {
            long credited = slot.credited.get();
            long consume = Math.min(credited, batchMinor);
            if (slot.credited.compareAndSet(credited, credited - consume)) {
                return batchMinor - consume;
            }
        }
    }
}
