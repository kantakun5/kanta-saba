package dev.fugu.tv.config;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Single ordering point between DB dispatch reservations and external Core call
 * entry rights ({@code dispatchGateLock}), plus the 5-state CAS shutdown winner.
 *
 * <p>{@code gateStillValid} = pre-lock fresh gate snapshot passed AND in-lock
 * memory-only atomic checks pass. No I/O (DB/file/pipe/network) is performed
 * while holding {@code dispatchGateLock}. Reservations are never rolled back
 * when dispatch is not granted; callers commit the non-sent terminal/isolated
 * transition described in design sections 3.2 / 4.2.
 */
public final class DispatchGate {

    public enum DispatchDecision {
        GRANTED,
        NOT_GRANTED_NON_SENT
    }

    /** Immutable frozen summary returned after DB closing has begun; never re-queries DB/Core. */
    public record FrozenSnapshot(
            String bootInstanceId,
            ShutdownWinner winner,
            String receiptAPath,
            String receiptASha256,
            LifecycleState shutdownPhase,
            String drainFailureReason,
            int unresolvedCoreCallsRemaining,
            int trackedActiveOpsRemaining) {}

    private final String bootInstanceId;
    final ReentrantLock dispatchGateLock = new ReentrantLock();
    private final AtomicReference<LifecycleState> lifecycleState =
            new AtomicReference<>(LifecycleState.RUNNING);
    private final AtomicReference<ShutdownWinner> shutdownWinner =
            new AtomicReference<>(ShutdownWinner.NONE);
    private final AtomicBoolean emergencyDisableTriggered = new AtomicBoolean(false);
    private final AtomicBoolean mutationsPaused = new AtomicBoolean(false);
    private final AtomicBoolean verifyGateInvalidated = new AtomicBoolean(false);
    private final AtomicBoolean dbClosingOrClosed = new AtomicBoolean(false);
    private final AtomicLong nextOpSeq = new AtomicLong(1L);
    private final ConcurrentHashMap<Long, String> activeOps = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, String> unresolvedCoreCalls = new ConcurrentHashMap<>();
    private volatile FrozenSnapshot frozenSnapshot;

    public DispatchGate(String bootInstanceId) {
        this.bootInstanceId = bootInstanceId == null || bootInstanceId.isBlank() ? "unknown" : bootInstanceId;
    }

    public String bootInstanceId() {
        return bootInstanceId;
    }

    public ReentrantLock dispatchGateLock() {
        return dispatchGateLock;
    }

    public LifecycleState lifecycleState() {
        return lifecycleState.get();
    }

    public ShutdownWinner shutdownWinner() {
        return shutdownWinner.get();
    }

    public boolean isEmergencyDisableTriggered() {
        return emergencyDisableTriggered.get();
    }

    public boolean mutationsPaused() {
        return mutationsPaused.get();
    }

    public boolean verifyGateInvalidated() {
        return verifyGateInvalidated.get();
    }

    public boolean dbClosingOrClosed() {
        return dbClosingOrClosed.get();
    }

    public void setMutationsPaused(boolean paused) {
        mutationsPaused.set(paused);
    }

    /** Verify-gate invalidation always happens inside {@code dispatchGateLock} (no racy flag set). */
    public void invalidateVerifyGate() {
        dispatchGateLock.lock();
        try {
            verifyGateInvalidated.set(true);
        } finally {
            dispatchGateLock.unlock();
        }
    }

    /** Atomically RUNNING -> DRAINING under dispatchGateLock; also closes new admissions. */
    public boolean beginDrain() {
        dispatchGateLock.lock();
        try {
            boolean ok = lifecycleState.compareAndSet(LifecycleState.RUNNING, LifecycleState.DRAINING);
            if (ok) {
                mutationsPaused.set(true);
            }
            return ok;
        } finally {
            dispatchGateLock.unlock();
        }
    }

    /** Emergency marker, always updated under dispatchGateLock. */
    public void triggerEmergencyDisable() {
        dispatchGateLock.lock();
        try {
            emergencyDisableTriggered.set(true);
            mutationsPaused.set(true);
        } finally {
            dispatchGateLock.unlock();
        }
    }

    /**
     * In-lock memory-only atomic decision. {@code preLockGatePassed} is the caller's
     * fresh per-phase snapshot taken before acquiring the lock; this method performs no I/O.
     * Legacy decision-only form kept for compatibility; new send paths must use
     * {@link #acquireDispatchWithRegistration} so the grant and both registry
     * insertions happen in the same critical section.
     */
    public DispatchDecision tryAcquireDispatch(boolean preLockGatePassed,
            boolean actorFenceOrDisconnectInvalidated) {
        return acquireDispatchWithRegistration(preLockGatePassed, actorFenceOrDisconnectInvalidated, null)
                .decision();
    }

    /** Result of the integrated dispatch acquisition; {@code seq < 0} iff not granted. */
    public record DispatchAcquisition(DispatchDecision decision, long seq) {}

