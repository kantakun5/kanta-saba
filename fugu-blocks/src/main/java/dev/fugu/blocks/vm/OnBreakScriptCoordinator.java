package dev.fugu.blocks.vm;

import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.BoundaryDomain;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.vm.BlockScriptVm.AuthorizationResult;
import dev.fugu.blocks.vm.BlockScriptVm.CausalBudgetToken;
import dev.fugu.blocks.vm.BlockScriptVm.VmExecutionRequest;
import dev.fugu.blocks.vm.BlockScriptVm.VmExecutionResult;
import dev.fugu.blocks.vm.BlockScriptVm.VmOutcome;
import dev.fugu.blocks.vm.VmAuditRepository.CheckpointRef;
import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockVisibility;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockScriptAst.Trigger;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * ON_BREAK independent boundary-3 coordinator (design 2.2.1/4.3, R04): the eight-state
 * {@code break_script_audit} machine with three strictly separated entries.
 *
 * <ol>
 *   <li><b>Entry 1, normal VM</b> ({@link #executeOnBreakAfterDropObserved}): boundary-2
 *       {@code OBSERVED} anchor confirmed -&gt; {@code PENDING->BOUNDARY_RESERVED} (+brk fence)
 *       -&gt; frozen-evidence re-authorization -&gt; {@code DENIED_POST_BOUNDARY} (0 actions,
 *       fence awaiting) or {@code EXECUTING} -&gt; VM -&gt; {@code FIRED} /
 *       {@code UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY} (fence stays ACTIVE, step-7 excluded,
 *       logical deletion stays blocked).</li>
 *   <li><b>Entry 2, running case A</b> ({@link #closePendingAfterDropUnknown}): after a
 *       boundary-2 {@code UNKNOWN}, pre-inspects old PRE/fences first; only with zero
 *       pre-existing {@code brk:} PRE/fences and an OPEN gate it closes the pending audit
 *       through the dedicated {@code brk-reconcile:} resource as
 *       {@code ABORTED_NO_REPLAY_PRE_EXEC} -- never seizing the old {@code drop:} fence,
 *       never opening publication, never entering the VM.</li>
 *   <li><b>Entry 3, stopped quiescent maintenance</b> ({@link #classifyResidual} +
 *       {@link #planQuiescentClose} + {@link #closeResidualInQuiescentMaintenance}):
 *       B1a (pure NULL, new {@code brk-maint-close:} two-phase), B1b (leftover
 *       {@code brk-close:} PRE reused), B1c (own maintenance PRE reused only on exact
 *       approval-scope ownership match), B2 ({@code BOUNDARY_RESERVED} id reused),
 *       C ({@code EXECUTING} id reused into UNKNOWN_PARTIAL, fence ACTIVE kept).
 *       {@code LOCAL_COMMIT} substitution is structurally impossible here
 *       ({@code boundary_domain=BREAK_SCRIPT} never allows it).</li>
 * </ol>
 *
 * <p>Normal startup may only call the read-only classifier: Wave 2 startup performs zero
 * implicit maintenance writes, replays and fence seizures. Durable checkpoint/anchor
 * recording of the PRE/COMMITTED steps named in a {@link QuiescentClosePlan} is owned by
 * the B4 anchor lane; this coordinator owns the audit-row and fence transitions inside
 * single-writer transactions via {@link BlocksDatabase}.
 */
public final class OnBreakScriptCoordinator {

    public static final BoundaryDomain BOUNDARY_DOMAIN = BoundaryDomain.BREAK_SCRIPT;

    // ------------------------------------------------------------------ requests

    /** Entry-1 request. Boolean evidence defaults fail-closed in the builder. */
    public record BreakExecutionRequest(
            String placementId,
            long placementGen,
            String attemptId,
            BlockScriptAst ast,
            BlockPhysicsSpec physics,
            boolean dropBoundaryAnchorConfirmed,
            boolean definitionLifecycleActive,
            long contentRev,
            boolean actorAliveOnline,
            boolean breakTokenValid,
            boolean placedRowStillExists,
            boolean chunkLoadedOldCoords,
            boolean withinBorderOldCoords,
            boolean sameWorldOldCoords,
            long serverTick,
            CausalBudgetToken causalToken,
            int chanceRollPercent,
            long updatedEpochMs,
            String visibility) {

        public BreakExecutionRequest {
            Objects.requireNonNull(placementId, "placementId");
            Objects.requireNonNull(attemptId, "attemptId");
            Objects.requireNonNull(ast, "ast");
            if (placementGen < 1) {
                throw new IllegalArgumentException("placementGen must be >= 1");
            }
            // P-2 #9: visibility is mandatory and must be exactly PRIVATE/PUBLIC —
            // a null visibility can never reach VM authorization as "unspecified".
            if (visibility == null) {
                throw new IllegalArgumentException(
                        "visibility is required (PRIVATE/PUBLIC): unset visibility fails explicitly");
            }
            if (!"PRIVATE".equals(visibility) && !"PUBLIC".equals(visibility)) {
                throw new IllegalArgumentException(
                        "visibility must be PRIVATE or PUBLIC: " + visibility);
            }
        }

        /**
         * Compatibility constructor for the pre-visibility shape. It delegates with a
         * {@code null} visibility and therefore fails explicitly in the canonical
         * constructor — old call sites must supply visibility through the builder.
         */
        public BreakExecutionRequest(
                String placementId, long placementGen, String attemptId, BlockScriptAst ast,
                BlockPhysicsSpec physics, boolean dropBoundaryAnchorConfirmed,
                boolean definitionLifecycleActive, long contentRev, boolean actorAliveOnline,
                boolean breakTokenValid, boolean placedRowStillExists, boolean chunkLoadedOldCoords,
                boolean withinBorderOldCoords, boolean sameWorldOldCoords, long serverTick,
                CausalBudgetToken causalToken, int chanceRollPercent, long updatedEpochMs) {
            this(placementId, placementGen, attemptId, ast, physics, dropBoundaryAnchorConfirmed,
                    definitionLifecycleActive, contentRev, actorAliveOnline, breakTokenValid,
                    placedRowStillExists, chunkLoadedOldCoords, withinBorderOldCoords,
                    sameWorldOldCoords, serverTick, causalToken, chanceRollPercent,
                    updatedEpochMs, null);
        }

        public static Builder builder(String placementId, long placementGen, String attemptId) {
            return new Builder(placementId, placementGen, attemptId);
        }

        public static final class Builder {
            private final String placementId;
            private final long placementGen;
            private final String attemptId;
            private BlockScriptAst ast;
            private BlockPhysicsSpec physics;
            private boolean dropBoundaryAnchorConfirmed;
            private boolean definitionLifecycleActive;
            private long contentRev;
            private boolean actorAliveOnline;
            private boolean breakTokenValid;
            private boolean placedRowStillExists;
            private boolean chunkLoadedOldCoords;
            private boolean withinBorderOldCoords;
            private boolean sameWorldOldCoords;
            private long serverTick;
            private CausalBudgetToken causalToken;
            private int chanceRollPercent;
            private long updatedEpochMs;
            private String visibility;

            private Builder(String placementId, long placementGen, String attemptId) {
                this.placementId = placementId;
                this.placementGen = placementGen;
                this.attemptId = attemptId;
            }

            public Builder ast(BlockScriptAst v) { this.ast = v; return this; }
            public Builder physics(BlockPhysicsSpec v) { this.physics = v; return this; }
            public Builder dropBoundaryAnchorConfirmed(boolean v) { this.dropBoundaryAnchorConfirmed = v; return this; }
            public Builder definitionLifecycleActive(boolean v) { this.definitionLifecycleActive = v; return this; }
            public Builder contentRev(long v) { this.contentRev = v; return this; }
            public Builder actorAliveOnline(boolean v) { this.actorAliveOnline = v; return this; }
            public Builder breakTokenValid(boolean v) { this.breakTokenValid = v; return this; }
            public Builder placedRowStillExists(boolean v) { this.placedRowStillExists = v; return this; }
            public Builder chunkLoadedOldCoords(boolean v) { this.chunkLoadedOldCoords = v; return this; }
            public Builder withinBorderOldCoords(boolean v) { this.withinBorderOldCoords = v; return this; }
            public Builder sameWorldOldCoords(boolean v) { this.sameWorldOldCoords = v; return this; }
            public Builder serverTick(long v) { this.serverTick = v; return this; }
            public Builder causalToken(CausalBudgetToken v) { this.causalToken = v; return this; }
            public Builder chanceRollPercent(int v) { this.chanceRollPercent = v; return this; }
            public Builder updatedEpochMs(long v) { this.updatedEpochMs = v; return this; }
            public Builder visibility(String v) { this.visibility = v; return this; }
            public Builder visibility(BlockVisibility v) {
                this.visibility = v == null ? null : v.name(); return this;
            }

            public BreakExecutionRequest build() {
                if (visibility == null) {
                    // P-2 #9: the compatible builder fails explicitly when visibility
                    // was never supplied, instead of smuggling a null into the VM.
                    throw new IllegalArgumentException(
                            "visibility is required (PRIVATE/PUBLIC): builder.build() without visibility()");
                }
                return new BreakExecutionRequest(placementId, placementGen, attemptId, ast, physics,
                        dropBoundaryAnchorConfirmed, definitionLifecycleActive, contentRev,
                        actorAliveOnline, breakTokenValid, placedRowStillExists, chunkLoadedOldCoords,
                        withinBorderOldCoords, sameWorldOldCoords, serverTick, causalToken,
                        chanceRollPercent, updatedEpochMs, visibility);
            }
        }
    }

    public record BreakExecutionResult(
            BreakFireStatus finalStatus,
            String scriptBoundaryId,
            String fenceId,
            String fenceStateAfter,
            int executedActions,
            boolean vmEntered,
            List<String> reasons) {
        public BreakExecutionResult {
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
        }
    }

    public enum CaseAOutcome {
        CLOSED_ABORTED_NO_REPLAY,
        BLOCKED_PREEXISTING,
        BLOCKED_PRECONDITION,
        BLOCKED_NOT_PENDING
    }

    /** Entry-2 (case A) request. */
    public record CaseACloseRequest(
            String placementId,
            long placementGen,
            String attemptId,
            boolean dropBoundaryAnchorConfirmed,
            GateState gateState,
            long updatedEpochMs) {

        public CaseACloseRequest {
            Objects.requireNonNull(placementId, "placementId");
            Objects.requireNonNull(attemptId, "attemptId");
            if (placementGen < 1) {
                throw new IllegalArgumentException("placementGen must be >= 1");
            }
        }

        public static Builder builder(String placementId, long placementGen, String attemptId) {
            return new Builder(placementId, placementGen, attemptId);
        }

        public static final class Builder {
            private final String placementId;
            private final long placementGen;
            private final String attemptId;
            private boolean dropBoundaryAnchorConfirmed;
            private GateState gateState;
            private long updatedEpochMs;

            private Builder(String placementId, long placementGen, String attemptId) {
                this.placementId = placementId;
                this.placementGen = placementGen;
                this.attemptId = attemptId;
            }

            public Builder dropBoundaryAnchorConfirmed(boolean v) { this.dropBoundaryAnchorConfirmed = v; return this; }
            public Builder gateState(GateState v) { this.gateState = v; return this; }
            public Builder updatedEpochMs(long v) { this.updatedEpochMs = v; return this; }

            public CaseACloseRequest build() {
                return new CaseACloseRequest(placementId, placementGen, attemptId,
                        dropBoundaryAnchorConfirmed, gateState, updatedEpochMs);
            }
        }
    }

    public record CaseACloseResult(
            CaseAOutcome outcome,
            BreakFireStatus finalStatus,
            String scriptBoundaryId,
            String reconcileFenceId,
            String reconcileFenceState,
            String oldDropFenceState,
            boolean vmEntered,
            List<String> reasons) {
        public CaseACloseResult {
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
        }
    }

    /** Quiescent residual classification (design 2.2.2 maintenance table). */
    public enum QuiescentCase { B1A, B1B, B1C, B2, C, NOT_RESIDUAL, BLOCKED }

    public record ResidualClassification(
            QuiescentCase caseKind,
            BreakFireStatus fireStatus,
            String placementId,
            long placementGen,
            String scriptBoundaryId,
            String dropStatus,
            List<String> preBoundaryIds,
            int prevMaxStep,
            String oldDropFenceState,
            List<String> blockingBrkFenceIds) {

        public ResidualClassification {
            preBoundaryIds = preBoundaryIds == null ? List.of() : List.copyOf(preBoundaryIds);
            blockingBrkFenceIds = blockingBrkFenceIds == null ? List.of() : List.copyOf(blockingBrkFenceIds);
        }
    }

    /** Separate-approval maintenance scope (never implied by normal startup). */
    public record QuiescentApproval(
            String placementId,
            long placementGen,
            String maintBatchId,
            String approvedPrevBoundaryId,
            boolean releaseOldBreakFenceApproved) {

        public QuiescentApproval {
            Objects.requireNonNull(placementId, "placementId");
            Objects.requireNonNull(maintBatchId, "maintBatchId");
            if (maintBatchId.isBlank() || maintBatchId.contains(":")) {
                throw new IllegalArgumentException("maintBatchId must be non-blank and contain no ':'");
            }
            if (placementGen < 1) {
                throw new IllegalArgumentException("placementGen must be >= 1");
            }
        }
    }

    /**
     * The exact two-phase maintenance plan for one residual (design 2.2.2 table):
     * which boundary id is reused/created, the COMMITTED step to append
     * ({@code prevMax+1} for inherited ids, step 2 for a fresh B1a two-phase), the
     * target audit state and the fence disposition. {@code localCommitAllowed} is
     * always {@code false} for BREAK_SCRIPT.
     */
    public record QuiescentClosePlan(
            QuiescentCase caseKind,
            boolean allowed,
            String boundaryIdToUse,
            boolean createsNewBoundaryId,
            BreakFireStatus targetStatus,
            String boundaryOutcome,
            int committedBoundaryStep,
            BoundaryDomain boundaryDomain,
            boolean localCommitAllowed,
            boolean preservesOldDropFenceActive,
            boolean marksBreakFenceAwaitingAnchor,
            boolean keepsBreakFenceActive,
            String reasonCode,
            List<String> reasons) {

        public QuiescentClosePlan {
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
        }
    }

    public record QuiescentCloseResult(
            ResidualClassification classification,
            QuiescentClosePlan plan,
            BreakFireStatus finalStatus,
            String fenceStateAfter,
            String oldDropFenceStateAfter) {}

    // ------------------------------------------------------------------ wiring

    private final BlocksDatabase database;
    private final VmAuditRepository repository;
    private final BlockScriptVm vm;

    public OnBreakScriptCoordinator(BlocksDatabase database, VmAuditRepository repository, BlockScriptVm vm) {
        this.database = Objects.requireNonNull(database, "database");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.vm = Objects.requireNonNull(vm, "vm");
    }

    public OnBreakScriptCoordinator(BlocksDatabase database, BlockScriptVm vm) {
        this(database, new JdbcBreakScriptAuditRepository(database), vm);
    }

    public VmAuditRepository repository() {
        return repository;
    }

    public static String fenceIdForBoundary(String boundaryId) {
        return "fence:" + boundaryId;
    }

    public static String vmBoundaryId(String placementId, long placementGen, String attemptId) {
        return "brk-vm:" + placementId + ":" + placementGen + ":" + attemptId;
    }

    public static String reconcileBoundaryId(String placementId, long placementGen, String attemptId) {
        return "brk-close:" + placementId + ":" + placementGen + ":" + attemptId;
    }

    public static String maintenanceBoundaryId(String placementId, long placementGen, String maintBatchId) {
        return "brk-maint-close:" + placementId + ":" + placementGen + ":" + maintBatchId;
    }

    // ------------------------------------------------------- entry 1: normal VM

    private record Phase1(
            BreakScriptAuditRecord record, String fenceId, String boundaryId, BreakExecutionResult blocked) {}

    /**
     * Entry 1 (normal VM firing after boundary-2 OBSERVED). Blocked preconditions
     * (not PENDING, unconfirmed anchor, ledger not OBSERVED, missing actor/token)
     * write nothing and never enter the VM.
     */
    public BreakExecutionResult executeOnBreakAfterDropObserved(BreakExecutionRequest request) {
        Objects.requireNonNull(request, "request");
        String placementId = request.placementId();
        long placementGen = request.placementGen();
        Phase1 phase1;
        try {
            phase1 = database.inImmediateTransaction(connection -> {
                Optional<BreakScriptAuditRecord> found = repository.find(connection, placementId, placementGen);
                if (found.isEmpty()) {
                    return new Phase1(null, null, null, new BreakExecutionResult(null, null, null, null,
                            0, false, List.of("RECORD_NOT_FOUND")));
                }
                BreakScriptAuditRecord record = found.get();
                if (record.fireStatus() != BreakFireStatus.PENDING) {
                    return new Phase1(record, null, record.scriptBoundaryId(),
                            new BreakExecutionResult(record.fireStatus(), record.scriptBoundaryId(),
                                    null, null, 0, false,
                                    List.of("NOT_PENDING fire_status=" + record.fireStatus())));
                }
                String dropStatus = repository.findDropStatus(connection, placementId, placementGen)
                        .orElse(null);
                if (!request.dropBoundaryAnchorConfirmed()) {
                    return blockedPrecondition(record, "DROP_ANCHOR_UNCONFIRMED");
                }
                if (!"OBSERVED".equals(dropStatus)) {
                    return blockedPrecondition(record, "DROP_LEDGER_NOT_OBSERVED status=" + dropStatus);
                }
                if (isBlank(record.actorUuid()) || !record.hasBreakToken()) {
                    return blockedPrecondition(record, "UNMANNED_OR_TOKENLESS_BREAK_NOT_ELIGIBLE");
                }
                String boundaryId = vmBoundaryId(placementId, placementGen, request.attemptId());
                String fenceId = fenceIdForBoundary(boundaryId);
                repository.transitionCas(connection, placementId, placementGen,
                        BreakFireStatus.PENDING, BreakFireStatus.BOUNDARY_RESERVED,
                        boundaryId, "BOUNDARY_RESERVED drop=OBSERVED anchor=confirmed", 0,
                        request.updatedEpochMs());
                ShortFenceGate.acquireShortTerm(connection, fenceId, record.breakResourceKey(),
                        "BREAK_SCRIPT", placementId, null, boundaryId, 0L);
                return new Phase1(record, fenceId, boundaryId, null);
            });
        } catch (SQLException ex) {
            throw new IllegalStateException("boundary-3 reserve transaction failed", ex);
        }
        if (phase1.blocked() != null) {
            return phase1.blocked();
        }
        BreakScriptAuditRecord record = phase1.record();
        String fenceId = phase1.fenceId();
        String boundaryId = phase1.boundaryId();

        VmExecutionRequest vmRequest;
        AuthorizationResult authorization;
        long onBreakNodes;
        try {
            // P-2 #1: any failure while building/authorizing (incl. an authorize()
            // exception) is captured here and closes the reserved row as
            // DENIED_POST_BOUNDARY — BOUNDARY_RESERVED is never abandoned.
            vmRequest = buildVmRequest(record, request);
            authorization = vm.authorize(request.ast(), vmRequest);
            onBreakNodes = request.ast().nodes().stream()
                    .filter(n -> n.trigger() == Trigger.ON_BREAK).count();
        } catch (RuntimeException ex) {
            return terminateReserved(request, record, fenceId, boundaryId,
                    BreakFireStatus.DENIED_POST_BOUNDARY,
                    sanitizeReason("DENIED_POST_BOUNDARY authorization failure: " + ex.getMessage()),
                    false, false);
        }
        if (!authorization.allowed() || onBreakNodes == 0) {
            String reason = !authorization.allowed()
                    ? "DENIED_POST_BOUNDARY reauthorization: " + String.join(";", authorization.reasons())
                    : "DENIED_POST_BOUNDARY no ON_BREAK nodes in issued script";
            return terminateReserved(request, record, fenceId, boundaryId,
                    BreakFireStatus.DENIED_POST_BOUNDARY, sanitizeReason(reason), false, false);
        }

        transitionOnly(request, record, BreakFireStatus.BOUNDARY_RESERVED, BreakFireStatus.EXECUTING,
                boundaryId, "EXECUTING reauthorization passed");

        VmExecutionResult execution = null;
        try {
            execution = vm.execute(request.ast(), vmRequest);
        } catch (RuntimeException ex) {
            return terminateReserved(request, record, fenceId, boundaryId,
                    BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY,
                    sanitizeReason("UNKNOWN_PARTIAL vm failure: " + ex.getMessage()), true, true);
        }
        return switch (execution.outcome()) {
            case COMPLETED -> terminateReserved(request, record, fenceId, boundaryId,
                    BreakFireStatus.FIRED, "FIRED actions=" + execution.executedActions(), false,
                    execution.executedActions(), execution.reasons());
            case DENIED, NO_MATCHING_NODES, SKIPPED_TICK_BUDGET ->
                    terminateReserved(request, record, fenceId, boundaryId,
                            BreakFireStatus.DENIED_POST_BOUNDARY,
                            sanitizeReason("DENIED_POST_BOUNDARY vm outcome=" + execution.outcome()
                                    + " " + String.join(";", execution.reasons())), false,
                            execution.executedActions(), execution.reasons());
            case COMPLETED_WITH_DENIALS -> execution.executedActions() == 0
                    ? terminateReserved(request, record, fenceId, boundaryId,
                            BreakFireStatus.DENIED_POST_BOUNDARY,
                            "DENIED_POST_BOUNDARY all actions denied at apply time", false,
                            execution.executedActions(), execution.reasons())
                    : terminateReserved(request, record, fenceId, boundaryId,
                            BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY,
                            sanitizeReason("UNKNOWN_PARTIAL denied after effects: " + execution.reasons()),
                            true, execution.executedActions(), execution.reasons());
            case UNKNOWN_PARTIAL -> terminateReserved(request, record, fenceId, boundaryId,
                    BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY,
                    sanitizeReason("UNKNOWN_PARTIAL " + String.join(";", execution.reasons())), true,
                    execution.executedActions(), execution.reasons());
        };
    }

    private static Phase1 blockedPrecondition(BreakScriptAuditRecord record, String reason) {
        return new Phase1(record, null, record.scriptBoundaryId(),
                new BreakExecutionResult(record.fireStatus(), record.scriptBoundaryId(), null, null,
                        0, false, List.of(reason)));
    }

    private VmExecutionRequest buildVmRequest(BreakScriptAuditRecord record, BreakExecutionRequest request) {
        return VmExecutionRequest.builder(Trigger.ON_BREAK)
                .subjectKind(BlockScriptVm.VmSubjectKind.HUMAN_ACTOR)
                .actorUuid(record.actorUuid())
                .worldUuid(record.oldWorldUuid())
                .worldName(record.oldWorldUuid())
                .coords(record.oldX(), record.oldY(), record.oldZ())
                .blockDefId(record.blockDefId())
                .lifecycleState(request.definitionLifecycleActive()
                        ? BlockLifecycleState.ACTIVE : BlockLifecycleState.DELETED_TOMBSTONE)
                .cellState(record.prevCellState())
                .revisions(record.prevDefRevision(), request.contentRev())
                .actorAliveOnline(request.actorAliveOnline())
                .chunkLoaded(request.chunkLoadedOldCoords())
                .withinBorder(request.withinBorderOldCoords())
                .sameWorld(request.sameWorldOldCoords())
                .breakTokenValid(request.breakTokenValid() && record.hasBreakToken())
                .frozenRecordPresent(true)
                .placedRowAbsent(!request.placedRowStillExists())
                .visibility(request.visibility())
                .physics(request.physics())
                .placement(record.placementId(), record.placementGen())
                .serverTick(request.serverTick())
                .causalToken(request.causalToken())
                .chanceRollPercent(request.chanceRollPercent())
                .build();
    }

    private void transitionOnly(BreakExecutionRequest request, BreakScriptAuditRecord record,
                                BreakFireStatus expected, BreakFireStatus target,
                                String boundaryId, String reason) {
        try {
            database.inImmediateTransactionVoid(connection -> repository.transitionCas(
                    connection, record.placementId(), record.placementGen(), expected, target,
                    boundaryId, sanitizeReason(reason), 0, request.updatedEpochMs()));
        } catch (SQLException ex) {
            throw new IllegalStateException("boundary-3 transition " + expected + "->" + target + " failed", ex);
        }
    }

    private BreakExecutionResult terminateReserved(BreakExecutionRequest request, BreakScriptAuditRecord record,
                                                   String fenceId, String boundaryId,
                                                   BreakFireStatus target, String reason,
                                                   boolean keepFenceActive, boolean vmEntered) {
        return terminateReserved(request, record, fenceId, boundaryId, target, reason, keepFenceActive,
                0, List.of(), vmEntered);
    }

    private BreakExecutionResult terminateReserved(BreakExecutionRequest request, BreakScriptAuditRecord record,
                                                   String fenceId, String boundaryId,
                                                   BreakFireStatus target, String reason,
                                                   boolean keepFenceActive, int executedActions,
                                                   List<String> extraReasons) {
        return terminateReserved(request, record, fenceId, boundaryId, target, reason, keepFenceActive,
                executedActions, extraReasons, true);
    }

    private BreakExecutionResult terminateReserved(BreakExecutionRequest request, BreakScriptAuditRecord record,
                                                   String fenceId, String boundaryId,
                                                   BreakFireStatus target, String reason,
                                                   boolean keepFenceActive, int executedActions,
                                                   List<String> extraReasons, boolean vmEntered) {
        AtomicReference<String> fenceState = new AtomicReference<>();
        try {
            database.inImmediateTransactionVoid(connection -> {
                BreakScriptAuditRecord current = repository.find(
                        connection, record.placementId(), record.placementGen()).orElseThrow();
                BreakFireStatus from = current.fireStatus();
                repository.transitionCas(connection, record.placementId(), record.placementGen(), from,
                        target, boundaryId, reason, executedActions, request.updatedEpochMs());
                if (keepFenceActive) {
                    fenceState.set(ShortFenceGate.assertUnknownKeepsActive(connection, fenceId).fenceState());
                } else {
                    fenceState.set(ShortFenceGate.markCommittedAwaitingAnchor(connection, fenceId, boundaryId)
                            .fenceState());
                }
            });
        } catch (SQLException ex) {
            throw new IllegalStateException("boundary-3 terminate transaction failed", ex);
        }
        List<String> reasons = new ArrayList<>(extraReasons);
        reasons.add(reason);
        return new BreakExecutionResult(target, boundaryId, fenceId, fenceState.get(),
                executedActions, vmEntered, reasons);
    }

    // ------------------------------------------- entry 2: running case A reconcile

    /**
     * Entry 2 (case A): closes a PENDING audit after boundary-2 went UNKNOWN, through
     * the dedicated reconcile resource. Pre-inspects old PRE/fences <em>first</em>; any
     * pre-existing BREAK_SCRIPT PRE or {@code brk:}/{@code brk-reconcile:} fence blocks
     * with no new boundary id created. The old {@code drop:} fence is never seized
     * (only observed), publication never opens, and the VM is never entered.
     */
    public CaseACloseResult closePendingAfterDropUnknown(CaseACloseRequest request) {
        Objects.requireNonNull(request, "request");
        try {
            return database.inImmediateTransaction(connection -> {
                String placementId = request.placementId();
                long placementGen = request.placementGen();
                Optional<BreakScriptAuditRecord> found = repository.find(connection, placementId, placementGen);
                if (found.isEmpty()) {
                    return new CaseACloseResult(CaseAOutcome.BLOCKED_PRECONDITION, null, null, null, null,
                            null, false, List.of("RECORD_NOT_FOUND"));
                }
                BreakScriptAuditRecord record = found.get();
                String oldDropState = placementFenceState(connection, record.dropResourceKey());
                if (record.fireStatus() != BreakFireStatus.PENDING || record.scriptBoundaryId() != null) {
                    return new CaseACloseResult(CaseAOutcome.BLOCKED_NOT_PENDING, record.fireStatus(),
                            record.scriptBoundaryId(), null, null, oldDropState, false,
                            List.of("NOT_PENDING_NULL fire_status=" + record.fireStatus()
                                    + " script_boundary_id=" + record.scriptBoundaryId()));
                }
                if (request.gateState() != GateState.OPEN) {
                    return new CaseACloseResult(CaseAOutcome.BLOCKED_PRECONDITION, record.fireStatus(),
                            null, null, null, oldDropState, false,
                            List.of("GATE_NOT_OPEN state=" + request.gateState()));
                }
                if (!request.dropBoundaryAnchorConfirmed()) {
                    return new CaseACloseResult(CaseAOutcome.BLOCKED_PRECONDITION, record.fireStatus(),
                            null, null, null, oldDropState, false, List.of("DROP_ANCHOR_UNCONFIRMED"));
                }
                String dropStatus = repository.findDropStatus(connection, placementId, placementGen).orElse(null);
                if (!"UNKNOWN".equals(dropStatus)) {
                    return new CaseACloseResult(CaseAOutcome.BLOCKED_PRECONDITION, record.fireStatus(),
                            null, null, null, oldDropState, false,
                            List.of("DROP_LEDGER_NOT_UNKNOWN status=" + dropStatus));
                }
                // Old PRE / fence pre-inspection BEFORE any new id exists.
                List<String> preIds = repository.listCheckpointsForPlacement(connection, placementId, placementGen)
                        .stream().filter(cp -> "PRE_BOUNDARY".equals(cp.boundaryPhase()))
                        .map(CheckpointRef::boundaryId).distinct().toList();
                if (!preIds.isEmpty()) {
                    return new CaseACloseResult(CaseAOutcome.BLOCKED_PREEXISTING, record.fireStatus(),
                            null, null, null, oldDropState, false,
                            List.of("PREEXISTING_BREAK_PRE " + preIds));
                }
                long brkBlockers = ShortFenceGate.countBlockingShortTerm(connection, record.breakResourceKey())
                        + ShortFenceGate.countBlockingShortTerm(connection, record.reconcileResourceKey());
                if (brkBlockers > 0) {
                    return new CaseACloseResult(CaseAOutcome.BLOCKED_PREEXISTING, record.fireStatus(),
                            null, null, null, oldDropState, false,
                            List.of("PREEXISTING_BRK_FENCE count=" + brkBlockers));
                }
                String boundaryId = reconcileBoundaryId(placementId, placementGen, request.attemptId());
                String fenceId = fenceIdForBoundary(boundaryId);
                ShortFenceGate.acquireShortTerm(connection, fenceId, record.reconcileResourceKey(),
                        "BREAK_SCRIPT", placementId, null, boundaryId, 0L);
                repository.transitionCas(connection, placementId, placementGen,
                        BreakFireStatus.PENDING, BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC,
                        boundaryId, "CASE_A_RECONCILE drop=UNKNOWN oldDropPreserved=true vmEntered=false",
                        0, request.updatedEpochMs());
                ShortFenceGate.Fence reconcileFence = ShortFenceGate.markCommittedAwaitingAnchor(
                        connection, fenceId, boundaryId);
                String oldDropAfter = placementFenceState(connection, record.dropResourceKey());
                return new CaseACloseResult(CaseAOutcome.CLOSED_ABORTED_NO_REPLAY,
                        BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, boundaryId, fenceId,
                        reconcileFence.fenceState(), oldDropAfter, false,
                        List.of("ABORTED_NO_REPLAY_PRE_EXEC via brk-reconcile (old drop fence untouched)"));
            });
        } catch (SQLException ex) {
            throw new IllegalStateException("case-A reconcile transaction failed", ex);
        }
    }

    // -------------------------------------- entry 3: quiescent classification/plan

    /**
     * Read-only residual classification (SELECTs only). Safe -- and intended -- for
     * normal startup reporting; it never writes, replays, or seizes fences.
     */
    public ResidualClassification classifyResidual(Connection connection, String placementId, long placementGen)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        Optional<BreakScriptAuditRecord> found = repository.find(connection, placementId, placementGen);
        List<CheckpointRef> checkpoints = repository.listCheckpointsForPlacement(connection, placementId, placementGen);
        List<String> preIds = checkpoints.stream()
                .filter(cp -> "PRE_BOUNDARY".equals(cp.boundaryPhase()))
                .map(CheckpointRef::boundaryId).distinct().toList();
        List<ShortFenceGate.Fence> fences = repository.listPlacementFences(connection, placementId, placementGen);
        String dropKey = "drop:" + placementId + ":" + placementGen;
        String brkKey = "brk:" + placementId + ":" + placementGen;
        String reconcileKey = "brk-reconcile:" + placementId + ":" + placementGen;
        String oldDropState = fences.stream()
                .filter(f -> dropKey.equals(f.resourceKey())).map(ShortFenceGate.Fence::fenceState)
                .findFirst().orElse(null);
        List<String> blockingBrkIds = fences.stream()
                .filter(f -> (brkKey.equals(f.resourceKey()) || reconcileKey.equals(f.resourceKey()))
                        && f.isBlockingUnproven())
                .map(ShortFenceGate.Fence::fenceId).toList();
        if (found.isEmpty()) {
            return new ResidualClassification(QuiescentCase.BLOCKED, null, placementId, placementGen,
                    null, null, preIds, 0, oldDropState, blockingBrkIds);
        }
        BreakScriptAuditRecord record = found.get();
        String dropStatus = repository.findDropStatus(connection, placementId, placementGen).orElse(null);
        return switch (record.fireStatus()) {
            case PENDING -> classifyPending(record, dropStatus, preIds, checkpoints, oldDropState, blockingBrkIds);
            case BOUNDARY_RESERVED -> record.scriptBoundaryId() != null
                    && preIds.stream().allMatch(id -> id.equals(record.scriptBoundaryId()))
                    ? new ResidualClassification(QuiescentCase.B2, record.fireStatus(), placementId, placementGen,
                            record.scriptBoundaryId(), dropStatus, preIds,
                            maxStepFor(checkpoints, record.scriptBoundaryId()), oldDropState, blockingBrkIds)
                    : blocked(record, dropStatus, preIds, oldDropState, blockingBrkIds);
            case EXECUTING -> record.scriptBoundaryId() != null
                    && preIds.stream().allMatch(id -> id.equals(record.scriptBoundaryId()))
                    ? new ResidualClassification(QuiescentCase.C, record.fireStatus(), placementId, placementGen,
                            record.scriptBoundaryId(), dropStatus, preIds,
                            maxStepFor(checkpoints, record.scriptBoundaryId()), oldDropState, blockingBrkIds)
                    : blocked(record, dropStatus, preIds, oldDropState, blockingBrkIds);
            default -> new ResidualClassification(QuiescentCase.NOT_RESIDUAL, record.fireStatus(),
                    placementId, placementGen, record.scriptBoundaryId(), dropStatus, preIds, 0,
                    oldDropState, blockingBrkIds);
        };
    }

    private ResidualClassification classifyPending(
            BreakScriptAuditRecord record, String dropStatus, List<String> preIds,
            List<CheckpointRef> checkpoints, String oldDropState, List<String> blockingBrkIds) {
        String placementId = record.placementId();
        long placementGen = record.placementGen();
        if (record.scriptBoundaryId() != null) {
            return blocked(record, dropStatus, preIds, oldDropState, blockingBrkIds);
        }
        List<String> maintPres = preIds.stream().filter(id -> id.startsWith("brk-maint-close:")).toList();
        List<String> closePres = preIds.stream().filter(id -> id.startsWith("brk-close:")).toList();
        // P-2 #4: never first-pick. B1b/B1c require exactly one PRE of exactly the
        // expected family and no other PRE at all; multiple brk-close: /
        // brk-maint-close: PREs (or a mix, or any foreign PRE) classify BLOCKED.
        if (preIds.size() == 1 && maintPres.size() == 1) {
            String id = maintPres.get(0);
            return new ResidualClassification(QuiescentCase.B1C, record.fireStatus(), placementId, placementGen,
                    null, dropStatus, preIds, maxStepFor(checkpoints, id), oldDropState, blockingBrkIds);
        }
        if (preIds.size() == 1 && closePres.size() == 1) {
            String id = closePres.get(0);
            return new ResidualClassification(QuiescentCase.B1B, record.fireStatus(), placementId, placementGen,
                    null, dropStatus, preIds, maxStepFor(checkpoints, id), oldDropState, blockingBrkIds);
        }
        if (!preIds.isEmpty() || !blockingBrkIds.isEmpty()) {
            return blocked(record, dropStatus, preIds, oldDropState, blockingBrkIds);
        }
        return new ResidualClassification(QuiescentCase.B1A, record.fireStatus(), placementId, placementGen,
                null, dropStatus, preIds, 0, oldDropState, blockingBrkIds);
    }

    private static ResidualClassification blocked(BreakScriptAuditRecord record, String dropStatus,
                                                  List<String> preIds, String oldDropState,
                                                  List<String> blockingBrkIds) {
        return new ResidualClassification(QuiescentCase.BLOCKED, record.fireStatus(), record.placementId(),
                record.placementGen(), record.scriptBoundaryId(), dropStatus, preIds, 0,
                oldDropState, blockingBrkIds);
    }

    private static int maxStepFor(List<CheckpointRef> checkpoints, String boundaryId) {
        int max = 0;
        for (CheckpointRef cp : checkpoints) {
            if (cp.boundaryId().equals(boundaryId)) {
                max = Math.max(max, cp.boundaryStepSeq());
            }
        }
        return max == 0 ? 1 : max;
    }

    /**
     * Pure maintenance plan builder (no DB access): encodes the design 2.2.2 table row
     * for the classified case, or a blocked plan (allowed=false, no new id) when the
     * approval scope does not exactly match the observed ownership.
     */
    public QuiescentClosePlan planQuiescentClose(
            ResidualClassification classification, QuiescentApproval approval) {
        Objects.requireNonNull(classification, "classification");
        Objects.requireNonNull(approval, "approval");
        String dropForReason = classification.dropStatus() != null ? classification.dropStatus() : "UNKNOWN";
        if (!classification.placementId().equals(approval.placementId())
                || classification.placementGen() != approval.placementGen()) {
            return blockedPlan(classification.caseKind(), List.of("APPROVAL_PLACEMENT_MISMATCH"));
        }
        return switch (classification.caseKind()) {
            case B1A -> {
                if (approval.approvedPrevBoundaryId() != null) {
                    yield blockedPlan(QuiescentCase.B1A,
                            List.of("B1A_APPROVAL_MISMATCH approvedPrevBoundaryId must be null"));
                }
                String boundaryId = maintenanceBoundaryId(
                        classification.placementId(), classification.placementGen(), approval.maintBatchId());
                String reason = "prev_status=PENDING|prev_script_boundary_id=NULL|drop_status="
                        + dropForReason + "|maintBatch=" + approval.maintBatchId();
                yield new QuiescentClosePlan(QuiescentCase.B1A, true, boundaryId, true,
                        BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, "MAINT_ABORTED_NO_REPLAY_PRE_EXEC",
                        2, BOUNDARY_DOMAIN, false, true, true, false, reason, List.of());
            }
            case B1B -> {
                String existing = singlePreWithPrefix(classification, "brk-close:");
                if (existing == null) {
                    yield blockedPlan(QuiescentCase.B1B,
                            List.of("B1B_PRE_MISSING_OR_MULTIPLE pres=" + classification.preBoundaryIds()));
                }
                yield inheritedPlan(classification, existing, BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC,
                        "MAINT_ABORTED_NO_REPLAY_PRE_EXEC", approval, dropForReason);
            }
            case B1C -> {
                String existing = singlePreWithPrefix(classification, "brk-maint-close:");
                if (existing == null || !existing.equals(approval.approvedPrevBoundaryId())) {
                    yield blockedPlan(QuiescentCase.B1C, List.of(
                            "B1C_OWNERSHIP_MISMATCH existing=" + existing
                                    + " approved=" + approval.approvedPrevBoundaryId()));
                }
                yield inheritedPlan(classification, existing, BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC,
                        "MAINT_ABORTED_NO_REPLAY_PRE_EXEC", approval, dropForReason);
            }
            case B2 -> inheritedPlan(classification, classification.scriptBoundaryId(),
                    BreakFireStatus.ABORTED_NO_REPLAY_PRE_EXEC, "MAINT_ABORTED_NO_REPLAY_PRE_EXEC",
                    approval, dropForReason);
            case C -> inheritedPlan(classification, classification.scriptBoundaryId(),
                    BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY,
                    "MAINT_UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY", approval, dropForReason);
            case NOT_RESIDUAL, BLOCKED -> blockedPlan(classification.caseKind(),
                    List.of("CASE_NOT_MAINTAINABLE case=" + classification.caseKind()));
        };
    }

    private QuiescentClosePlan inheritedPlan(
            ResidualClassification classification, String boundaryId, BreakFireStatus target,
            String outcome, QuiescentApproval approval, String dropForReason) {
        if (boundaryId == null) {
            return blockedPlan(classification.caseKind(), List.of("INHERITED_BOUNDARY_ID_MISSING"));
        }
        // P-2 #4: inheritance (B1b/B1c/B2/C) requires the approval's
        // approvedPrevBoundaryId to match the inherited id exactly — null, stale
        // or foreign approvals never inherit.
        if (approval.approvedPrevBoundaryId() == null
                || !approval.approvedPrevBoundaryId().equals(boundaryId)) {
            return blockedPlan(classification.caseKind(), List.of(
                    "APPROVED_PREV_BOUNDARY_MISMATCH inherited=" + boundaryId
                            + " approved=" + approval.approvedPrevBoundaryId()));
        }
        // Multiple / mixed PREs are ambiguous ownership: never first-pick (P-2 #4).
        long distinctPres = classification.preBoundaryIds().stream().distinct().count();
        if (distinctPres > 1) {
            return blockedPlan(classification.caseKind(), List.of(
                    "MULTIPLE_PRE_BOUNDARY pres=" + classification.preBoundaryIds()));
        }
        if ((classification.caseKind() == QuiescentCase.B2 || classification.caseKind() == QuiescentCase.C)
                && !classification.preBoundaryIds().isEmpty()
                && !classification.preBoundaryIds().stream().allMatch(boundaryId::equals)) {
            return blockedPlan(classification.caseKind(), List.of(
                    "PRE_BOUNDARY_ID_MISMATCH pres=" + classification.preBoundaryIds()
                            + " inherited=" + boundaryId));
        }
        boolean unknownPartial = target == BreakFireStatus.UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY;
        boolean marksAwaiting = !unknownPartial && approval.releaseOldBreakFenceApproved();
        String reason = "prev_status=" + classification.fireStatus()
                + "|prev_script_boundary_id=" + boundaryId
                + "|drop_status=" + dropForReason
                + "|maintBatch=" + approval.maintBatchId();
        return new QuiescentClosePlan(classification.caseKind(), true, boundaryId, false, target, outcome,
                classification.prevMaxStep() + 1, BOUNDARY_DOMAIN, false, true, marksAwaiting,
                unknownPartial || !marksAwaiting, reason, List.of());
    }

    private static QuiescentClosePlan blockedPlan(QuiescentCase caseKind, List<String> reasons) {
        return new QuiescentClosePlan(caseKind, false, null, false, null, "", 0, BOUNDARY_DOMAIN, false,
                true, false, true, "BLOCKED", reasons);
    }

    /** The sole PRE with {@code prefix}, or null when zero or several match (never first-pick). */
    private static String singlePreWithPrefix(ResidualClassification classification, String prefix) {
        List<String> matches = classification.preBoundaryIds().stream()
                .filter(id -> id.startsWith(prefix)).distinct().toList();
        return matches.size() == 1 && classification.preBoundaryIds().stream().distinct().count() == 1
                ? matches.get(0) : null;
    }

    /**
     * Entry 3 executor (separate quiescent approval only -- never called by normal
     * startup): re-classifies inside the transaction, applies the plan's audit
     * transition and fence disposition atomically. Blocked plans write nothing.
     * The old {@code drop:} fence is only ever observed, never touched. Case C keeps
     * its break fence ACTIVE (asserted) -- the UNKNOWN_PARTIAL label is not a
     * protection terminal.
     */
    public QuiescentCloseResult closeResidualInQuiescentMaintenance(
            QuiescentApproval approval, long updatedEpochMs) {
        Objects.requireNonNull(approval, "approval");
        try {
            return database.inImmediateTransaction(connection -> {
                ResidualClassification classification = classifyResidual(
                        connection, approval.placementId(), approval.placementGen());
                QuiescentClosePlan plan = planQuiescentClose(classification, approval);
                if (!plan.allowed()) {
                    return new QuiescentCloseResult(classification, plan, classification.fireStatus(),
                            currentBreakFenceState(connection, approval.placementId(), approval.placementGen()),
                            classification.oldDropFenceState());
                }
                BreakScriptAuditRecord record = repository.find(
                        connection, approval.placementId(), approval.placementGen()).orElseThrow();
                repository.transitionCas(connection, approval.placementId(), approval.placementGen(),
                        classification.fireStatus(), plan.targetStatus(), plan.boundaryIdToUse(),
                        plan.reasonCode(), 0, updatedEpochMs);
                String fenceStateAfter = applyMaintenanceFence(connection, record, plan, approval);
                String oldDropAfter = placementFenceState(connection, record.dropResourceKey());
                return new QuiescentCloseResult(classification, plan, plan.targetStatus(),
                        fenceStateAfter, oldDropAfter);
            });
        } catch (SQLException ex) {
            throw new IllegalStateException("quiescent maintenance close failed", ex);
        }
    }

    private String applyMaintenanceFence(Connection connection, BreakScriptAuditRecord record,
                                         QuiescentClosePlan plan, QuiescentApproval approval)
            throws SQLException {
        return switch (plan.caseKind()) {
            case B1A -> {
                String fenceId = fenceIdForBoundary(plan.boundaryIdToUse());
                ShortFenceGate.acquireShortTerm(connection, fenceId, record.breakResourceKey(),
                        "BREAK_SCRIPT", record.placementId(), null, plan.boundaryIdToUse(), 0L);
                yield ShortFenceGate.markCommittedAwaitingAnchor(
                        connection, fenceId, plan.boundaryIdToUse()).fenceState();
            }
            case B1B -> applyExistingFence(connection, record.reconcileResourceKey(), plan, record);
            case B1C, B2 -> applyExistingFence(connection, record.breakResourceKey(), plan, record);
            case C -> {
                Optional<ShortFenceGate.Fence> fence = ShortFenceGate.findBlockingShortTerm(
                        connection, record.breakResourceKey());
                if (fence.isPresent()) {
                    // UNKNOWN_PARTIAL keeps OP_SHORT_TERM ACTIVE -- asserted, never awaiting.
                    yield ShortFenceGate.assertUnknownKeepsActive(connection, fence.get().fenceId()).fenceState();
                }
                yield fenceStateOf(connection, record.breakResourceKey());
            }
            default -> fenceStateOf(connection, record.breakResourceKey());
        };
    }

    private String applyExistingFence(Connection connection, String resourceKey,
                                      QuiescentClosePlan plan, BreakScriptAuditRecord record) throws SQLException {
        Optional<ShortFenceGate.Fence> fence = ShortFenceGate.findBlockingShortTerm(connection, resourceKey);
        if (fence.isEmpty()) {
            return null;
        }
        if (plan.marksBreakFenceAwaitingAnchor()) {
            return ShortFenceGate.markCommittedAwaitingAnchor(
                    connection, fence.get().fenceId(), plan.boundaryIdToUse()).fenceState();
        }
        return fence.get().fenceState();
    }

    private String currentBreakFenceState(Connection connection, String placementId, long placementGen)
            throws SQLException {
        String state = fenceStateOf(connection, "brk:" + placementId + ":" + placementGen);
        if (state != null) {
            return state;
        }
        return fenceStateOf(connection, "brk-reconcile:" + placementId + ":" + placementGen);
    }

    private String fenceStateOf(Connection connection, String resourceKey) throws SQLException {
        return ShortFenceGate.listFencesForResource(connection, resourceKey).stream()
                .map(ShortFenceGate.Fence::fenceState).findFirst().orElse(null);
    }

    private String placementFenceState(Connection connection, String resourceKey) throws SQLException {
        return fenceStateOf(connection, resourceKey);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** Single-line, length-capped reason codes for the audit ledger. */
    private static String sanitizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "UNSPECIFIED";
        }
        String cleaned = reason.replace('\n', ' ').replace('\r', ' ').strip();
        return cleaned.length() > 240 ? cleaned.substring(0, 240) : cleaned;
    }
}
