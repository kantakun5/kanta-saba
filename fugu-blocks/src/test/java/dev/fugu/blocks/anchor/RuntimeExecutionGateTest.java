package dev.fugu.blocks.anchor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.EffectLaunchPermit.PathKind;
import dev.fugu.blocks.anchor.EffectLaunchPermit.PermitState;
import dev.fugu.blocks.anchor.RuntimeExecutionGate.DeliveryOutcome;
import dev.fugu.blocks.anchor.RuntimeExecutionGate.HandoffResult;
import dev.fugu.blocks.anchor.RuntimeExecutionGate.LinearizePurpose;
import dev.fugu.blocks.anchor.RuntimeExecutionGate.LinearizeResult;
import dev.fugu.blocks.anchor.RuntimeExecutionGate.PermitOutcome;
import dev.fugu.blocks.anchor.RuntimeExecutionGate.RetireResult;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Five-boundary separation (design 2.2.1): grant / handoff / linearised start /
 * independent confirmation / post-commit delivery, HALTED absolute priority,
 * DRAINING same-boundary-only permission, and the four individual outcomes.
 */
class RuntimeExecutionGateTest {

    private static EffectLaunchPermit grant(
            RuntimeExecutionGate gate, String boundary, PathKind path, boolean drainTerminable) {
        Optional<EffectLaunchPermit> permit = gate.grantPermit(
                boundary, "EXECUTE_EFFECT", "TEST_EFFECT", path, "attempt-" + boundary,
                drainTerminable);
        assertTrue(permit.isPresent(), "grant must succeed while OPEN");
        return permit.get();
    }

