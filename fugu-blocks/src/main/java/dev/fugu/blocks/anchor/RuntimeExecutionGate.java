package dev.fugu.blocks.anchor;

import dev.fugu.blocks.model.GateState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single runtime stop authority (B-233b design 2.2.1): five separated
 * boundaries -- grant, handoff, linearised real start, independent anchor
 * confirmation, post-commit delivery -- unified on one gate and one outcome
 * model. The legacy separate {@code tryEnterEffect} entry does not exist here.
 *
 * <p>The short lock guards only the O(1) triple
 * {@code (gateState, haltEpoch, haltReason)} plus per-permit state transitions
 * of the permit being checked. It never performs I/O, never scans the permit
 * registry, and never waits on a queue; {@link #triggerHalt} is therefore O(1)
 * and cannot be delayed by preservation work. Full permit enumeration for
 * reports/preservation ({@link #snapshotForPreservation}) runs outside the
 * short lock as a separate O(P) step over lock-free snapshots.
 *
 * <p>{@code HALTED} outranks everything: after a halt, a handed-off permit is
 * sealed {@code SEALED_*_UNKNOWN} on its next O(1) check -- never reported as
 * committed or no-op. {@code DRAINING} permits only the same-boundary
 * terminal / no-op close of already-started boundaries.
 *
 * <p>The permit registry holds <em>live</em> permits only (P2-1): a permit
 * whose {@link #retire} completes with outcome {@code RETIRED} is removed
 * from the registry under the same short lock, so grant+retire cycles cannot
 * grow the map unboundedly. Double-retirement stays rejected because the
 * permit object's own terminal state / retired outcome is re-checked on the
 * caller's reference -- no separate unbounded retired-ID set is needed.
 */
public final class RuntimeExecutionGate {

    /** The four individual retirement outcomes (design 2.2.1). */
    public enum PermitOutcome {
        COMMITTED,
        NO_OP,
        FAILED_PRE_HANDOFF,
        SEALED_UNKNOWN
    }

    /** Why a linearisation is requested (design state table columns). */
    public enum LinearizePurpose {
        NEW_WORK,
        SAME_BOUNDARY_TERMINAL,
        SAME_BOUNDARY_NOOP_CLOSE
    }

    public enum LinearizeResult {
        LINEARIZED,
        PERMITTED_NO_OP_CLOSE,
        REJECTED_HALTED,
        REJECTED_HALTED_SEALED_UNKNOWN,
        REJECTED_DRAINING_NEW_WORK,
        REJECTED_DRAINING_WRONG_BOUNDARY,
        REJECTED_EPOCH_MISMATCH,
        REJECTED_PERMIT_STATE
    }

    public enum HandoffResult {
        HANDED_OFF,
        REJECTED_HALTED,
        REJECTED_HALTED_SEALED_UNKNOWN,
        REJECTED_DRAINING,
        REJECTED_EPOCH_MISMATCH,
        REJECTED_PERMIT_STATE,
        REJECTED_WRONG_PATH_KIND
    }

    public enum DeliveryOutcome {
        DELIVERY_ALLOWED,
        DELIVERY_SKIPPED_ON_HALT,
        DELIVERY_REJECTED_NOT_PROVED
    }

    public enum RetireResult {
        RETIRED,
        REJECTED_HALTED_SEALED_UNKNOWN,
        REJECTED_HALTED,
        REJECTED_MISSING_NOOP_PROOF,
        REJECTED_NOOP_PROOF_INCOMPLETE,
        REJECTED_PERMIT_STATE,
        REJECTED_ANCHOR_SEQ_MISMATCH
    }

    private final Object lock = new Object();
    private final Map<String, EffectLaunchPermit> permits = new ConcurrentHashMap<>();

    private GateState gateState = GateState.OPEN;
    private long haltEpoch = 0L;
    private String haltReason;

    // ------------------------------------------------------------- O(1) state

    public GateState state() {
        synchronized (lock) {
            return gateState;
        }
    }

    public long haltEpoch() {
        synchronized (lock) {
            return haltEpoch;
        }
    }

    public Optional<String> haltReason() {
        synchronized (lock) {
            return Optional.ofNullable(haltReason);
        }
    }

    public boolean isHalted() {
        return state() == GateState.HALTED;
    }

    public boolean isDraining() {
        return state() == GateState.DRAINING;
    }

    /** Planned drain: OPEN -&gt; DRAINING. Irreversible HALTED is never softened. */
    public GateState beginDrain() {
        synchronized (lock) {
            if (gateState == GateState.OPEN) {
                gateState = GateState.DRAINING;
            }
            return gateState;
        }
    }

    /**
     * Irreversible halt, O(1): bumps the epoch and flips the state under the
     * short lock only. No permit scan happens here; handed-off permits seal
     * themselves on their next check, and preservation enumerates afterwards.
     */
    public long triggerHalt(String reason) {
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) {
            throw new IllegalArgumentException("halt reason must not be blank");
        }
        synchronized (lock) {
            if (gateState == GateState.HALTED) {
                return haltEpoch;
            }
            gateState = GateState.HALTED;
            haltEpoch++;
            haltReason = reason;
            return haltEpoch;
        }
    }

    // ------------------------------------------------------------------ grant

    /**
     * Boundary 1 (grant): issues a permit bound to the current halt epoch.
     * Only in OPEN; DRAINING/HALTED grant nothing.
     */
    public Optional<EffectLaunchPermit> grantPermit(
            String boundaryId,
            String stageKind,
            String effectKind,
            EffectLaunchPermit.PathKind pathKind,
            String attemptId,
            boolean drainTerminable) {
        synchronized (lock) {
            if (gateState != GateState.OPEN) {
                return Optional.empty();
            }
            EffectLaunchPermit permit = new EffectLaunchPermit(
                    UUID.randomUUID().toString(), boundaryId, stageKind, effectKind,
                    pathKind, attemptId, haltEpoch, drainTerminable);
            permits.put(permit.permitId(), permit);
            return Optional.of(permit);
        }
    }

    // --------------------------------------------------------------- handoff

    /**
     * Boundary 2 (external handoff, path B2): records only the handoff to the
     * external executor ({@code HANDED_OFF_IN_FLIGHT}); it never claims the
     * external effect started or finished. Rejected handoffs cancel the
     * permit before start; a halt racing an already-handed permit seals it.
     */
    public HandoffResult handoffExternalEffect(EffectLaunchPermit permit, long capturedHaltEpoch) {
        Objects.requireNonNull(permit, "permit");
        synchronized (lock) {
            if (permit.pathKind() != EffectLaunchPermit.PathKind.EXTERNAL_HANDOFF) {
                return HandoffResult.REJECTED_WRONG_PATH_KIND;
            }
            if (gateState == GateState.HALTED) {
                if (permit.everHandedOff()) {
                    permit.markSealedUnknown();
                    return HandoffResult.REJECTED_HALTED_SEALED_UNKNOWN;
                }
                if (permit.state() == EffectLaunchPermit.PermitState.ISSUED) {
                    permit.markCancelledBeforeStart();
                }
                return HandoffResult.REJECTED_HALTED;
            }
            if (gateState == GateState.DRAINING) {
                if (permit.state() == EffectLaunchPermit.PermitState.ISSUED) {
                    permit.markCancelledBeforeStart();
                }
                return HandoffResult.REJECTED_DRAINING;
            }
            if (capturedHaltEpoch != haltEpoch || capturedHaltEpoch != permit.boundHaltEpoch()) {
                if (permit.everHandedOff()) {
                    permit.markSealedUnknown();
                    return HandoffResult.REJECTED_HALTED_SEALED_UNKNOWN;
                }
                if (permit.state() == EffectLaunchPermit.PermitState.ISSUED) {
                    permit.markCancelledBeforeStart();
                }
                return HandoffResult.REJECTED_EPOCH_MISMATCH;
            }
            if (permit.state() == EffectLaunchPermit.PermitState.HANDED_OFF_IN_FLIGHT
                    && permit.everHandedOffExternal()) {
                return HandoffResult.HANDED_OFF; // idempotent re-check of same handoff
            }
            if (permit.state() != EffectLaunchPermit.PermitState.ISSUED) {
                return HandoffResult.REJECTED_PERMIT_STATE;
            }
            permit.markHandedOffExternal();
            return HandoffResult.HANDED_OFF;
        }
    }

    /**
     * Boundary 2 (local handoff, path B1): the short-lock check passing hands
     * the real instruction to Paper/NMS after the lock is released; that later
     * instruction is never equated with the physical start. A halt racing it
     * seals the permit {@code SEALED_EXEC_UNKNOWN} on the next check.
     */
    public HandoffResult handoffLocalEffect(EffectLaunchPermit permit, long capturedHaltEpoch) {
        Objects.requireNonNull(permit, "permit");
        synchronized (lock) {
            if (permit.pathKind() != EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL) {
                return HandoffResult.REJECTED_WRONG_PATH_KIND;
            }
            if (gateState == GateState.HALTED) {
                if (permit.everHandedOff() || permit.everLinearized()) {
                    permit.markSealedUnknown();
                    return HandoffResult.REJECTED_HALTED_SEALED_UNKNOWN;
                }
                if (permit.state() == EffectLaunchPermit.PermitState.ISSUED) {
                    permit.markCancelledBeforeStart();
                }
                return HandoffResult.REJECTED_HALTED;
            }
            if (gateState == GateState.DRAINING) {
                if (permit.state() == EffectLaunchPermit.PermitState.ISSUED) {
                    permit.markCancelledBeforeStart();
                }
                return HandoffResult.REJECTED_DRAINING;
            }
            if (capturedHaltEpoch != haltEpoch || capturedHaltEpoch != permit.boundHaltEpoch()) {
                if (permit.everHandedOff() || permit.everLinearized()) {
                    permit.markSealedUnknown();
                    return HandoffResult.REJECTED_HALTED_SEALED_UNKNOWN;
                }
                if (permit.state() == EffectLaunchPermit.PermitState.ISSUED) {
                    permit.markCancelledBeforeStart();
                }
                return HandoffResult.REJECTED_EPOCH_MISMATCH;
            }
            if (permit.state() == EffectLaunchPermit.PermitState.HANDED_OFF_LOCAL_EXEC) {
                return HandoffResult.HANDED_OFF;
            }
            if (permit.state() != EffectLaunchPermit.PermitState.ISSUED) {
                return HandoffResult.REJECTED_PERMIT_STATE;
            }
            permit.markHandedOffLocalExec();
            return HandoffResult.HANDED_OFF;
        }
    }

    // -------------------------------------------------------------- linearize

    /** Boundary 3 with {@link LinearizePurpose#NEW_WORK} semantics. */
    public LinearizeResult linearizeLocalCommitOrEffect(
            EffectLaunchPermit permit, long capturedHaltEpoch) {
        return linearizeLocalCommitOrEffect(permit, capturedHaltEpoch, LinearizePurpose.NEW_WORK);
    }

    /**
     * Boundary 3 (linearised real start): admits the permit into its critical
     * section under the short lock. The lock covers only the admission check
     * and the state transition -- never SQLite commits, WAL/snapshot/mirror
     * I/O, queue waits or read-backs (those run after this call, outside).
     *
     * <p>State table (HALTED absolute priority): OPEN admits any purpose with
     * a matching epoch; DRAINING admits only same-boundary terminal/no-op
     * purposes of drain-terminable permits; HALTED admits nothing and seals
     * handed-off permits. A no-op close is a permission check only and never
     * marks the permit linearised (its proof depends on that).
     */
    public LinearizeResult linearizeLocalCommitOrEffect(
            EffectLaunchPermit permit, long capturedHaltEpoch, LinearizePurpose purpose) {
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(purpose, "purpose");
        synchronized (lock) {
            var st = permit.state();
            // A no-op close legitimately arrives on a cancelled/withdrawn,
            // never-started permit: that is a permission check, not a start.
            boolean noopCloseCandidate = purpose == LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE
                    && !permit.everStarted()
                    && (st == EffectLaunchPermit.PermitState.ISSUED
                            || st == EffectLaunchPermit.PermitState.CANCELLED_BEFORE_START
                            || st == EffectLaunchPermit.PermitState.UNUSED_WITHDRAWN);
            if (!noopCloseCandidate
                    && (st == EffectLaunchPermit.PermitState.RETIRED_PROVED
                            || st == EffectLaunchPermit.PermitState.NOOP_CLOSED_PROVED
                            || st == EffectLaunchPermit.PermitState.ANCHOR_COMMIT_PROVED
                            || st == EffectLaunchPermit.PermitState.SEALED_EXEC_UNKNOWN
                            || st == EffectLaunchPermit.PermitState.SEALED_HANDED_OFF_UNKNOWN
                            || st == EffectLaunchPermit.PermitState.CANCELLED_BEFORE_START
                            || st == EffectLaunchPermit.PermitState.UNUSED_WITHDRAWN)) {
                return LinearizeResult.REJECTED_PERMIT_STATE;
            }
            if (purpose == LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE && permit.everStarted()) {
                return LinearizeResult.REJECTED_PERMIT_STATE;
            }
            if (gateState == GateState.HALTED) {
                if (permit.everStarted()) {
                    permit.markSealedUnknown();
                    return LinearizeResult.REJECTED_HALTED_SEALED_UNKNOWN;
                }
                return LinearizeResult.REJECTED_HALTED;
            }
            if (capturedHaltEpoch != haltEpoch || capturedHaltEpoch != permit.boundHaltEpoch()) {
                if (permit.everStarted()) {
                    permit.markSealedUnknown();
                    return LinearizeResult.REJECTED_HALTED_SEALED_UNKNOWN;
                }
                return LinearizeResult.REJECTED_EPOCH_MISMATCH;
            }
            if (gateState == GateState.DRAINING) {
                if (!permit.drainTerminable()) {
                    return LinearizeResult.REJECTED_DRAINING_WRONG_BOUNDARY;
                }
                return switch (purpose) {
                    case NEW_WORK -> LinearizeResult.REJECTED_DRAINING_NEW_WORK;
                    case SAME_BOUNDARY_TERMINAL -> {
                        permit.markLinearized();
                        yield LinearizeResult.LINEARIZED;
                    }
                    case SAME_BOUNDARY_NOOP_CLOSE -> permit.everStarted()
                            ? LinearizeResult.REJECTED_PERMIT_STATE
                            : LinearizeResult.PERMITTED_NO_OP_CLOSE;
                };
            }
            // OPEN
            return switch (purpose) {
                case NEW_WORK, SAME_BOUNDARY_TERMINAL -> {
                    permit.markLinearized();
                    yield LinearizeResult.LINEARIZED;
                }
                case SAME_BOUNDARY_NOOP_CLOSE -> permit.everStarted()
                        ? LinearizeResult.REJECTED_PERMIT_STATE
                        : LinearizeResult.PERMITTED_NO_OP_CLOSE;
            };
        }
    }

    // ----------------------------------------------------- confirm and retire

    /**
     * Boundary 4 (independent confirmation): marks {@code ANCHOR_COMMIT_PROVED}
     * only from the linearised section, in the same epoch, before any halt.
     * Callers invoke this only after snapshot+WAL+mirror durability and
     * read-back have all completed for {@code anchorSeq}.
     */
    public boolean markAnchorCommitProved(EffectLaunchPermit permit, long anchorSeq) {
        Objects.requireNonNull(permit, "permit");
        if (anchorSeq < 1) {
            throw new IllegalArgumentException("anchorSeq must be >= 1");
        }
        synchronized (lock) {
            if (gateState == GateState.HALTED) {
                if (permit.everStarted()
                        && permit.state() == EffectLaunchPermit.PermitState.LINEARIZED_IN_CRITICAL_SECTION) {
                    permit.markSealedUnknown();
                }
                return false;
            }
            if (permit.state() != EffectLaunchPermit.PermitState.LINEARIZED_IN_CRITICAL_SECTION) {
                return false;
            }
            if (gateState == GateState.DRAINING && !permit.drainTerminable()) {
                // DRAINING admits confirmation only for same-boundary
                // (drain-terminable) permits (P2-7).
                return false;
            }
            if (permit.boundHaltEpoch() != haltEpoch) {
                permit.markSealedUnknown();
                return false;
            }
            permit.markAnchorCommitProved(anchorSeq);
            return true;
        }
    }

    /** Withdraws a never-started permit (unused) while admission is still open/draining. */
    public boolean withdrawUnused(EffectLaunchPermit permit) {
        Objects.requireNonNull(permit, "permit");
        synchronized (lock) {
            if (gateState == GateState.HALTED || permit.everStarted()) {
                return false;
            }
            if (gateState == GateState.DRAINING && !permit.drainTerminable()) {
                return false;
            }
            if (permit.state() == EffectLaunchPermit.PermitState.ISSUED) {
                permit.markWithdrawnUnused();
                return true;
            }
            return permit.state() == EffectLaunchPermit.PermitState.UNUSED_WITHDRAWN;
        }
    }

    /**
     * Cancels a never-started permit before start. In DRAINING only the same
     * (drain-terminable) boundary may close this way; in HALTED never -- a
     * pre-halt no-op is never carried across a halt.
     */
    public boolean cancelBeforeStart(EffectLaunchPermit permit) {
        Objects.requireNonNull(permit, "permit");
        synchronized (lock) {
            if (gateState == GateState.HALTED || permit.everStarted()) {
                return false;
            }
            if (gateState == GateState.DRAINING && !permit.drainTerminable()) {
                return false;
            }
            if (permit.state() == EffectLaunchPermit.PermitState.ISSUED) {
                permit.markCancelledBeforeStart();
                return true;
            }
            return permit.state() == EffectLaunchPermit.PermitState.CANCELLED_BEFORE_START;
        }
    }

    /**
     * Individual retirement of one permit under exactly one outcome.
     *
     * <ul>
     *   <li>{@code COMMITTED}: only from {@code ANCHOR_COMMIT_PROVED} (durable
     *       snapshot+WAL+mirror proof at the same anchor seq). A merely
     *       handed-off permit -- in particular one halted before proof -- is
     *       sealed/rejected, never faked into COMMITTED.</li>
     *   <li>{@code NO_OP}: only with a complete {@link NoOpClosureProof}
     *       matching this permit, on a never-started cancelled/withdrawn
     *       permit, and never across HALTED.</li>
     *   <li>{@code FAILED_PRE_HANDOFF}: only a never-started permit.</li>
     *   <li>{@code SEALED_UNKNOWN}: seals a started permit whose result is
     *       unproven; a never-started permit has nothing to seal.</li>
     * </ul>
     */
    public RetireResult retire(
            EffectLaunchPermit permit, PermitOutcome outcome, long anchorSeq, NoOpClosureProof noopProof) {
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(outcome, "outcome");
        synchronized (lock) {
            var st = permit.state();
            if (permit.isRetired() || permit.isSealedUnknown() || permit.retiredOutcome() != null) {
                return RetireResult.REJECTED_PERMIT_STATE;
            }
            RetireResult result = switch (outcome) {
                case COMMITTED -> retireCommittedLocked(permit, anchorSeq);
                case NO_OP -> retireNoOpLocked(permit, anchorSeq, noopProof);
                case FAILED_PRE_HANDOFF -> retireFailedPreHandoffLocked(permit);
                case SEALED_UNKNOWN -> {
                    if (!permit.everStarted()
                            && st != EffectLaunchPermit.PermitState.LINEARIZED_IN_CRITICAL_SECTION) {
                        yield RetireResult.REJECTED_PERMIT_STATE;
                    }
                    permit.markRetiredSealedUnknown(outcome);
                    yield RetireResult.RETIRED;
                }
            };
            if (result == RetireResult.RETIRED) {
                // P2-1: a completed retirement leaves the live registry. The
                // conditional remove never evicts a different permit object
                // that happens to share the id. Callers holding the permit
                // reference still see its terminal state (double-retire and
                // post-commit delivery checks operate on the object itself).
                permits.remove(permit.permitId(), permit);
            }
            return result;
        }
    }

    private RetireResult retireCommittedLocked(EffectLaunchPermit permit, long anchorSeq) {
        if (permit.state() == EffectLaunchPermit.PermitState.ANCHOR_COMMIT_PROVED) {
            if (gateState == GateState.DRAINING && !permit.drainTerminable()) {
                // Even a proved fact retires during DRAINING only for the
                // same-boundary (drain-terminable) permit (P2-7); the proved
                // anchor fact itself is not rewritten.
                return RetireResult.REJECTED_PERMIT_STATE;
            }
            if (anchorSeq != permit.provedAnchorSeq()) {
                return RetireResult.REJECTED_ANCHOR_SEQ_MISMATCH;
            }
            // Bookkeeping of an already-proved fact; a later halt does not
            // rewrite the proved anchor fact (delivery separately skips).
            permit.markRetiredCommitted(anchorSeq, PermitOutcome.COMMITTED);
            return RetireResult.RETIRED;
        }
        if (gateState == GateState.HALTED && permit.everStarted()) {
            permit.markSealedUnknown();
            return RetireResult.REJECTED_HALTED_SEALED_UNKNOWN;
        }
        return RetireResult.REJECTED_PERMIT_STATE;
    }

    private RetireResult retireNoOpLocked(
            EffectLaunchPermit permit, long anchorSeq, NoOpClosureProof noopProof) {
        if (noopProof == null) {
            return RetireResult.REJECTED_MISSING_NOOP_PROOF;
        }
        if (gateState == GateState.HALTED) {
            if (permit.everStarted()) {
                permit.markSealedUnknown();
                return RetireResult.REJECTED_HALTED_SEALED_UNKNOWN;
            }
            return RetireResult.REJECTED_HALTED;
        }
        if (gateState == GateState.DRAINING && !permit.drainTerminable()) {
            return RetireResult.REJECTED_PERMIT_STATE;
        }
        boolean cancellable = permit.state() == EffectLaunchPermit.PermitState.CANCELLED_BEFORE_START
                || permit.state() == EffectLaunchPermit.PermitState.UNUSED_WITHDRAWN;
        if (!cancellable || permit.everStarted()) {
            // A started permit can never be no-op closed, proof or not.
            if (permit.everStarted()) {
                permit.markSealedUnknown();
                return RetireResult.REJECTED_HALTED_SEALED_UNKNOWN;
            }
            return RetireResult.REJECTED_PERMIT_STATE;
        }
        if (!noopProof.matchesPermit(permit) || !noopProof.isCompleteNoOpProof()) {
            return RetireResult.REJECTED_NOOP_PROOF_INCOMPLETE;
        }
        if (anchorSeq != noopProof.externalAnchorSeq()) {
            return RetireResult.REJECTED_ANCHOR_SEQ_MISMATCH;
        }
        permit.markRetiredNoOp(anchorSeq, PermitOutcome.NO_OP);
        return RetireResult.RETIRED;
    }

    private RetireResult retireFailedPreHandoffLocked(EffectLaunchPermit permit) {
        if (permit.everStarted()) {
            if (gateState == GateState.HALTED) {
                permit.markSealedUnknown();
                return RetireResult.REJECTED_HALTED_SEALED_UNKNOWN;
            }
            return RetireResult.REJECTED_PERMIT_STATE;
        }
        if (gateState == GateState.HALTED) {
            return RetireResult.REJECTED_HALTED;
        }
        if (gateState == GateState.DRAINING && !permit.drainTerminable()) {
            return RetireResult.REJECTED_PERMIT_STATE;
        }
        var st = permit.state();
        if (st == EffectLaunchPermit.PermitState.ISSUED
                || st == EffectLaunchPermit.PermitState.CANCELLED_BEFORE_START
                || st == EffectLaunchPermit.PermitState.UNUSED_WITHDRAWN) {
            permit.markRetiredFailedPreHandoff(PermitOutcome.FAILED_PRE_HANDOFF);
            return RetireResult.RETIRED;
        }
        return RetireResult.REJECTED_PERMIT_STATE;
    }

    /** Convenience: retire COMMITTED at its proved anchor seq. */
    public RetireResult retireCommitted(EffectLaunchPermit permit) {
        Objects.requireNonNull(permit, "permit");
        return retire(permit, PermitOutcome.COMMITTED, permit.provedAnchorSeq(), null);
    }

    // ------------------------------------------------------- post-commit gate

    /**
     * Boundary 5 (post-commit delivery): only a proved-retired permit may
     * deliver. If HALTED landed after independent confirmation, delivery is
     * skipped without rewriting the proved fact.
     */
    public DeliveryOutcome tryBeginPostCommitDelivery(EffectLaunchPermit permit) {
        Objects.requireNonNull(permit, "permit");
        synchronized (lock) {
            if (permit.state() != EffectLaunchPermit.PermitState.RETIRED_PROVED
                    && permit.state() != EffectLaunchPermit.PermitState.NOOP_CLOSED_PROVED) {
                return DeliveryOutcome.DELIVERY_REJECTED_NOT_PROVED;
            }
            if (gateState == GateState.HALTED) {
                return DeliveryOutcome.DELIVERY_SKIPPED_ON_HALT;
            }
            if (gateState == GateState.DRAINING && !permit.drainTerminable()) {
                return DeliveryOutcome.DELIVERY_REJECTED_NOT_PROVED;
            }
            return DeliveryOutcome.DELIVERY_ALLOWED;
        }
    }

    // ------------------------------------------------------ preservation (O(P))

    /** Number of live (granted, not yet retired) permits in the registry (P2-1). */
    public int livePermitCount() {
        return permits.size();
    }

    /**
     * Lock-out preservation enumeration: a snapshot copy of all live permits
     * granted here (retired permits are removed at retirement, P2-1). This
     * O(P) walk deliberately runs outside the short lock; the halt decision
     * itself never depends on it.
     */
    public List<EffectLaunchPermit> snapshotForPreservation() {
        return new ArrayList<>(permits.values());
    }

    /**
     * Preservation pass (O(P), lock-out): seals every handed-off/linearised
     * but unproved permit after a halt so reports never present them as
     * committed or no-op. Returns how many were sealed by this pass.
     */
    public int sealAllHandedOffUnknownAfterHalt() {
        if (!isHalted()) {
            return 0;
        }
        int sealed = 0;
        for (EffectLaunchPermit permit : snapshotForPreservation()) {
            synchronized (lock) {
                var st = permit.state();
                if (permit.everStarted()
                        && st != EffectLaunchPermit.PermitState.ANCHOR_COMMIT_PROVED
                        && st != EffectLaunchPermit.PermitState.RETIRED_PROVED
                        && st != EffectLaunchPermit.PermitState.NOOP_CLOSED_PROVED
                        && !permit.isSealedUnknown()) {
                    permit.markSealedUnknown();
                    sealed++;
                }
            }
        }
        return sealed;
    }

    /**
     * Lookup of a live permit for preservation/reporting (never used by the
     * O(1) halt path). Returns empty once the permit has retired (P2-1).
     */
    public Optional<EffectLaunchPermit> findPermit(String permitId) {
        Objects.requireNonNull(permitId, "permitId");
        return Optional.ofNullable(permits.get(permitId));
    }
}
