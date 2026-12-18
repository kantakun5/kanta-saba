package dev.fugu.blocks.harness.p2probe;

import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Checks;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Live;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * P2-03: live RuntimeExecutionGate OPEN -> DRAINING -> HALTED separation
 * (plan section 3 row 4). The halt is injected last; the post-halt studio
 * rejection is read-only afterwards.
 */
final class CasesGate {

    private CasesGate() {}

    private static Map<String, Object> permitObs(EffectLaunchPermit permit, String label) {
        return ProbeSupport.obs(
                label + "PermitId", permit.permitId(),
                label + "BoundaryId", permit.boundaryId(),
                label + "State", permit.state(),
                label + "EverStarted", Boolean.valueOf(permit.everStarted()),
                label + "RetiredOutcome", permit.retiredOutcome(),
                label + "IsRetired", Boolean.valueOf(permit.isRetired()),
                label + "BoundHaltEpoch", Long.valueOf(permit.boundHaltEpoch()));
    }

    private static Map<String, Object> merge(Map<String, Object> a, Map<String, Object> b) {
        Map<String, Object> merged = ProbeSupport.obs();
        merged.putAll(a);
        merged.putAll(b);
        return merged;
    }

    static void p2_03RuntimeGate(Live ctx, Checks checks) {
        RuntimeExecutionGate gate = ctx.gate;
        long epochAtStart = gate.haltEpoch();
        checks.add("gate_initially_open",
                gate.state() == GateState.OPEN && epochAtStart == 0L,
                ProbeSupport.obs("gateState", gate.state(),
                        "haltEpoch", Long.valueOf(epochAtStart),
                        "haltReason", gate.haltReason().orElse(null),
                        "livePermitCount", Long.valueOf(gate.livePermitCount())));

        EffectLaunchPermit localStarted = null;
        EffectLaunchPermit externalStarted = null;
        EffectLaunchPermit drainTerminable = null;
        EffectLaunchPermit drainWrongBoundary = null;
        try {
            localStarted = gate.grantPermit("p2-gate-local:a1", "P2_EXECUTE", "P2_TEST",
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "p2-gate-local-attempt", true)
                    .orElseThrow(() -> new IllegalStateException("local grant refused while OPEN"));
            var handoffLocal = gate.handoffLocalEffect(localStarted,
                    localStarted.boundHaltEpoch());
            var linearLocal = gate.linearizeLocalCommitOrEffect(localStarted,
                    localStarted.boundHaltEpoch(),
                    RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL);
            checks.add("open_local_handoff_and_linearize",
                    handoffLocal == RuntimeExecutionGate.HandoffResult.HANDED_OFF
                            && linearLocal == RuntimeExecutionGate.LinearizeResult.LINEARIZED,
                    merge(permitObs(localStarted, "local"),
                            ProbeSupport.obs("handoffLocal", handoffLocal,
                                    "linearizeLocal", linearLocal,
                                    "gateState", gate.state())));
        } catch (Throwable ex) {
            checks.failWithException("open_local_handoff_and_linearize", "OPEN local flow", ex);
        }

        try {
            externalStarted = gate.grantPermit("p2-gate-external:a1", "P2_EXECUTE", "P2_TEST",
                    EffectLaunchPermit.PathKind.EXTERNAL_HANDOFF, "p2-gate-external-attempt", true)
                    .orElseThrow(() -> new IllegalStateException("external grant refused while OPEN"));
            var handoffExternal = gate.handoffExternalEffect(externalStarted,
                    externalStarted.boundHaltEpoch());
            checks.add("open_external_handoff",
                    handoffExternal == RuntimeExecutionGate.HandoffResult.HANDED_OFF,
                    merge(permitObs(externalStarted, "external"),
                            ProbeSupport.obs("handoffExternal", handoffExternal,
                                    "gateState", gate.state())));
        } catch (Throwable ex) {
            checks.failWithException("open_external_handoff", "OPEN external flow", ex);
        }

        try {
            drainTerminable = gate.grantPermit("p2-gate-drain:a1", "P2_EXECUTE", "P2_TEST",
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "p2-gate-drain-attempt", true)
                    .orElseThrow(() -> new IllegalStateException("drain-terminable grant refused"));
            drainWrongBoundary = gate.grantPermit("p2-gate-wrong:a1", "P2_EXECUTE", "P2_TEST",
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "p2-gate-wrong-attempt", false)
                    .orElseThrow(() -> new IllegalStateException("wrong-boundary grant refused"));
            checks.add("permits_granted_before_drain",
                    drainTerminable.state() == EffectLaunchPermit.PermitState.ISSUED
                            && drainWrongBoundary.state() == EffectLaunchPermit.PermitState.ISSUED,
                    merge(permitObs(drainTerminable, "terminable"),
                            permitObs(drainWrongBoundary, "wrongBoundary")));
        } catch (Throwable ex) {
            checks.failWithException("permits_granted_before_drain", "pre-drain grants", ex);
            return;
        }

        // Planned drain: new grants refused, same-boundary terminal only.
        GateState drainedState;
        try {
            drainedState = gate.beginDrain();
        } catch (Throwable ex) {
            checks.failWithException("drain_rejects_new_grants", "beginDrain", ex);
            return;
        }
        try {
            var refusedGrant = gate.grantPermit("p2-gate-late:a1", "P2_EXECUTE", "P2_TEST",
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "p2-gate-late-attempt", true);
            checks.add("drain_rejects_new_grants",
                    drainedState == GateState.DRAINING && refusedGrant.isEmpty(),
                    ProbeSupport.obs("gateState", gate.state(),
                            "grantReturnedPermit", Boolean.valueOf(refusedGrant.isPresent()),
                            "livePermitCount", Long.valueOf(gate.livePermitCount())));
        } catch (Throwable ex) {
            checks.failWithException("drain_rejects_new_grants", "draining grant", ex);
        }

        try {
            var newWork = gate.linearizeLocalCommitOrEffect(drainTerminable,
                    drainTerminable.boundHaltEpoch(),
                    RuntimeExecutionGate.LinearizePurpose.NEW_WORK);
            var wrongBoundary = gate.linearizeLocalCommitOrEffect(drainWrongBoundary,
                    drainWrongBoundary.boundHaltEpoch(),
                    RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL);
            checks.add("drain_rejects_new_work_and_wrong_boundary",
                    newWork == RuntimeExecutionGate.LinearizeResult.REJECTED_DRAINING_NEW_WORK
                            && wrongBoundary == RuntimeExecutionGate.LinearizeResult.REJECTED_DRAINING_WRONG_BOUNDARY,
                    merge(ProbeSupport.obs("newWorkResult", newWork,
                                    "wrongBoundaryResult", wrongBoundary,
                                    "gateState", gate.state()),
                            merge(permitObs(drainTerminable, "terminable"),
                                    permitObs(drainWrongBoundary, "wrongBoundary"))));
        } catch (Throwable ex) {
            checks.failWithException("drain_rejects_new_work_and_wrong_boundary",
                    "draining linearize", ex);
        }

        try {
            var terminal = gate.linearizeLocalCommitOrEffect(drainTerminable,
                    drainTerminable.boundHaltEpoch(),
                    RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL);
            var handoffDraining = gate.handoffLocalEffect(drainWrongBoundary,
                    drainWrongBoundary.boundHaltEpoch());
            checks.add("drain_allows_same_boundary_terminal_handoff_rejected",
                    terminal == RuntimeExecutionGate.LinearizeResult.LINEARIZED
                            && handoffDraining == RuntimeExecutionGate.HandoffResult.REJECTED_DRAINING,
                    merge(ProbeSupport.obs("sameBoundaryTerminal", terminal,
                                    "handoffWhileDraining", handoffDraining,
                                    "gateState", gate.state()),
                            merge(permitObs(drainTerminable, "terminable"),
                                    permitObs(drainWrongBoundary, "wrongBoundary"))));
        } catch (Throwable ex) {
            checks.failWithException("drain_allows_same_boundary_terminal_handoff_rejected",
                    "draining terminal/handoff", ex);
        }

        // Preservation enumeration runs outside the halt decision.
        try {
            var snapshot = gate.snapshotForPreservation();
            List<String> permitIds = snapshot.stream().map(EffectLaunchPermit::permitId).toList();
            boolean containsAll = List.of(localStarted, externalStarted, drainTerminable,
                    drainWrongBoundary).stream()
                    .allMatch(p -> p != null && permitIds.contains(p.permitId()));
            checks.add("snapshot_for_preservation_enumerates_live_permits_before_halt",
                    containsAll,
                    ProbeSupport.obs("snapshotSize", Long.valueOf(snapshot.size()),
                            "permitIds", permitIds,
                            "gateState", gate.state()));
        } catch (Throwable ex) {
            checks.failWithException(
                    "snapshot_for_preservation_enumerates_live_permits_before_halt",
                    "snapshotForPreservation", ex);
        }

        // Irreversible halt overwrites DRAINING; measure the O(1) decision.
        long epochBeforeHalt = gate.haltEpoch();
        long haltStartNanos = System.nanoTime();
        long haltEpochAfter;
        Map<String, Object> afterLinearize = ProbeSupport.obs();
        RuntimeExecutionGate.LinearizeResult postHaltLinearize = null;
        RuntimeExecutionGate.LinearizeResult postHaltExternalLinearize = null;
        try {
            haltEpochAfter = gate.triggerHalt("HALTED_P2_RUNTIME_GATE_PROBE");
        } catch (Throwable ex) {
            long elapsedNanos = System.nanoTime() - haltStartNanos;
            checks.add("trigger_halt_overwrites_draining_o1", false, ProbeSupport.obs(
                    "exception", ProbeSupport.err(ex), "elapsedNanos", Long.valueOf(elapsedNanos)));
            return;
        }
        long elapsedNanos = System.nanoTime() - haltStartNanos;
        try {
            if (localStarted != null) {
                postHaltLinearize = gate.linearizeLocalCommitOrEffect(localStarted,
                        localStarted.boundHaltEpoch(),
                        RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL);
            }
            if (externalStarted != null) {
                postHaltExternalLinearize = gate.linearizeLocalCommitOrEffect(externalStarted,
                        externalStarted.boundHaltEpoch(),
                        RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL);
            }
            afterLinearize = merge(permitObs(localStarted, "local"),
                    permitObs(externalStarted, "external"));
        } catch (Throwable ex) {
            afterLinearize = ProbeSupport.obs("postHaltLinearizeException", ProbeSupport.err(ex));
        }
        Map<String, Object> haltObserved = merge(ProbeSupport.obs(
                        "gateStateBeforeHalt", "DRAINING",
                        "gateState", gate.state(),
                        "epochBefore", Long.valueOf(epochBeforeHalt),
                        "haltEpochReturned", Long.valueOf(haltEpochAfter),
                        "haltEpochAfter", Long.valueOf(gate.haltEpoch()),
                        "haltReason", gate.haltReason().orElse(null),
                        "triggerHaltElapsedNanos", Long.valueOf(elapsedNanos),
                        "triggerHaltElapsedMs", Long.valueOf(elapsedNanos / 1_000_000L),
                        "postHaltLocalLinearize", postHaltLinearize,
                        "postHaltExternalLinearize", postHaltExternalLinearize),
                afterLinearize);
        checks.add("trigger_halt_overwrites_draining_o1",
                gate.state() == GateState.HALTED
                        && gate.haltEpoch() == epochBeforeHalt + 1L
                        && elapsedNanos < 2_000_000_000L
                        && postHaltLinearize == RuntimeExecutionGate.LinearizeResult.REJECTED_HALTED_SEALED_UNKNOWN
                        && postHaltExternalLinearize == RuntimeExecutionGate.LinearizeResult.REJECTED_HALTED_SEALED_UNKNOWN
                        && localStarted != null && localStarted.isSealedUnknown()
                        && externalStarted != null && externalStarted.isSealedUnknown(),
                haltObserved);

        // Preservation sealing after halt (separate O(P) pass, lock-out).
        try {
            int sealed = gate.sealAllHandedOffUnknownAfterHalt();
            var snapshotAfter = gate.snapshotForPreservation();
            List<String> snapshotAfterIds = snapshotAfter.stream()
                    .map(EffectLaunchPermit::permitId).toList();
            boolean snapshotAfterContainsAll = List.of(localStarted, externalStarted,
                            drainTerminable, drainWrongBoundary).stream()
                    .allMatch(p -> p != null && snapshotAfterIds.contains(p.permitId()));
            boolean localSealed = localStarted != null && localStarted.isSealedUnknown();
            boolean externalSealed = externalStarted != null && externalStarted.isSealedUnknown();
            boolean terminableSealed = drainTerminable != null
                    && drainTerminable.isSealedUnknown();
            checks.add("seal_all_handed_off_unknown_after_halt",
                    localSealed && externalSealed && terminableSealed && sealed >= 1
                            && snapshotAfterContainsAll,
                    merge(ProbeSupport.obs(
                                    "sealedByThisPass", Long.valueOf(sealed),
                                    "snapshotAfterSize", Long.valueOf(snapshotAfter.size()),
                                    "snapshotAfterPermitIds", snapshotAfterIds,
                                    "snapshotAfterContainsAllLivePermits",
                                    Boolean.valueOf(snapshotAfterContainsAll),
                                    "gateState", gate.state()),
                            merge(permitObs(localStarted, "local"),
                                    merge(permitObs(externalStarted, "external"),
                                            merge(permitObs(drainTerminable, "terminable"),
                                                    permitObs(drainWrongBoundary, "wrongBoundary"))))));
        } catch (Throwable ex) {
            checks.failWithException("seal_all_handed_off_unknown_after_halt",
                    "sealAllHandedOffUnknownAfterHalt", ex);
        }

        // Post-halt live operations are refused with zero durable writes.
        try {
            long intentsBefore = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_block_intents WHERE intent_id = 'p2-gate-posthalt'");
            long checkpointsBefore = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM integrity_checkpoints");
            ProbeSupport.WorldInfo world = ctx.world();
            String actor = ProbeSupport.probeActor(3);
            Throwable failure = null;
            try {
                ctx.physicalAuthority.beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                        "p2-gate-posthalt", "phys:p2-gate-posthalt", actor, "nonce-p2-gate-posthalt",
                        new WorldCell(world.uuid(), 70, 64, 70), world.key(), "defp203",
                        "expected-v1", "{}", ProbeSupport.SHA_D, "fence-p2-gate-posthalt",
                        ProbeSupport.nowSec(), ProbeSupport.nowMs()));
            } catch (Throwable ex) {
                failure = ex;
            }
            long intentsAfter = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_block_intents WHERE intent_id = 'p2-gate-posthalt'");
            long checkpointsAfter = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM integrity_checkpoints");
            var lateGrant = gate.grantPermit("p2-gate-posthalt-grant", "P2_EXECUTE", "P2_TEST",
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "p2-gate-posthalt-attempt", true);
            checks.add("post_halt_studio_operation_rejected_zero_writes",
                    failure != null && intentsBefore == 0L && intentsAfter == 0L
                            && checkpointsBefore == checkpointsAfter && lateGrant.isEmpty(),
                    ProbeSupport.obs(
                            "beginPlaceException", failure == null ? null : ProbeSupport.err(failure),
                            "intentRowsBefore", Long.valueOf(intentsBefore),
                            "intentRowsAfter", Long.valueOf(intentsAfter),
                            "checkpointRowsBefore", Long.valueOf(checkpointsBefore),
                            "checkpointRowsAfter", Long.valueOf(checkpointsAfter),
                            "lateGrantPresent", Boolean.valueOf(lateGrant.isPresent()),
                            "gateState", gate.state(),
                            "haltReason", gate.haltReason().orElse(null)));
        } catch (Throwable ex) {
            checks.failWithException("post_halt_studio_operation_rejected_zero_writes",
                    "post-halt beginPlace", ex);
        }
    }
}