    private static void commitFlow(RuntimeExecutionGate gate, EffectLaunchPermit permit, long anchorSeq) {
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(permit, permit.boundHaltEpoch()));
        assertEquals(LinearizeResult.LINEARIZED,
                gate.linearizeLocalCommitOrEffect(permit, permit.boundHaltEpoch(),
                        LinearizePurpose.SAME_BOUNDARY_TERMINAL));
        assertTrue(gate.markAnchorCommitProved(permit, anchorSeq));
    }

    @Test
    void fiveBoundariesAreSeparateAndCommittedRetirementNeedsProof() {
        var gate = new RuntimeExecutionGate();
        var permit = grant(gate, "b-commit", PathKind.EXTERNAL_HANDOFF, true);
        assertEquals(PermitState.ISSUED, permit.state());

        // Grant alone starts nothing.
        assertFalse(permit.everStarted());
        assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                gate.retire(permit, PermitOutcome.COMMITTED, 5L, null));

        // Handoff is not a start confirmation and not a retirement.
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(permit, permit.boundHaltEpoch()));
        assertEquals(PermitState.HANDED_OFF_IN_FLIGHT, permit.state());
        assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                gate.retire(permit, PermitOutcome.COMMITTED, 5L, null));

        // Linearisation is not independent confirmation.
        assertEquals(LinearizeResult.LINEARIZED,
                gate.linearizeLocalCommitOrEffect(permit, permit.boundHaltEpoch(),
                        LinearizePurpose.SAME_BOUNDARY_TERMINAL));
        assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                gate.retire(permit, PermitOutcome.COMMITTED, 5L, null));

        assertTrue(gate.markAnchorCommitProved(permit, 5L));
        assertEquals(DeliveryOutcome.DELIVERY_REJECTED_NOT_PROVED,
                gate.tryBeginPostCommitDelivery(permit));

        assertEquals(RetireResult.RETIRED, gate.retireCommitted(permit));
        assertEquals(PermitState.RETIRED_PROVED, permit.state());
        assertEquals(PermitOutcome.COMMITTED, permit.retiredOutcome());
        assertEquals(5L, permit.provedAnchorSeq());
        assertEquals(DeliveryOutcome.DELIVERY_ALLOWED, gate.tryBeginPostCommitDelivery(permit));
    }

    @Test
    void haltedIsAbsolutePriorityAndSealsHandedOffPermits() {
        var gate = new RuntimeExecutionGate();
        var handed = grant(gate, "b-handed", PathKind.EXTERNAL_HANDOFF, true);
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(handed, handed.boundHaltEpoch()));
        var issued = grant(gate, "b-issued", PathKind.EXTERNAL_HANDOFF, true);

        gate.triggerHalt("test-halt");
        assertEquals(1L, gate.haltEpoch());

        // Halted wins over every purpose, including same-boundary terminal.
        assertEquals(LinearizeResult.REJECTED_HALTED_SEALED_UNKNOWN,
                gate.linearizeLocalCommitOrEffect(handed, handed.boundHaltEpoch(),
                        LinearizePurpose.SAME_BOUNDARY_TERMINAL));
        assertEquals(PermitState.SEALED_HANDED_OFF_UNKNOWN, handed.state());

        // No new grants, no new handoffs after HALTED.
        assertTrue(gate.grantPermit("b-late", "S", "E", PathKind.EXTERNAL_HANDOFF, "a", true)
                .isEmpty());
        assertEquals(HandoffResult.REJECTED_HALTED,
                gate.handoffExternalEffect(issued, issued.boundHaltEpoch()));
        assertEquals(PermitState.CANCELLED_BEFORE_START, issued.state());
    }

    @Test
    void drainingPermitsOnlySameBoundaryTerminalOfTerminablePermits() {
        var gate = new RuntimeExecutionGate();
        var terminable = grant(gate, "b-term", PathKind.EXTERNAL_HANDOFF, true);
        var foreign = grant(gate, "b-foreign", PathKind.EXTERNAL_HANDOFF, false);
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(terminable, terminable.boundHaltEpoch()));
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(foreign, foreign.boundHaltEpoch()));

        gate.beginDrain();
        assertTrue(gate.grantPermit("b-new", "S", "E", PathKind.EXTERNAL_HANDOFF, "a", true)
                .isEmpty(), "DRAINING grants no new work");

        assertEquals(LinearizeResult.REJECTED_DRAINING_NEW_WORK,
                gate.linearizeLocalCommitOrEffect(terminable, terminable.boundHaltEpoch(),
                        LinearizePurpose.NEW_WORK));
        assertEquals(LinearizeResult.REJECTED_DRAINING_WRONG_BOUNDARY,
                gate.linearizeLocalCommitOrEffect(foreign, foreign.boundHaltEpoch(),
                        LinearizePurpose.SAME_BOUNDARY_TERMINAL));
        assertEquals(LinearizeResult.LINEARIZED,
                gate.linearizeLocalCommitOrEffect(terminable, terminable.boundHaltEpoch(),
                        LinearizePurpose.SAME_BOUNDARY_TERMINAL));

        // The same-boundary terminal can still confirm and retire while draining.
        assertTrue(gate.markAnchorCommitProved(terminable, 7L));
        assertEquals(RetireResult.RETIRED, gate.retireCommitted(terminable));
    }

    @Test
    void drainingAllowsSameBoundaryNoOpCloseWithProof() {
        var gate = new RuntimeExecutionGate();
        var permit = grant(gate, "b-noop", PathKind.LINEARIZABLE_LOCAL, true);
        gate.beginDrain();
        assertTrue(gate.cancelBeforeStart(permit));
        assertEquals(LinearizeResult.PERMITTED_NO_OP_CLOSE,
                gate.linearizeLocalCommitOrEffect(permit, permit.boundHaltEpoch(),
                        LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE));
        var proof = NoOpClosureProof.forPermit(permit, "d".repeat(64), 9L);
        assertEquals(RetireResult.RETIRED,
                gate.retire(permit, PermitOutcome.NO_OP, 9L, proof));
        assertEquals(PermitState.NOOP_CLOSED_PROVED, permit.state());
        assertEquals(PermitOutcome.NO_OP, permit.retiredOutcome());
    }

    @Test
    void drainingRejectsConfirmAndRetireForNonTerminablePermits() {
        // P2-7: markAnchorCommitProved and retire (COMMITTED/NO_OP/
        // FAILED_PRE_HANDOFF) all re-check drainTerminable while DRAINING.
        var gate = new RuntimeExecutionGate();
        var foreign = grant(gate, "b-foreign-confirm", PathKind.EXTERNAL_HANDOFF, false);
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(foreign, foreign.boundHaltEpoch()));
        assertEquals(LinearizeResult.LINEARIZED,
                gate.linearizeLocalCommitOrEffect(foreign, foreign.boundHaltEpoch(),
                        LinearizePurpose.SAME_BOUNDARY_TERMINAL));
        gate.beginDrain();
        assertFalse(gate.markAnchorCommitProved(foreign, 7L),
                "non-terminable permit must not confirm while DRAINING");
        assertEquals(PermitState.LINEARIZED_IN_CRITICAL_SECTION, foreign.state());

        // NO_OP retire of a non-terminable never-started permit: rejected.
        var gate2 = new RuntimeExecutionGate();
        var noopForeign = grant(gate2, "b-foreign-noop", PathKind.LINEARIZABLE_LOCAL, false);
        assertTrue(gate2.withdrawUnused(noopForeign));
        gate2.beginDrain();
        var noopProof = NoOpClosureProof.forPermit(noopForeign, "d".repeat(64), 9L);
        assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                gate2.retire(noopForeign, PermitOutcome.NO_OP, 9L, noopProof));
        assertFalse(noopForeign.isRetired());

        // FAILED_PRE_HANDOFF retire of non-terminable: rejected while draining,
        // allowed for a terminable permit in the same state.
        assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                gate2.retire(noopForeign, PermitOutcome.FAILED_PRE_HANDOFF, -1L, null));

        var gate3 = new RuntimeExecutionGate();
        var terminable = grant(gate3, "b-term-failed", PathKind.EXTERNAL_HANDOFF, true);
        gate3.beginDrain();
        assertEquals(RetireResult.RETIRED,
                gate3.retire(terminable, PermitOutcome.FAILED_PRE_HANDOFF, -1L, null));

        // COMMITTED retire of an already-proved non-terminable permit: rejected
        // while draining (proved fact itself is preserved, not retired).
        var gate4 = new RuntimeExecutionGate();
        var provedForeign = grant(gate4, "b-foreign-proved", PathKind.EXTERNAL_HANDOFF, false);
        commitFlow(gate4, provedForeign, 11L);
        gate4.beginDrain();
        assertEquals(RetireResult.REJECTED_PERMIT_STATE, gate4.retireCommitted(provedForeign));
        assertEquals(PermitState.ANCHOR_COMMIT_PROVED, provedForeign.state());
        assertEquals(11L, provedForeign.provedAnchorSeq());
    }

    @Test
    void handedOffPermitCannotBeFakedIntoCommittedOrNoOpAfterHalt() {
        var gate = new RuntimeExecutionGate();
        var permit = grant(gate, "b-fake", PathKind.EXTERNAL_HANDOFF, true);
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(permit, permit.boundHaltEpoch()));
        gate.triggerHalt("halt-before-proof");

        var forgedProof = new NoOpClosureProof(
                permit.permitId(), permit.boundaryId(), permit.attemptId(),
                true, true, true, "e".repeat(64), 3L, true);
        var noopResult = gate.retire(permit, PermitOutcome.NO_OP, 3L, forgedProof);
        assertTrue(noopResult == RetireResult.REJECTED_HALTED
                || noopResult == RetireResult.REJECTED_HALTED_SEALED_UNKNOWN,
                "NO_OP after halt must be rejected, was " + noopResult);
        assertEquals(PermitState.SEALED_HANDED_OFF_UNKNOWN, permit.state());

        var committedResult = gate.retire(permit, PermitOutcome.COMMITTED, 3L, null);
        assertEquals(RetireResult.REJECTED_PERMIT_STATE, committedResult);
        assertEquals(PermitState.SEALED_HANDED_OFF_UNKNOWN, permit.state());
    }

    @Test
    void noOpRetirementRequiresCompleteMatchingProof() {
        var gate = new RuntimeExecutionGate();
        var permit = grant(gate, "b-proof", PathKind.LINEARIZABLE_LOCAL, true);
        assertTrue(gate.withdrawUnused(permit));

        assertEquals(RetireResult.REJECTED_MISSING_NOOP_PROOF,
                gate.retire(permit, PermitOutcome.NO_OP, 4L, null));
        assertFalse(permit.isRetired());

        var incomplete = new NoOpClosureProof(
                permit.permitId(), permit.boundaryId(), permit.attemptId(),
                false, true, true, "f".repeat(64), 4L, true);
        assertEquals(RetireResult.REJECTED_NOOP_PROOF_INCOMPLETE,
                gate.retire(permit, PermitOutcome.NO_OP, 4L, incomplete));

        var wrongBoundary = new NoOpClosureProof(
                permit.permitId(), "other-boundary", permit.attemptId(),
                true, true, true, "f".repeat(64), 4L, true);
        assertEquals(RetireResult.REJECTED_NOOP_PROOF_INCOMPLETE,
                gate.retire(permit, PermitOutcome.NO_OP, 4L, wrongBoundary));

        var wrongSeq = NoOpClosureProof.forPermit(permit, "f".repeat(64), 4L);
        assertEquals(RetireResult.REJECTED_ANCHOR_SEQ_MISMATCH,
                gate.retire(permit, PermitOutcome.NO_OP, 5L, wrongSeq));

        var proof = NoOpClosureProof.forPermit(permit, "f".repeat(64), 4L);
        assertEquals(RetireResult.RETIRED,
                gate.retire(permit, PermitOutcome.NO_OP, 4L, proof));
        // Double retirement is rejected.
        assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                gate.retire(permit, PermitOutcome.NO_OP, 4L, proof));
    }

    @Test
    void failedPreHandoffAndSealedUnknownOutcomesAreIndividual() {
        var gate = new RuntimeExecutionGate();
        var neverStarted = grant(gate, "b-never", PathKind.EXTERNAL_HANDOFF, true);
        assertEquals(RetireResult.RETIRED,
                gate.retire(neverStarted, PermitOutcome.FAILED_PRE_HANDOFF, -1L, null));
        assertEquals(PermitOutcome.FAILED_PRE_HANDOFF, neverStarted.retiredOutcome());
        assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                gate.retire(neverStarted, PermitOutcome.FAILED_PRE_HANDOFF, -1L, null));

        var started = grant(gate, "b-started", PathKind.EXTERNAL_HANDOFF, true);
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(started, started.boundHaltEpoch()));
        assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                gate.retire(started, PermitOutcome.FAILED_PRE_HANDOFF, -1L, null));
        assertEquals(RetireResult.RETIRED,
                gate.retire(started, PermitOutcome.SEALED_UNKNOWN, -1L, null));
        assertTrue(started.isSealedUnknown());
    }

    @Test
    void epochMismatchSealsHandedOffPermitInO1() {
        var gate = new RuntimeExecutionGate();
        var permit = grant(gate, "b-epoch", PathKind.EXTERNAL_HANDOFF, true);
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(permit, permit.boundHaltEpoch()));
        var result = gate.linearizeLocalCommitOrEffect(permit, permit.boundHaltEpoch() + 99,
                LinearizePurpose.SAME_BOUNDARY_TERMINAL);
        assertEquals(LinearizeResult.REJECTED_HALTED_SEALED_UNKNOWN, result);
        assertTrue(permit.isSealedUnknown());
    }

    @Test
    void triggerHaltDoesNotScanPermitsPreservationSealsAfterwards() {
        var gate = new RuntimeExecutionGate();
        var permits = new java.util.ArrayList<EffectLaunchPermit>();
        for (int i = 0; i < 3; i++) {
            var permit = grant(gate, "b-pres-" + i, PathKind.EXTERNAL_HANDOFF, true);
            assertEquals(HandoffResult.HANDED_OFF,
                    gate.handoffExternalEffect(permit, permit.boundHaltEpoch()));
            permits.add(permit);
        }
        gate.triggerHalt("preservation-test");
        // The halt itself performed no scan: permits are untouched until an
        // O(1) check or the separate lock-out preservation pass seals them.
        for (var permit : permits) {
            assertEquals(PermitState.HANDED_OFF_IN_FLIGHT, permit.state());
        }
        assertEquals(3, gate.snapshotForPreservation().size());
        assertEquals(3, gate.sealAllHandedOffUnknownAfterHalt());
        for (var permit : permits) {
            assertTrue(permit.isSealedUnknown());
        }
    }

    @Test
    void localHandoffPathKindIsDistinctAndSealsAsExecUnknown() {
        var gate = new RuntimeExecutionGate();
        var permit = grant(gate, "b-local", PathKind.LINEARIZABLE_LOCAL, true);
        assertEquals(HandoffResult.REJECTED_WRONG_PATH_KIND,
                gate.handoffExternalEffect(permit, permit.boundHaltEpoch()));
        assertEquals(HandoffResult.HANDED_OFF,
                gate.handoffLocalEffect(permit, permit.boundHaltEpoch()));
        assertEquals(PermitState.HANDED_OFF_LOCAL_EXEC, permit.state());
        gate.triggerHalt("local-halt");
        assertEquals(LinearizeResult.REJECTED_HALTED_SEALED_UNKNOWN,
                gate.linearizeLocalCommitOrEffect(permit, permit.boundHaltEpoch(),
                        LinearizePurpose.NEW_WORK));
        assertEquals(PermitState.SEALED_EXEC_UNKNOWN, permit.state());
    }

    @Test
    void permitsRegistryDoesNotGrowAcrossGrantRetireCycles() {
        // P2-1: retiring removes the permit from the live registry, so many
        // grant+retire cycles keep the registry size bounded (here: empty).
        var gate = new RuntimeExecutionGate();
        EffectLaunchPermit lastCommitted = null;
        for (int i = 0; i < 500; i++) {
            var permit = grant(gate, "b-cycle-commit-" + i, PathKind.EXTERNAL_HANDOFF, true);
            commitFlow(gate, permit, (long) i + 1L);
            assertEquals(RetireResult.RETIRED, gate.retireCommitted(permit));
            // Double-retirement is still rejected off the permit object
            // itself, even though it left the registry at retirement.
            assertEquals(RetireResult.REJECTED_PERMIT_STATE, gate.retireCommitted(permit));
            lastCommitted = permit;
        }
        assertEquals(0, gate.livePermitCount(), "retired permits must leave the registry");
        assertTrue(gate.snapshotForPreservation().isEmpty());
        assertTrue(gate.findPermit(lastCommitted.permitId()).isEmpty());
        // Post-commit delivery still works on the caller's held reference.
        assertEquals(DeliveryOutcome.DELIVERY_ALLOWED,
                gate.tryBeginPostCommitDelivery(lastCommitted));

        // FAILED_PRE_HANDOFF cycles are removed the same way.
        EffectLaunchPermit lastFailed = null;
        for (int i = 0; i < 500; i++) {
            var permit = grant(gate, "b-cycle-failed-" + i, PathKind.EXTERNAL_HANDOFF, true);
            assertEquals(RetireResult.RETIRED,
                    gate.retire(permit, PermitOutcome.FAILED_PRE_HANDOFF, -1L, null));
            assertEquals(RetireResult.REJECTED_PERMIT_STATE,
                    gate.retire(permit, PermitOutcome.FAILED_PRE_HANDOFF, -1L, null));
            lastFailed = permit;
        }
        assertEquals(0, gate.livePermitCount());
        assertTrue(gate.findPermit(lastFailed.permitId()).isEmpty());

        // A merely granted (live) permit is still counted exactly once.
        var live = grant(gate, "b-cycle-live", PathKind.EXTERNAL_HANDOFF, true);
        assertEquals(1, gate.livePermitCount());
        assertTrue(gate.findPermit(live.permitId()).isPresent());
    }

    @Test
    void postCommitDeliverySkipsOnHaltWithoutRewritingFact() {
        var gate = new RuntimeExecutionGate();
        var permit = grant(gate, "b-deliver", PathKind.EXTERNAL_HANDOFF, true);
        commitFlow(gate, permit, 11L);
        assertEquals(RetireResult.RETIRED, gate.retireCommitted(permit));
        gate.triggerHalt("halt-after-proof");
        assertEquals(DeliveryOutcome.DELIVERY_SKIPPED_ON_HALT,
                gate.tryBeginPostCommitDelivery(permit));
        assertEquals(PermitState.RETIRED_PROVED, permit.state());
        assertEquals(11L, permit.provedAnchorSeq());
    }
}