    /**
     * Integrated dispatch acquisition: the in-lock validity decision, the active-op
     * registration and the unresolved-Core-call registration all happen inside one
     * {@code dispatchGateLock} critical section. A granted call therefore never
     * exists without its registry entries, and a denied call registers nothing.
     * {@code kind} may be null for decision-only legacy callers (nothing registered).
     */
    public DispatchAcquisition acquireDispatchWithRegistration(boolean preLockGatePassed,
            boolean actorFenceOrDisconnectInvalidated, String kind) {
        dispatchGateLock.lock();
        try {
            boolean stillValid = preLockGatePassed
                    && lifecycleState.get() == LifecycleState.RUNNING
                    && !emergencyDisableTriggered.get()
                    && !mutationsPaused.get()
                    && !verifyGateInvalidated.get()
                    && !actorFenceOrDisconnectInvalidated;
            if (!stillValid) {
                return new DispatchAcquisition(DispatchDecision.NOT_GRANTED_NON_SENT, -1L);
            }
            if (kind == null) {
                return new DispatchAcquisition(DispatchDecision.GRANTED, -1L);
            }
            long seq = nextOpSeq.getAndIncrement();
            activeOps.put(seq, kind);
            unresolvedCoreCalls.put(seq, kind);
            return new DispatchAcquisition(DispatchDecision.GRANTED, seq);
        } finally {
            dispatchGateLock.unlock();
        }
    }

    public boolean transitionLifecycle(LifecycleState expected, LifecycleState target) {
        return lifecycleState.compareAndSet(expected, target);
    }

    // ---- in-flight / unresolved registries (never pre-increment API counters) ----

    public long registerActiveOp(String kind) {
        long seq = nextOpSeq.getAndIncrement();
        activeOps.put(seq, kind == null ? "" : kind);
        return seq;
    }

    public boolean removeActiveOp(long seq) {
        return activeOps.remove(seq) != null;
    }

    public int activeOpsRemaining() {
        return activeOps.size();
    }

    public boolean activeOpsEmpty() {
        return activeOps.isEmpty();
    }

    public void registerUnresolvedCoreCall(long seq, String description) {
        unresolvedCoreCalls.put(seq, description == null ? "" : description);
    }

    public boolean removeUnresolvedCoreCall(long seq) {
        return unresolvedCoreCalls.remove(seq) != null;
    }

    public int unresolvedCoreCallsRemaining() {
        return unresolvedCoreCalls.size();
    }

    public boolean unresolvedEmpty() {
        return unresolvedCoreCalls.isEmpty();
    }

    // ---- shutdown winner: CAS only, unconditional set() forbidden ----

    public boolean tryBeginCleanCommit() {
        return shutdownWinner.compareAndSet(ShutdownWinner.NONE, ShutdownWinner.COMMITTING_CLEAN);
    }

    public boolean finishCleanDrain() {
        return shutdownWinner.compareAndSet(ShutdownWinner.COMMITTING_CLEAN, ShutdownWinner.CLEAN_DRAIN);
    }

    /**
     * Only COMMITTING_CLEAN -> DRAIN_FAILED_WINNER is legal. The direct
     * NONE -> DRAIN_FAILED_WINNER transition is forbidden: a failure before the
     * clean commit begins leaves the winner NONE (timeout path / emergency CAS),
     * and a failure after it must pass through COMMITTING_CLEAN.
     */
    public boolean finishDrainFailedWinner() {
        return shutdownWinner.compareAndSet(ShutdownWinner.COMMITTING_CLEAN, ShutdownWinner.DRAIN_FAILED_WINNER);
    }

    public boolean tryEmergencyWinner() {
        return shutdownWinner.compareAndSet(ShutdownWinner.NONE, ShutdownWinner.EMERGENCY_DISABLE);
    }

    // ---- DB-closing freeze ----

    /** Must be called immediately before DB close begins (Step 4a). After this, no DB re-query. */
    public void markDbClosingOrClosed() {
        dbClosingOrClosed.set(true);
    }

    public void freezeSnapshot(FrozenSnapshot snapshot) {
        if (snapshot != null && frozenSnapshot == null) {
            frozenSnapshot = snapshot;
        }
    }

    public FrozenSnapshot frozenSnapshot() {
        return frozenSnapshot;
    }

    /** Snapshot built purely from memory; used for /tv admin status after closing begins. */
    public FrozenSnapshot frozenOrMemorySnapshot(String receiptAPath, String receiptASha256, String reason) {
        FrozenSnapshot frozen = frozenSnapshot;
        if (frozen != null) {
            return frozen;
        }
        return new FrozenSnapshot(
                bootInstanceId,
                shutdownWinner.get(),
                receiptAPath,
                receiptASha256,
                lifecycleState.get(),
                reason,
                unresolvedCoreCallsRemaining(),
                activeOpsRemaining());
    }

    public boolean canAcceptNewWork(String currentBootInstanceId) {
        return lifecycleState.get() == LifecycleState.RUNNING
                && !emergencyDisableTriggered.get()
                && !mutationsPaused.get()
                && bootInstanceId.equals(currentBootInstanceId);
    }
}
