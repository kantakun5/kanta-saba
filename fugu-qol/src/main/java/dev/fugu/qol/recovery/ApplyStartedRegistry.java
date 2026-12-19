package dev.fugu.qol.recovery;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Whole-ledger registry of QoL operations whose physical apply has started on the main thread
 * (item consumed / block removed / reward granted) but whose DB confirmation may not have landed
 * yet. Every feature records {@link #markApplyStarted(String)} before the irreversible physical
 * step and {@link #clearApplyStarted(String)} once the DB state is durable; shutdown convergence
 * and Stage A read {@link #snapshot()} to exclude exactly these ops from blind rollback.
 *
 * <p>Thread-safe (concurrent set): marks happen on the main thread, clears/snapshots may run on
 * writer/shutdown threads. Null/blank ids are ignored so callers never need a guard.
 */
public final class ApplyStartedRegistry {

    private final Set<String> started = ConcurrentHashMap.newKeySet();

    /** Records that the physical apply for {@code opId} has started. */
    public void markApplyStarted(String opId) {
        if (opId != null && !opId.isBlank()) {
            started.add(opId);
        }
    }

    /** Clears the mark once the operation's DB state is durable (or rolled back before apply). */
    public void clearApplyStarted(String opId) {
        if (opId != null) {
            started.remove(opId);
        }
    }

    public boolean hasApplyStarted(String opId) {
        return opId != null && started.contains(opId);
    }

    public boolean isApplyStarted(String opId) {
        return hasApplyStarted(opId);
    }

    /** Immutable snapshot copy of every currently-marked op id. Never null. */
    public Set<String> snapshot() {
        return Set.copyOf(started);
    }

    public int size() {
        return started.size();
    }

    /** Drops every mark (e.g. after a full convergence pass consumed the snapshot). */
    public void clearAll() {
        started.clear();
    }
}
