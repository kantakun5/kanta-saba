package dev.fugu.blocks.vm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.BoundaryDomain;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.world.BreakBoundaryTransitions;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.BreakExecutionRequest;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.CaseACloseRequest;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.QuiescentApproval;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.QuiescentClosePlan;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator.QuiescentCloseResult;
import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockScriptAst.Condition;
import dev.fugu.contracts.blocks.BlockScriptAst.ScriptNode;
import dev.fugu.contracts.blocks.BlockScriptAst.Trigger;
import dev.fugu.contracts.blocks.BlockToolKind;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Entry-1/2/3 coordinator over real SQLite (design 2.2.2/R04): 8-state machine,
 * case-A reconcile resource with old drop-fence preservation, and quiescent
 * B1a/B1b/B1c/B2/C classification + close plans (LOCAL_COMMIT never allowed).
 */
class OnBreakScriptCoordinatorTest {
    @TempDir
    Path tempDir;

    private static BlockPhysicsSpec solid() {
        return new BlockPhysicsSpec(BlockRenderLayer.SOLID, 0, true, BlockToolKind.ANY,
                BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
    }

    private static BlockScriptAst breakMessageAst() {
        return BlockScriptAst.of(List.of(
                ScriptNode.message(Trigger.ON_BREAK, Condition.ALWAYS, "broken")));
    }

    private void seedBase(Connection c) throws Exception {
        BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
        BlocksDbTestSupport.insertBlockDef(c, "def1");
    }

    private void seedPlacement(Connection c, String placementId, String dropStatus, String dropBoundaryId,
                               String dropSnapshot, String fireStatus, String scriptBoundaryId,
                               String actor, String token) throws Exception {
        String intentId = "i-" + placementId;
        BlocksDbTestSupport.insertIntent(c, intentId, "b-" + placementId, "BREAK");
        BlocksDbTestSupport.exec(c,
                "INSERT INTO drop_ledger(intent_id, drop_boundary_id, placement_id, placement_gen,"
                        + " block_def_id, payload_json, status) VALUES (?, ?, ?, 1, 'def1', '{}', ?)",
                intentId, dropBoundaryId, placementId, dropStatus);
        BlocksDbTestSupport.exec(c,
                "INSERT INTO break_script_audit(intent_id, script_boundary_id, placement_id, placement_gen,"
                        + " block_def_id, prev_def_revision, prev_cell_state, old_world_uuid, old_x, old_y, old_z,"
                        + " actor_uuid, break_token_json, drop_status_snapshot, fire_status, reason_code,"
                        + " updated_epoch_ms) VALUES (?, ?, ?, 1, 'def1', 1, 'ACTIVE', ?, 10, 64, -5,"
                        + " ?, ?, ?, ?, 'seed', 100)",
                intentId, scriptBoundaryId, placementId, BlocksDbTestSupport.WORLD1,
                actor, token, dropSnapshot, fireStatus);
    }

    private void seedPendingObserved(Connection c) throws Exception {
        seedPlacement(c, "p1", "OBSERVED", "drp:p1:1:a1", "PENDING", "PENDING", null,
                BlocksDbTestSupport.UUID1, "tok");
    }

    private void insertPreCheckpoint(Connection c, long anchorSeq, String boundaryId) throws Exception {
        String digest = "a".repeat(64);
        BlocksDbTestSupport.exec(c,
                "INSERT INTO integrity_checkpoints(anchor_seq, wal_line_seq, boundary_id, boundary_step_seq,"
                        + " boundary_phase, boundary_outcome, boundary_domain, boundary_ref_id, deployment_id,"
                        + " control_epoch, restore_set_id, restore_manifest_sha256, supersedes_restore_set_id,"
                        + " supersedes_anchor_seq, restored_from_local_seq, schema_version,"
                        + " canonical_state_digest, event_chain_digest, prev_chain_digest, core_independent_digest,"
                        + " world_independent_digest, players_independent_digest, gateway_independent_digest,"
                        + " created_epoch_ms) VALUES (?, ?, ?, 1, 'PRE_BOUNDARY', NULL, 'BREAK_SCRIPT', 'p1',"
                        + " 'dep1', 1, 'set1', NULL, NULL, NULL, NULL, 1, ?, ?, ?, ?, ?, ?, ?, 100)",
                anchorSeq, anchorSeq, boundaryId, digest, digest, digest, digest, digest, digest, digest);
    }

    private BreakExecutionRequest.Builder breakRequest(BlockScriptAst ast) {
        return BreakExecutionRequest.builder("p1", 1L, "a1")
                .ast(ast).physics(solid()).visibility("PRIVATE")
                .dropBoundaryAnchorConfirmed(true)
                .definitionLifecycleActive(true)
                .contentRev(1L)
                .actorAliveOnline(true).breakTokenValid(true).placedRowStillExists(false)
                .chunkLoadedOldCoords(true).withinBorderOldCoords(true).sameWorldOldCoords(true)
                .serverTick(100L).chanceRollPercent(50).updatedEpochMs(1_000L);
    }

    private OnBreakScriptCoordinator coordinator(BlocksDatabase db, VmTestFakes.RecordingWorldPort world) {
        return new OnBreakScriptCoordinator(db, new BlockScriptVm(world, new VmTestFakes.RecordingPulsePort()));
    }

    private BreakScriptAuditRecord audit(Connection c, String placementId) throws Exception {
        return new JdbcBreakScriptAuditRepository().find(c, placementId, 1L).orElseThrow();
    }

    // ------------------------------------------------------------ entry 1: VM

    @Test
    void normalEntryFiresAndAwaitsAnchor() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPendingObserved(c);
            var world = new VmTestFakes.RecordingWorldPort();
            OnBreakScriptCoordinator coordinator = coordinator(db, world);

            var result = coordinator.executeOnBreakAfterDropObserved(breakRequest(breakMessageAst()).build());
            assertEquals(BreakFireStatus.FIRED, result.finalStatus());
            assertEquals("brk-vm:p1:1:a1", result.scriptBoundaryId());
            assertEquals(1, result.executedActions());
            assertTrue(result.vmEntered());
            assertEquals(ShortFenceGate.STATE_AWAITING, result.fenceStateAfter());
            assertEquals(1, world.messages.size());

            BreakScriptAuditRecord row = audit(c, "p1");
            assertEquals(BreakFireStatus.FIRED, row.fireStatus());
            assertEquals("OBSERVED", row.dropStatusSnapshot());
            assertEquals(ShortFenceGate.STATE_AWAITING,
                    ShortFenceGate.requireFence(c, result.fenceId()).fenceState());
        }
    }

    @Test
    void reauthorizationDenialClosesPostBoundaryWithZeroActions() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPendingObserved(c);
            var world = new VmTestFakes.RecordingWorldPort();
            OnBreakScriptCoordinator coordinator = coordinator(db, world);

            var result = coordinator.executeOnBreakAfterDropObserved(
                    breakRequest(breakMessageAst()).definitionLifecycleActive(false).build());
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, result.finalStatus());
            assertEquals("brk-vm:p1:1:a1", result.scriptBoundaryId(), "registered id is kept");
            assertEquals(0, result.executedActions());
            assertFalse(result.vmEntered());
            assertTrue(world.messages.isEmpty());
            assertEquals(ShortFenceGate.STATE_AWAITING, result.fenceStateAfter());
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, audit(c, "p1").fireStatus());
            assertTrue(BreakFireStatus.DENIED_POST_BOUNDARY.isStep7ReleaseEligible());
        }
    }

    @Test
    void unknownPartialKeepsFenceActiveAndBlocksLogicalDelete() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPendingObserved(c);
            var world = new VmTestFakes.RecordingWorldPort();
            world.failOnMessage = true;
            OnBreakScriptCoordinator coordinator = coordinator(db, world);

            var result = coordinator.executeOnBreakAfterDropObserved(breakRequest(breakMessageAst()).build());
            assertEquals(BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY, result.finalStatus());
            assertEquals(ShortFenceGate.STATE_ACTIVE, result.fenceStateAfter());
            ShortFenceGate.assertUnknownKeepsActive(c, result.fenceId());
            assertFalse(BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY.isStep7ReleaseEligible());
            assertTrue(BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY.blocksLogicalDelete());

            // Design 3.4 condition 5: unresolved break audits block logical deletion.
            ShortFenceGate.acquireShortTerm(c, "del-fence", "def:def1", "DEF_LIFECYCLE", "del-op-1", null,
                    "del:def1:1:a1", 0L);
            var check = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:1:a1", null);
            assertFalse(check.condition5NoUnresolvedBreakScripts());
            assertFalse(check.allowed());
            assertEquals(1L, new JdbcBreakScriptAuditRepository().countUnresolvedForDef(c, "def1"));
        }
    }

    @Test
    void notEligiblePreBoundaryIsTerminalNoEntry() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "SKIP", null, "SKIP", "NOT_ELIGIBLE_PRE_BOUNDARY", null, null, null);
            var world = new VmTestFakes.RecordingWorldPort();
            OnBreakScriptCoordinator coordinator = coordinator(db, world);

            var result = coordinator.executeOnBreakAfterDropObserved(breakRequest(breakMessageAst()).build());
            assertEquals(BreakFireStatus.NOT_ELIGIBLE_PRE_BOUNDARY, result.finalStatus());
            assertFalse(result.vmEntered());
            assertTrue(world.messages.isEmpty());
            assertEquals(0L, ShortFenceGate.countBlockingShortTerm(c, "brk:p1:1"));
            assertEquals("seed", audit(c, "p1").reasonCode(), "terminal row is never rewritten");
        }
    }

    @Test
    void entry1BlockedWhenDropNotObservedOrAnchorUnconfirmed() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "UNKNOWN", "drp:p1:1:a1", "PENDING", "PENDING", null,
                    BlocksDbTestSupport.UUID1, "tok");
            var world = new VmTestFakes.RecordingWorldPort();
            OnBreakScriptCoordinator coordinator = coordinator(db, world);

            var notObserved = coordinator.executeOnBreakAfterDropObserved(breakRequest(breakMessageAst()).build());
            assertEquals(BreakFireStatus.PENDING, notObserved.finalStatus());
            assertFalse(notObserved.vmEntered());
            assertTrue(notObserved.reasons().toString().contains("DROP_LEDGER_NOT_OBSERVED"));
            BreakScriptAuditRecord row = audit(c, "p1");
            assertEquals(BreakFireStatus.PENDING, row.fireStatus());
            assertNull(row.scriptBoundaryId());
            assertEquals(0L, ShortFenceGate.countBlockingShortTerm(c, "brk:p1:1"));
        }
    }

    // --------------------------------------------------------- entry 2: case A

    private void seedCaseA(Connection c) throws Exception {
        seedPlacement(c, "p1", "UNKNOWN", "drp:p1:1:a1", "PENDING", "PENDING", null,
                BlocksDbTestSupport.UUID1, "tok");
        ShortFenceGate.acquireShortTerm(c, "fence-drop-p1", "drop:p1:1", "DROP", "p1", null,
                "drp:p1:1:a1", 0L);
    }

    private CaseACloseRequest caseARequest() {
        return CaseACloseRequest.builder("p1", 1L, "a1")
                .dropBoundaryAnchorConfirmed(true).gateState(GateState.OPEN).updatedEpochMs(2_000L).build();
    }

    @Test
    void caseAReconcilesViaBrkReconcilePreservingOldDropFence() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedCaseA(c);
            var world = new VmTestFakes.RecordingWorldPort();
            OnBreakScriptCoordinator coordinator = coordinator(db, world);

            var result = coordinator.closePendingAfterDropUnknown(caseARequest());
            assertEquals(OnBreakScriptCoordinator.CaseAOutcome.CLOSED_ABORTED_NO_REPLAY, result.outcome());
            assertEquals(BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, result.finalStatus());
            assertEquals("brk-close:p1:1:a1", result.scriptBoundaryId());
            assertFalse(result.vmEntered(), "case A never enters the VM");
            assertTrue(world.messages.isEmpty());
            assertEquals(ShortFenceGate.STATE_AWAITING, result.reconcileFenceState());
            assertEquals(ShortFenceGate.STATE_ACTIVE, result.oldDropFenceState(),
                    "old drop:* ACTIVE fence is preserved, never seized");

            BreakScriptAuditRecord row = audit(c, "p1");
            assertEquals(BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, row.fireStatus());
            assertEquals("brk-close:p1:1:a1", row.scriptBoundaryId());
            assertEquals(ShortFenceGate.STATE_ACTIVE,
                    ShortFenceGate.requireFence(c, "fence-drop-p1").fenceState());
            assertEquals(1L, ShortFenceGate.countBlockingShortTerm(c, "drop:p1:1"));
            assertEquals(0L, ShortFenceGate.countBlockingShortTerm(c, "brk:p1:1"));
        }
    }

    @Test
    void caseABlockedByExistingPreCreatesNoNewId() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedCaseA(c);
            insertPreCheckpoint(c, 100L, "brk-vm:p1:1:a0");
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());

            var result = coordinator.closePendingAfterDropUnknown(caseARequest());
            assertEquals(OnBreakScriptCoordinator.CaseAOutcome.BLOCKED_PREEXISTING, result.outcome());
            BreakScriptAuditRecord row = audit(c, "p1");
            assertEquals(BreakFireStatus.PENDING, row.fireStatus());
            assertNull(row.scriptBoundaryId(), "no new boundary id may be created");
            assertEquals(0L, ShortFenceGate.countBlockingShortTerm(c, "brk-reconcile:p1:1"));
            assertEquals(ShortFenceGate.STATE_ACTIVE,
                    ShortFenceGate.requireFence(c, "fence-drop-p1").fenceState());
        }
    }

    @Test
    void caseABlockedByExistingBrkFenceAndByClosedGate() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedCaseA(c);
            ShortFenceGate.acquireShortTerm(c, "fence-brk-p1", "brk:p1:1", "BREAK_SCRIPT", "p1", null,
                    "brk-vm:p1:1:a0", 0L);
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());

            var byFence = coordinator.closePendingAfterDropUnknown(caseARequest());
            assertEquals(OnBreakScriptCoordinator.CaseAOutcome.BLOCKED_PREEXISTING, byFence.outcome());
            assertNull(audit(c, "p1").scriptBoundaryId());
            assertEquals(0L, ShortFenceGate.countBlockingShortTerm(c, "brk-reconcile:p1:1"));

            var byGate = coordinator.closePendingAfterDropUnknown(
                    CaseACloseRequest.builder("p1", 1L, "a2").dropBoundaryAnchorConfirmed(true)
                            .gateState(GateState.DRAINING).updatedEpochMs(2_000L).build());
            assertEquals(OnBreakScriptCoordinator.CaseAOutcome.BLOCKED_PRECONDITION, byGate.outcome());
            assertEquals(BreakFireStatus.PENDING, audit(c, "p1").fireStatus());
            assertEquals(ShortFenceGate.STATE_ACTIVE,
                    ShortFenceGate.requireFence(c, "fence-drop-p1").fenceState());
        }
    }

    // ------------------------------------------------ entry 3: quiescent B-cases

    @Test
    void b1aPureNullClassifiesReadOnlyThenClosesWithNewTwoPhaseId() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "PENDING", null, "PENDING", "PENDING", null,
                    BlocksDbTestSupport.UUID1, "tok");
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());

            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.B1A, classification.caseKind());
            // Startup classification is read-only: nothing changed.
            assertEquals(BreakFireStatus.PENDING, audit(c, "p1").fireStatus());
            assertNull(audit(c, "p1").scriptBoundaryId());
            assertEquals(0L, ShortFenceGate.countBlockingShortTerm(c, "brk:p1:1"));

            var approval = new QuiescentApproval("p1", 1L, "m1", null, true);
            QuiescentClosePlan plan = coordinator.planQuiescentClose(classification, approval);
            assertTrue(plan.allowed());
            assertTrue(plan.createsNewBoundaryId());
            assertEquals("brk-maint-close:p1:1:m1", plan.boundaryIdToUse());
            assertEquals(2, plan.committedBoundaryStep());
            assertEquals(BoundaryDomain.BREAK_SCRIPT, plan.boundaryDomain());
            assertFalse(plan.localCommitAllowed(), "LOCAL_COMMIT substitution is forbidden");
            assertTrue(plan.reasonCode().contains("prev_script_boundary_id=NULL"));
            assertTrue(plan.reasonCode().contains("maintBatch=m1"));

            QuiescentCloseResult closed = coordinator.closeResidualInQuiescentMaintenance(approval, 3_000L);
            assertEquals(BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, closed.finalStatus());
            assertEquals(ShortFenceGate.STATE_AWAITING, closed.fenceStateAfter());
            BreakScriptAuditRecord row = audit(c, "p1");
            assertEquals("brk-maint-close:p1:1:m1", row.scriptBoundaryId());
            assertTrue(row.reasonCode().contains("maintBatch=m1"));
        }
    }

    @Test
    void b1bReusesLeftoverBrkCloseIdAndPreservesDropFence() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "UNKNOWN", "drp:p1:1:a1", "PENDING", "PENDING", null,
                    BlocksDbTestSupport.UUID1, "tok");
            insertPreCheckpoint(c, 100L, "brk-close:p1:1:a1");
            ShortFenceGate.acquireShortTerm(c, "fence-rec-p1", "brk-reconcile:p1:1", "BREAK_SCRIPT", "p1",
                    null, "brk-close:p1:1:a1", 0L);
            ShortFenceGate.acquireShortTerm(c, "fence-drop-p1", "drop:p1:1", "DROP", "p1", null,
                    "drp:p1:1:a1", 0L);
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());

            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.B1B, classification.caseKind());
            assertEquals(1, classification.prevMaxStep());

            var approval = new QuiescentApproval("p1", 1L, "m1", "brk-close:p1:1:a1", true);
            QuiescentClosePlan plan = coordinator.planQuiescentClose(classification, approval);
            assertTrue(plan.allowed());
            assertFalse(plan.createsNewBoundaryId(), "B1b must never mint a brk-maint-close id");
            assertEquals("brk-close:p1:1:a1", plan.boundaryIdToUse());
            assertEquals(2, plan.committedBoundaryStep(), "prevMax(1) + 1");

            QuiescentCloseResult closed = coordinator.closeResidualInQuiescentMaintenance(approval, 3_000L);
            assertEquals(BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, closed.finalStatus());
            assertEquals(ShortFenceGate.STATE_AWAITING, closed.fenceStateAfter());
            assertEquals(ShortFenceGate.STATE_ACTIVE, closed.oldDropFenceStateAfter(),
                    "old drop:* fence stays ACTIVE (outside maintenance scope)");
            assertEquals("brk-close:p1:1:a1", audit(c, "p1").scriptBoundaryId());
        }
    }

    @Test
    void b1cRequiresExactOwnershipMatchAndNeverMintsAnotherId() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "PENDING", null, "PENDING", "PENDING", null,
                    BlocksDbTestSupport.UUID1, "tok");
            insertPreCheckpoint(c, 100L, "brk-maint-close:p1:1:m0");
            ShortFenceGate.acquireShortTerm(c, "fence-maint-p1", "brk:p1:1", "BREAK_SCRIPT", "p1", null,
                    "brk-maint-close:p1:1:m0", 0L);
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());

            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.B1C, classification.caseKind());

            // Mismatched approval: blocked plan, zero writes, fence preserved.
            var wrong = new QuiescentApproval("p1", 1L, "m1", "brk-maint-close:p1:1:WRONG", true);
            assertFalse(coordinator.planQuiescentClose(classification, wrong).allowed());
            QuiescentCloseResult blocked = coordinator.closeResidualInQuiescentMaintenance(wrong, 3_000L);
            assertEquals(BreakFireStatus.PENDING, blocked.finalStatus());
            assertNull(audit(c, "p1").scriptBoundaryId());
            assertEquals("seed", audit(c, "p1").reasonCode());
            assertEquals(ShortFenceGate.STATE_ACTIVE,
                    ShortFenceGate.requireFence(c, "fence-maint-p1").fenceState());

            // Exact ownership match: inherits the same id, no new brk-maint-close id.
            var approval = new QuiescentApproval("p1", 1L, "m1", "brk-maint-close:p1:1:m0", true);
            QuiescentClosePlan plan = coordinator.planQuiescentClose(
                    coordinator.classifyResidual(c, "p1", 1L), approval);
            assertTrue(plan.allowed());
            assertFalse(plan.createsNewBoundaryId());
            assertEquals("brk-maint-close:p1:1:m0", plan.boundaryIdToUse());
            QuiescentCloseResult closed = coordinator.closeResidualInQuiescentMaintenance(approval, 3_100L);
            assertEquals(BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, closed.finalStatus());
            assertEquals("brk-maint-close:p1:1:m0", audit(c, "p1").scriptBoundaryId());
            assertEquals(ShortFenceGate.STATE_AWAITING, closed.fenceStateAfter());
        }
    }

    @Test
    void b2ReservedInheritsOriginalBoundaryId() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "BOUNDARY_RESERVED",
                    "brk-vm:p1:1:a1", BlocksDbTestSupport.UUID1, "tok");
            insertPreCheckpoint(c, 100L, "brk-vm:p1:1:a1");
            ShortFenceGate.acquireShortTerm(c, "fence-brk-p1", "brk:p1:1", "BREAK_SCRIPT", "p1", null,
                    "brk-vm:p1:1:a1", 0L);
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());

            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.B2, classification.caseKind());
            var approval = new QuiescentApproval("p1", 1L, "m1", "brk-vm:p1:1:a1", true);
            QuiescentClosePlan plan = coordinator.planQuiescentClose(classification, approval);
            assertTrue(plan.allowed());
            assertFalse(plan.createsNewBoundaryId());
            assertEquals("brk-vm:p1:1:a1", plan.boundaryIdToUse());

            QuiescentCloseResult closed = coordinator.closeResidualInQuiescentMaintenance(approval, 3_000L);
            assertEquals(BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, closed.finalStatus());
            assertEquals(ShortFenceGate.STATE_AWAITING, closed.fenceStateAfter());
            assertEquals("brk-vm:p1:1:a1", audit(c, "p1").scriptBoundaryId());
            assertFalse(BoundaryDomain.BREAK_SCRIPT.allowsLocalCommit());
        }
    }

    @Test
    void caseCExecutingBecomesUnknownPartialAndProtectsDefinition() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "EXECUTING",
                    "brk-vm:p1:1:a1", BlocksDbTestSupport.UUID1, "tok");
            insertPreCheckpoint(c, 100L, "brk-vm:p1:1:a1");
            ShortFenceGate.acquireShortTerm(c, "fence-brk-p1", "brk:p1:1", "BREAK_SCRIPT", "p1", null,
                    "brk-vm:p1:1:a1", 0L);
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());

            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.C, classification.caseKind());
            // Read-only startup classification changed nothing.
            assertEquals(BreakFireStatus.EXECUTING, audit(c, "p1").fireStatus());
            assertEquals(ShortFenceGate.STATE_ACTIVE,
                    ShortFenceGate.requireFence(c, "fence-brk-p1").fenceState());

            var approval = new QuiescentApproval("p1", 1L, "m1", "brk-vm:p1:1:a1", true);
            QuiescentClosePlan plan = coordinator.planQuiescentClose(classification, approval);
            assertTrue(plan.allowed());
            assertEquals(BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY, plan.targetStatus());
            assertEquals("MAINT_UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY", plan.boundaryOutcome());
            assertTrue(plan.keepsBreakFenceActive());
            assertFalse(plan.marksBreakFenceAwaitingAnchor());

            QuiescentCloseResult closed = coordinator.closeResidualInQuiescentMaintenance(approval, 3_000L);
            assertEquals(BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY, closed.finalStatus());
            assertEquals(ShortFenceGate.STATE_ACTIVE, closed.fenceStateAfter());
            ShortFenceGate.assertUnknownKeepsActive(c, "fence-brk-p1");

            // UNKNOWN_PARTIAL is a firing label, not a protection terminal.
            ShortFenceGate.acquireShortTerm(c, "del-fence", "def:def1", "DEF_LIFECYCLE", "del-op-1", null,
                    "del:def1:1:a1", 0L);
            var check = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:1:a1", null);
            assertFalse(check.condition5NoUnresolvedBreakScripts());
            assertFalse(check.allowed());
            assertEquals(Optional.of("OBSERVED"),
                    new JdbcBreakScriptAuditRepository().findDropStatus(c, "p1", 1L));
        }
    }

    @Test
    void transitionTablesUnifiedExecutingOnlyUnknownAndZeroEffectDenial() {
        // P-2 #5: BOUNDARY_RESERVED -> UNKNOWN_PARTIAL is not a designed path in either
        // table; UNKNOWN is reachable only via EXECUTING.
        assertFalse(BreakFireStatus.BOUNDARY_RESERVED
                .canTransitionTo(BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY));
        assertFalse(BreakBoundaryTransitions.canTransitionFire(
                BreakBoundaryTransitions.FireStatus.BOUNDARY_RESERVED,
                BreakBoundaryTransitions.FireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY));
        assertTrue(BreakFireStatus.EXECUTING
                .canTransitionTo(BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY));
        assertTrue(BreakBoundaryTransitions.canTransitionFire(
                BreakBoundaryTransitions.FireStatus.EXECUTING,
                BreakBoundaryTransitions.FireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY));
        // P-2 #1 / Re-Patrol P-2: EXECUTING -> DENIED_POST_BOUNDARY is absent from
        // both unconditional 2-arg tables; only the executed-aware overloads permit
        // it, and only as the zero-effect denial (executed == 0).
        assertFalse(BreakFireStatus.EXECUTING
                .canTransitionTo(BreakFireStatus.DENIED_POST_BOUNDARY));
        assertFalse(BreakBoundaryTransitions.canTransitionFire(
                BreakBoundaryTransitions.FireStatus.EXECUTING,
                BreakBoundaryTransitions.FireStatus.DENIED_POST_BOUNDARY));
        assertTrue(BreakFireStatus.EXECUTING
                .canTransitionTo(BreakFireStatus.DENIED_POST_BOUNDARY, 0));
        assertFalse(BreakFireStatus.EXECUTING
                .canTransitionTo(BreakFireStatus.DENIED_POST_BOUNDARY, 1));
        assertTrue(BreakBoundaryTransitions.canTransitionFire(
                BreakBoundaryTransitions.FireStatus.EXECUTING,
                BreakBoundaryTransitions.FireStatus.DENIED_POST_BOUNDARY, 0));
        assertFalse(BreakBoundaryTransitions.canTransitionFire(
                BreakBoundaryTransitions.FireStatus.EXECUTING,
                BreakBoundaryTransitions.FireStatus.DENIED_POST_BOUNDARY, 1));
        // The two tables are identical for every status pair.
        for (BreakFireStatus from : BreakFireStatus.values()) {
            for (BreakFireStatus to : BreakFireStatus.values()) {
                assertEquals(from.canTransitionTo(to), BreakBoundaryTransitions.canTransitionFire(
                        BreakBoundaryTransitions.FireStatus.valueOf(from.name()),
                        BreakBoundaryTransitions.FireStatus.valueOf(to.name())),
                        from + " -> " + to);
            }
        }
    }

    @Test
    void causalBudgetDenialAfterExecutingClosesDeniedPostBoundary() throws Exception {
        // P-2 #1: VM DENIED (causal budget, executed=0) after EXECUTING must close
        // DENIED_POST_BOUNDARY instead of wedging on an illegal transition.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPendingObserved(c);
            var world = new VmTestFakes.RecordingWorldPort();
            OnBreakScriptCoordinator coordinator = coordinator(db, world);
            var token = new BlockScriptVm.CausalBudgetToken("o", "p1", 1L);
            assertTrue(token.trySpendSteps(255)); // 1 left; a MESSAGE node costs 2.
            var result = coordinator.executeOnBreakAfterDropObserved(
                    breakRequest(breakMessageAst()).causalToken(token).build());
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, result.finalStatus());
            assertEquals(0, result.executedActions());
            assertTrue(result.vmEntered());
            assertEquals(ShortFenceGate.STATE_AWAITING, result.fenceStateAfter());
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, audit(c, "p1").fireStatus());
            assertTrue(world.messages.isEmpty());
        }
    }

    private static BlockScriptVm.VmExecutionRequest withChunkLoaded(
            BlockScriptVm.VmExecutionRequest r, boolean chunkLoaded) {
        return BlockScriptVm.VmExecutionRequest.builder(r.trigger())
                .subjectKind(r.subjectKind()).actorUuid(r.actorUuid())
                .worldUuid(r.worldUuid()).worldName(r.worldName())
                .coords(r.x(), r.y(), r.z()).blockDefId(r.blockDefId()).creatorUuid(r.creatorUuid())
                .lifecycleState(r.lifecycleState()).cellState(r.cellState())
                .revisions(r.placedDefRevision(), r.contentRev()).visibility(r.visibility())
                .actorAliveOnline(r.actorAliveOnline()).chunkLoaded(chunkLoaded)
                .withinBorder(r.withinBorder()).sameWorld(r.sameWorld())
                .breakTokenValid(r.breakTokenValid()).frozenRecordPresent(r.frozenRecordPresent())
                .placedRowAbsent(r.placedRowAbsent()).inventoryItemMatches(r.inventoryItemMatches())
                .teleportSafety(r.teleportSafety()).physics(r.physics())
                .placement(r.placementId(), r.placementGen()).serverTick(r.serverTick())
                .causalToken(r.causalToken()).chanceRollPercent(r.chanceRollPercent())
                .build();
    }

    @Test
    void allActionsDeniedAfterExecutingClosesDeniedPostBoundary() throws Exception {
        // P-2 #1: COMPLETED_WITH_DENIALS with executed=0 (the per-action fresh
        // re-read reports the chunk unloaded, so the only action is denied at apply
        // time) closes DENIED_POST_BOUNDARY from EXECUTING.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPendingObserved(c);
            var world = new VmTestFakes.RecordingWorldPort();
            world.refreshHook = request -> Optional.of(withChunkLoaded(request, false));
            OnBreakScriptCoordinator coordinator = coordinator(db, world);
            var result = coordinator.executeOnBreakAfterDropObserved(breakRequest(breakMessageAst()).build());
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, result.finalStatus());
            assertEquals(0, result.executedActions());
            assertTrue(result.vmEntered());
            assertTrue(world.messages.isEmpty());
            assertTrue(result.reasons().toString().contains("DENIED_POST_BOUNDARY"));
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, audit(c, "p1").fireStatus());
            assertEquals(ShortFenceGate.STATE_AWAITING, result.fenceStateAfter());
        }
    }

    @Test
    void tickBudgetSkipAfterExecutingClosesDeniedPostBoundary() throws Exception {
        // P-2 #1: SKIPPED_TICK_BUDGET (executed=0) after EXECUTING closes DENIED.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPendingObserved(c);
            var world = new VmTestFakes.RecordingWorldPort();
            BlockScriptVm vm = new BlockScriptVm(world, new VmTestFakes.RecordingPulsePort());
            OnBreakScriptCoordinator coordinator = new OnBreakScriptCoordinator(db, vm);
            var direct = BlockScriptVm.VmExecutionRequest.builder(Trigger.ON_BREAK)
                    .actorUuid(BlocksDbTestSupport.UUID1)
                    .worldUuid(BlocksDbTestSupport.WORLD1).worldName(BlocksDbTestSupport.WORLD1)
                    .coords(10, 64, -5).blockDefId("def1")
                    .lifecycleState(dev.fugu.contracts.blocks.BlockLifecycleState.ACTIVE)
                    .cellState("ACTIVE").revisions(1L, 1L).visibility("PRIVATE")
                    .actorAliveOnline(true).chunkLoaded(true).withinBorder(true).sameWorld(true)
                    .breakTokenValid(true).frozenRecordPresent(true).placedRowAbsent(true)
                    .physics(solid()).placement("p1", 1L).serverTick(100L).chanceRollPercent(50)
                    .build();
            for (int i = 0; i < 64; i++) {
                assertEquals(BlockScriptVm.VmOutcome.COMPLETED,
                        vm.execute(breakMessageAst(), direct).outcome());
            }
            var result = coordinator.executeOnBreakAfterDropObserved(breakRequest(breakMessageAst()).build());
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, result.finalStatus());
            assertEquals(0, result.executedActions());
            assertTrue(result.reasons().toString().contains("SKIPPED_TICK_BUDGET"));
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, audit(c, "p1").fireStatus());
        }
    }

    @Test
    void breakRequestVisibilityIsMandatory() {
        // P-2 #9: the compatible builder fails explicitly without visibility, and an
        // unknown visibility value is rejected at construction.
        assertThrows(IllegalArgumentException.class, () ->
                BreakExecutionRequest.builder("p1", 1L, "a1")
                        .ast(breakMessageAst()).physics(solid())
                        .dropBoundaryAnchorConfirmed(true).contentRev(1L)
                        .serverTick(100L).updatedEpochMs(1_000L).build());
        assertThrows(IllegalArgumentException.class, () ->
                breakRequest(breakMessageAst()).visibility("SECRET").build());
        assertThrows(IllegalArgumentException.class, () ->
                breakRequest(breakMessageAst()).visibility((String) null).build());
        // PUBLIC is accepted and flows through a normal firing.
        assertEquals("PUBLIC", breakRequest(breakMessageAst()).visibility("PUBLIC").build().visibility());
    }

    @Test
    void entry3MultipleOrMixedPreBlocksWithoutFirstPick() throws Exception {
        // P-2 #4: two brk-close PREs, or a brk-close + brk-maint-close mix, classify
        // BLOCKED — the first matching PRE is never silently inherited.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "UNKNOWN", "drp:p1:1:a1", "PENDING", "PENDING", null,
                    BlocksDbTestSupport.UUID1, "tok");
            insertPreCheckpoint(c, 100L, "brk-close:p1:1:a1");
            insertPreCheckpoint(c, 101L, "brk-close:p1:1:a2");
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());
            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.BLOCKED, classification.caseKind());
            var approval = new QuiescentApproval("p1", 1L, "m1", "brk-close:p1:1:a1", true);
            assertFalse(coordinator.planQuiescentClose(classification, approval).allowed());
            var closed = coordinator.closeResidualInQuiescentMaintenance(approval, 3_000L);
            assertEquals(BreakFireStatus.PENDING, closed.finalStatus());
            assertEquals(BreakFireStatus.PENDING, audit(c, "p1").fireStatus());
            assertNull(audit(c, "p1").scriptBoundaryId());
        }
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir.resolve("mixed"))) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "PENDING", null, "PENDING", "PENDING", null,
                    BlocksDbTestSupport.UUID1, "tok");
            insertPreCheckpoint(c, 100L, "brk-close:p1:1:a1");
            insertPreCheckpoint(c, 101L, "brk-maint-close:p1:1:m0");
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.BLOCKED,
                    coordinator.classifyResidual(c, "p1", 1L).caseKind());
            var approval = new QuiescentApproval("p1", 1L, "m1", "brk-maint-close:p1:1:m0", true);
            assertFalse(coordinator.planQuiescentClose(
                    coordinator.classifyResidual(c, "p1", 1L), approval).allowed());
            assertEquals(BreakFireStatus.PENDING,
                    coordinator.closeResidualInQuiescentMaintenance(approval, 3_000L).finalStatus());
            assertNull(audit(c, "p1").scriptBoundaryId());
        }
    }

    @Test
    void entry3InheritanceRequiresExactApprovedPrevBoundaryIdForB1bB2AndC() throws Exception {
        // P-2 #4: B1b/B2/C inheritance requires approvedPrevBoundaryId == inherited id.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "UNKNOWN", "drp:p1:1:a1", "PENDING", "PENDING", null,
                    BlocksDbTestSupport.UUID1, "tok");
            insertPreCheckpoint(c, 100L, "brk-close:p1:1:a1");
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());
            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.B1B, classification.caseKind());
            assertFalse(coordinator.planQuiescentClose(classification,
                    new QuiescentApproval("p1", 1L, "m1", null, true)).allowed(),
                    "B1b with null approvedPrev must block");
            assertFalse(coordinator.planQuiescentClose(classification,
                    new QuiescentApproval("p1", 1L, "m1", "brk-close:p1:1:WRONG", true)).allowed());
            var blocked = coordinator.closeResidualInQuiescentMaintenance(
                    new QuiescentApproval("p1", 1L, "m1", null, true), 3_000L);
            assertEquals(BreakFireStatus.PENDING, blocked.finalStatus());
            assertNull(audit(c, "p1").scriptBoundaryId());
        }
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir.resolve("b2c"))) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "BOUNDARY_RESERVED",
                    "brk-vm:p1:1:a1", BlocksDbTestSupport.UUID1, "tok");
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());
            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.B2, classification.caseKind());
            assertFalse(coordinator.planQuiescentClose(classification,
                    new QuiescentApproval("p1", 1L, "m1", null, true)).allowed(),
                    "B2 with null approvedPrev must block");
            assertFalse(coordinator.planQuiescentClose(classification,
                    new QuiescentApproval("p1", 1L, "m1", "brk-vm:p1:1:WRONG", true)).allowed());
            assertEquals(BreakFireStatus.BOUNDARY_RESERVED,
                    coordinator.closeResidualInQuiescentMaintenance(
                            new QuiescentApproval("p1", 1L, "m1", null, true), 3_000L).finalStatus());
        }
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir.resolve("case-c"))) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "EXECUTING",
                    "brk-vm:p1:1:a1", BlocksDbTestSupport.UUID1, "tok");
            OnBreakScriptCoordinator coordinator = coordinator(db, new VmTestFakes.RecordingWorldPort());
            var classification = coordinator.classifyResidual(c, "p1", 1L);
            assertEquals(OnBreakScriptCoordinator.QuiescentCase.C, classification.caseKind());
            assertFalse(coordinator.planQuiescentClose(classification,
                    new QuiescentApproval("p1", 1L, "m1", "brk-vm:p1:1:WRONG", true)).allowed(),
                    "C with mismatched approvedPrev must block");
            assertEquals(BreakFireStatus.EXECUTING,
                    coordinator.closeResidualInQuiescentMaintenance(
                            new QuiescentApproval("p1", 1L, "m1", null, true), 3_000L).finalStatus());
            assertEquals(BreakFireStatus.EXECUTING, audit(c, "p1").fireStatus());
        }
    }

    @Test
    void executingToDeniedRejectedAtRepositoryCasWhenExecutedPositive() throws Exception {
        // Re-Patrol P-2 #1: the CAS persistence layer itself enforces
        // executedActions == 0 for EXECUTING -> DENIED_POST_BOUNDARY.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "EXECUTING",
                    "brk-vm:p1:1:a1", BlocksDbTestSupport.UUID1, "tok");
            var repo = new JdbcBreakScriptAuditRepository();
            assertThrows(IllegalStateException.class, () -> repo.transitionCas(c, "p1", 1L,
                    BreakFireStatus.EXECUTING, BreakFireStatus.DENIED_POST_BOUNDARY,
                    "brk-vm:p1:1:a1", "deny-after-effects", 1, 9_999L));
            assertEquals(BreakFireStatus.EXECUTING, audit(c, "p1").fireStatus(),
                    "rejected CAS leaves EXECUTING untouched");
            assertEquals("seed", audit(c, "p1").reasonCode());
            // Zero-effect denial succeeds through the same CAS.
            var denied = repo.transitionCas(c, "p1", 1L,
                    BreakFireStatus.EXECUTING, BreakFireStatus.DENIED_POST_BOUNDARY,
                    "brk-vm:p1:1:a1", "deny-zero-effect", 0, 9_999L);
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, denied.fireStatus());
            assertEquals(BreakFireStatus.DENIED_POST_BOUNDARY, audit(c, "p1").fireStatus());
        }
    }

    @Test
    void terminalLabelsCannotBeRewrittenThroughRepository() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            seedBase(c);
            seedPlacement(c, "p1", "OBSERVED", "drp:p1:1:a1", "OBSERVED", "FIRED",
                    "brk-vm:p1:1:a1", BlocksDbTestSupport.UUID1, "tok");
            seedPlacement(c, "p2", "PENDING", null, "PENDING", "PENDING", null,
                    BlocksDbTestSupport.UUID1, "tok");
            var repo = new JdbcBreakScriptAuditRepository();
            assertThrows(IllegalStateException.class, () -> repo.transitionCas(c, "p1", 1L,
                    BreakFireStatus.FIRED, BreakFireStatus.PENDING, null, "rewrite", 0, 9_999L));
            assertThrows(IllegalStateException.class, () -> repo.transitionCas(c, "p2", 1L,
                    BreakFireStatus.PENDING, BreakFireStatus.FIRED, "brk-vm:p2:1:a1", "skip", 0, 9_999L));
            assertEquals(BreakFireStatus.FIRED, audit(c, "p1").fireStatus());
            assertEquals(BreakFireStatus.PENDING, audit(c, "p2").fireStatus());
            assertEquals(List.of("seed"), List.of(audit(c, "p2").reasonCode()));
        }
    }
}
