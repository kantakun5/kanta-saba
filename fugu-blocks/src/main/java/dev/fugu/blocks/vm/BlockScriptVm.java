package dev.fugu.blocks.vm;

import dev.fugu.blocks.compat.OptionalProtectionAdapter;
import dev.fugu.blocks.compat.ProtectionDecision;
import dev.fugu.blocks.compat.ProtectionQuery;
import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockScriptAst.ActionKind;
import dev.fugu.contracts.blocks.BlockScriptAst.Condition;
import dev.fugu.contracts.blocks.BlockScriptAst.ScriptNode;
import dev.fugu.contracts.blocks.BlockScriptAst.Trigger;
import dev.fugu.contracts.blocks.CanonicalDecimal;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.blocks.vm.VmPulsePort.ActivePulse;
import dev.fugu.blocks.vm.VmPulsePort.PulseOutcome;
import dev.fugu.blocks.vm.VmPulsePort.PulseRequest;
import dev.fugu.blocks.vm.VmPulsePort.PulseRequestKind;
import dev.fugu.blocks.vm.VmPulsePort.PulseResult;
import dev.fugu.blocks.vm.VmWorldPort.TeleportDestination;
import dev.fugu.blocks.vm.VmWorldPort.TeleportSafetyEvidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Issued-script VM (design 4.3): per-trigger 4-axis authorization immediately before
 * firing <em>and</em> re-checked before every single action, shared causal budget,
 * per-tick trigger budget, cooldowns, safe teleport and pulse delegation.
 *
 * <p>Three execution subjects (design 4.1): {@link VmSubjectKind#HUMAN_ACTOR} (a
 * legitimate human actor at a placed cell, or the breaker for ON_BREAK whose frozen
 * boundary-1 evidence replaces the deleted placed row), {@link VmSubjectKind#UNMANNED}
 * (ON_PERIODIC / ON_REDSTONE_ORDER with no actor; matrix-limited to
 * SOUND/PARTICLE/GLOW/PULSE_REDSTONE) and {@link VmSubjectKind#INVENTORY_HOLDER}
 * (ON_INVENTORY holder). Unmanned ON_BREAK is never authorized.
 *
 * <p>Four authorization axes per route (design 4.3), each reported separately in
 * {@link AuthorizationResult}: 1 STATE (definition/cell/frozen/item state),
 * 2 REVISION (placed/frozen/item revision == {@code content_rev}),
 * 3 TARGET (protection adapters fail-closed on UNKNOWN/DENY, border, chunk load,
 * same-world, actor liveness, break token, pulse physics, teleport safety),
 * 4 DISTRIBUTION (tombstone stops everything; PRIVATE placed/inventory items keep
 * working).
 *
 * <p>All Paper effects go through {@link VmWorldPort}/{@link VmPulsePort}; protection
 * goes through the {@link OptionalProtectionAdapter}s supplied at construction
 * (absent plugin = ALLOW, installed-but-unusable = UNKNOWN = fail-closed deny here).
 */
public final class BlockScriptVm {

    public static final int MAX_CAUSAL_STEPS = 256;
    public static final int MAX_CAUSAL_SCHEDULED = 32;
    public static final int MAX_TRIGGERS_PER_TICK = CustomBlockContract.MAX_GLOBAL_TRIGGERS_PER_TICK;
    public static final long COOLDOWN_TICKS = 20L;

    /** The three VM execution subjects of design 4.1. */
    public enum VmSubjectKind {
        HUMAN_ACTOR,
        UNMANNED,
        INVENTORY_HOLDER
    }

    /** The four individually reported authorization axes of design 4.3. */
    public enum Axis { STATE, REVISION, TARGET, DISTRIBUTION }

    public enum VmOutcome {
        COMPLETED,
        COMPLETED_WITH_DENIALS,
        DENIED,
        NO_MATCHING_NODES,
        SKIPPED_TICK_BUDGET,
        UNKNOWN_PARTIAL
    }

    public record AxisAuthorization(Axis axis, boolean allowed, List<String> reasons) {
        public AxisAuthorization {
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
        }
    }

    public record AuthorizationResult(List<AxisAuthorization> axes) {
        public AuthorizationResult {
            axes = List.copyOf(Objects.requireNonNull(axes, "axes"));
            if (axes.size() != Axis.values().length) {
                throw new IllegalArgumentException("authorization must report all four axes");
            }
        }

        public boolean allowed() {
            return axes.stream().allMatch(AxisAuthorization::allowed);
        }

        public AxisAuthorization axis(Axis axis) {
            return axes.get(axis.ordinal());
        }

        public List<String> reasons() {
            List<String> out = new ArrayList<>();
            for (AxisAuthorization a : axes) {
                for (String r : a.reasons()) {
                    out.add(a.axis() + ": " + r);
                }
            }
            return out;
        }
    }

    public record VmExecutionResult(
            VmOutcome outcome,
            AuthorizationResult authorization,
            int executedActions,
            int skippedByCondition,
            int deniedActions,
            boolean partialEffectApplied,
            List<String> actionLog,
            List<String> reasons) {

        public VmExecutionResult {
            actionLog = actionLog == null ? List.of() : List.copyOf(actionLog);
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
        }
    }

    /**
     * Shared causal budget token (design 4.3): one token per causal lineage, spent by
     * every branch as {@code (conditionCost + actionCost) * (1 + chainDepth)} --
     * exactly {@link ScriptNode#estimatedSteps()}. Capacity 256 steps: spending the
     * 257th step fails and the VM refuses that node (and, through the coordinator,
     * closes ON_BREAK without replay).
     */
    public static final class CausalBudgetToken {
        private final String originId;
        private final String rootPlacementId;
        private final long rootPlacementGen;
        private final AtomicInteger remainingSteps;
        private final AtomicInteger remainingScheduled;

        public CausalBudgetToken(String originId, String rootPlacementId, long rootPlacementGen) {
            this(originId, rootPlacementId, rootPlacementGen, MAX_CAUSAL_STEPS, MAX_CAUSAL_SCHEDULED);
        }

        public CausalBudgetToken(String originId, String rootPlacementId, long rootPlacementGen,
                                 int maxSteps, int maxScheduled) {
            this.originId = Objects.requireNonNull(originId, "originId");
            this.rootPlacementId = rootPlacementId;
            this.rootPlacementGen = rootPlacementGen;
            if (maxSteps < 1 || maxScheduled < 0) {
                throw new IllegalArgumentException("maxSteps must be >= 1 and maxScheduled >= 0");
            }
            this.remainingSteps = new AtomicInteger(maxSteps);
            this.remainingScheduled = new AtomicInteger(maxScheduled);
        }

        public String originId() { return originId; }
        public String rootPlacementId() { return rootPlacementId; }
        public long rootPlacementGen() { return rootPlacementGen; }
        public int remainingSteps() { return remainingSteps.get(); }
        public int remainingScheduled() { return remainingScheduled.get(); }

        /** Atomically spends {@code cost} steps iff the full cost fits (no partial spend). */
        public boolean trySpendSteps(int cost) {
            if (cost < 1) {
                throw new IllegalArgumentException("cost must be >= 1");
            }
            while (true) {
                int current = remainingSteps.get();
                if (cost > current) {
                    return false;
                }
                if (remainingSteps.compareAndSet(current, current - cost)) {
                    return true;
                }
            }
        }

        /** Atomically reserves {@code count} delayed-schedule slots iff they fit. */
        public boolean trySpendScheduled(int count) {
            if (count < 1) {
                throw new IllegalArgumentException("count must be >= 1");
            }
            while (true) {
                int current = remainingScheduled.get();
                if (count > current) {
                    return false;
                }
                if (remainingScheduled.compareAndSet(current, current - count)) {
                    return true;
                }
            }
        }
    }

    public static CausalBudgetToken newCausalToken(String originId, String rootPlacementId, long rootPlacementGen) {
        return new CausalBudgetToken(originId, rootPlacementId, rootPlacementGen);
    }

    /**
     * Immutable per-trigger execution snapshot assembled by the plugin lane. Every
     * boolean defaults to the fail-closed value in {@link Builder}: the plugin must
     * positively prove liveness, loading, border, same-world, tokens and matches --
     * forgetting a field denies execution instead of allowing it.
     */
    public record VmExecutionRequest(
            Trigger trigger,
            VmSubjectKind subjectKind,
            String actorUuid,
            String worldUuid,
            String worldName,
            int x,
            int y,
            int z,
            String blockDefId,
            String creatorUuid,
            BlockLifecycleState lifecycleState,
            String cellState,
            long placedDefRevision,
            long contentRev,
            String visibility,
            boolean actorAliveOnline,
            boolean chunkLoaded,
            boolean withinBorder,
            boolean sameWorld,
            boolean breakTokenValid,
            boolean frozenRecordPresent,
            boolean placedRowAbsent,
            boolean inventoryItemMatches,
            TeleportSafetyEvidence teleportSafety,
            BlockPhysicsSpec physics,
            String placementId,
            long placementGen,
            long serverTick,
            CausalBudgetToken causalToken,
            int chanceRollPercent) {

        public VmExecutionRequest {
            Objects.requireNonNull(trigger, "trigger");
            if (subjectKind == null) {
                subjectKind = deriveSubjectKind(trigger);
            }
        }

        public static VmSubjectKind deriveSubjectKind(Trigger trigger) {
            return switch (trigger) {
                case ON_PERIODIC, ON_REDSTONE_POWER -> VmSubjectKind.UNMANNED;
                case ON_INVENTORY -> VmSubjectKind.INVENTORY_HOLDER;
                default -> VmSubjectKind.HUMAN_ACTOR;
            };
        }

        public String worldNameOrUuid() {
            return worldName != null && !worldName.isBlank() ? worldName : worldUuid;
        }

        public static Builder builder(Trigger trigger) {
            return new Builder(trigger);
        }

        public static final class Builder {
            private final Trigger trigger;
            private VmSubjectKind subjectKind;
            private String actorUuid;
            private String worldUuid;
            private String worldName;
            private int x;
            private int y;
            private int z;
            private String blockDefId;
            private String creatorUuid;
            private BlockLifecycleState lifecycleState;
            private String cellState;
            private long placedDefRevision;
            private long contentRev;
            private String visibility;
            private boolean actorAliveOnline;
            private boolean chunkLoaded;
            private boolean withinBorder;
            private boolean sameWorld;
            private boolean breakTokenValid;
            private boolean frozenRecordPresent;
            private boolean placedRowAbsent;
            private boolean inventoryItemMatches;
            private TeleportSafetyEvidence teleportSafety;
            private BlockPhysicsSpec physics;
            private String placementId;
            private long placementGen;
            private long serverTick;
            private CausalBudgetToken causalToken;
            private int chanceRollPercent;

            private Builder(Trigger trigger) {
                this.trigger = Objects.requireNonNull(trigger, "trigger");
            }

            public Builder subjectKind(VmSubjectKind v) { this.subjectKind = v; return this; }
            public Builder actorUuid(String v) { this.actorUuid = v; return this; }
            public Builder worldUuid(String v) { this.worldUuid = v; return this; }
            public Builder worldName(String v) { this.worldName = v; return this; }
            public Builder coords(int x, int y, int z) { this.x = x; this.y = y; this.z = z; return this; }
            public Builder blockDefId(String v) { this.blockDefId = v; return this; }
            public Builder creatorUuid(String v) { this.creatorUuid = v; return this; }
            public Builder lifecycleState(BlockLifecycleState v) { this.lifecycleState = v; return this; }
            public Builder cellState(String v) { this.cellState = v; return this; }
            public Builder revisions(long placedDefRevision, long contentRev) {
                this.placedDefRevision = placedDefRevision; this.contentRev = contentRev; return this;
            }
            public Builder visibility(String v) { this.visibility = v; return this; }
            public Builder actorAliveOnline(boolean v) { this.actorAliveOnline = v; return this; }
            public Builder chunkLoaded(boolean v) { this.chunkLoaded = v; return this; }
            public Builder withinBorder(boolean v) { this.withinBorder = v; return this; }
            public Builder sameWorld(boolean v) { this.sameWorld = v; return this; }
            public Builder breakTokenValid(boolean v) { this.breakTokenValid = v; return this; }
            public Builder frozenRecordPresent(boolean v) { this.frozenRecordPresent = v; return this; }
            public Builder placedRowAbsent(boolean v) { this.placedRowAbsent = v; return this; }
            public Builder inventoryItemMatches(boolean v) { this.inventoryItemMatches = v; return this; }
            public Builder teleportSafety(TeleportSafetyEvidence v) { this.teleportSafety = v; return this; }
            public Builder physics(BlockPhysicsSpec v) { this.physics = v; return this; }
            public Builder placement(String placementId, long placementGen) {
                this.placementId = placementId; this.placementGen = placementGen; return this;
            }
            public Builder serverTick(long v) { this.serverTick = v; return this; }
            public Builder causalToken(CausalBudgetToken v) { this.causalToken = v; return this; }
            public Builder chanceRollPercent(int v) { this.chanceRollPercent = v; return this; }

            public VmExecutionRequest build() {
                return new VmExecutionRequest(trigger, subjectKind, actorUuid, worldUuid, worldName,
                        x, y, z, blockDefId, creatorUuid, lifecycleState, cellState,
                        placedDefRevision, contentRev, visibility, actorAliveOnline, chunkLoaded,
                        withinBorder, sameWorld, breakTokenValid, frozenRecordPresent, placedRowAbsent,
                        inventoryItemMatches, teleportSafety, physics, placementId, placementGen,
                        serverTick, causalToken, chanceRollPercent);
            }
        }
    }

    private final VmWorldPort worldPort;
    private final VmPulsePort pulsePort;
    private final List<OptionalProtectionAdapter> protectionAdapters;
    private final BlockScriptPolicyValidator policyValidator = new BlockScriptPolicyValidator();

    private final Map<String, Long> lastActionCooldownTick = new ConcurrentHashMap<>();
    private final Map<String, Long> lastInventoryTick = new ConcurrentHashMap<>();
    private long tickBudgetEpoch = Long.MIN_VALUE;
    private int tickBudgetUsed = 0;

    public BlockScriptVm(VmWorldPort worldPort, VmPulsePort pulsePort,
                         List<OptionalProtectionAdapter> protectionAdapters) {
        this.worldPort = Objects.requireNonNull(worldPort, "worldPort");
        this.pulsePort = Objects.requireNonNull(pulsePort, "pulsePort");
        this.protectionAdapters = protectionAdapters == null ? List.of() : List.copyOf(protectionAdapters);
    }

    public BlockScriptVm(VmWorldPort worldPort, VmPulsePort pulsePort) {
        this(worldPort, pulsePort, List.of());
    }

    public List<OptionalProtectionAdapter> protectionAdapters() {
        return protectionAdapters;
    }

    /**
     * ANDs every protection adapter at {@code query}: any DENY denies, otherwise any
     * UNKNOWN fails closed as UNKNOWN, otherwise ALLOW. An empty adapter list means
     * no optional protection plugin is wired (the plugin lane supplies NOT_INSTALLED
     * adapters for absent plugins, which ALLOW by the adapter contract).
     */
    public ProtectionDecision evaluateProtection(ProtectionQuery query) {
        Objects.requireNonNull(query, "query");
        boolean sawUnknown = false;
        for (OptionalProtectionAdapter adapter : protectionAdapters) {
            ProtectionDecision decision = adapter.evaluate(query);
            if (decision == ProtectionDecision.DENY) {
                return ProtectionDecision.DENY;
            }
            if (decision != ProtectionDecision.ALLOW) {
                sawUnknown = true;
            }
        }
        return sawUnknown ? ProtectionDecision.UNKNOWN : ProtectionDecision.ALLOW;
    }

    private ProtectionDecision evaluateProtectionAt(VmExecutionRequest request) {
        String name = request.worldNameOrUuid();
        if (name == null || name.isBlank()) {
            return ProtectionDecision.UNKNOWN;
        }
        return evaluateProtection(new ProtectionQuery(name, request.x(), request.y(), request.z()));
    }

    /**
     * Fresh facts for the per-action re-authorization (P-2 #8). A port-supplied
     * {@link VmWorldPort#refreshExecutionRequest} wins (plugin lane re-reads STATE /
     * REVISION / same-world there); otherwise the live chunk-load, world-border and
     * actor-liveness port queries are re-read <em>now</em> — the initial snapshot
     * booleans are never trusted as the per-action verdict. A hook that changes the
     * trigger (or returns null) is a refresh failure and denies the action.
     */
    private VmExecutionRequest freshRequestForAction(VmExecutionRequest request) {
        Optional<VmExecutionRequest> refreshed = worldPort.refreshExecutionRequest(request);
        if (refreshed != null && refreshed.isPresent()) {
            VmExecutionRequest fresh = refreshed.get();
            if (fresh.trigger() != request.trigger()) {
                throw new IllegalStateException(
                        "refresh hook changed trigger " + request.trigger() + " -> " + fresh.trigger());
            }
            return fresh;
        }
        boolean chunkLoaded = worldPort.isChunkLoaded(request.worldUuid(), request.x(), request.z());
        boolean withinBorder = worldPort.isWithinWorldBorder(
                request.worldUuid(), request.x(), request.z());
        boolean alive = request.subjectKind() == VmSubjectKind.UNMANNED
                ? request.actorAliveOnline()
                : worldPort.isActorAliveOnline(request.actorUuid());
        return VmExecutionRequest.builder(request.trigger())
                .subjectKind(request.subjectKind())
                .actorUuid(request.actorUuid())
                .worldUuid(request.worldUuid())
                .worldName(request.worldName())
                .coords(request.x(), request.y(), request.z())
                .blockDefId(request.blockDefId())
                .creatorUuid(request.creatorUuid())
                .lifecycleState(request.lifecycleState())
                .cellState(request.cellState())
                .revisions(request.placedDefRevision(), request.contentRev())
                .visibility(request.visibility())
                .actorAliveOnline(alive)
                .chunkLoaded(chunkLoaded)
                .withinBorder(withinBorder)
                .sameWorld(request.sameWorld())
                .breakTokenValid(request.breakTokenValid())
                .frozenRecordPresent(request.frozenRecordPresent())
                .placedRowAbsent(request.placedRowAbsent())
                .inventoryItemMatches(request.inventoryItemMatches())
                .teleportSafety(request.teleportSafety())
                .physics(request.physics())
                .placement(request.placementId(), request.placementGen())
                .serverTick(request.serverTick())
                .causalToken(request.causalToken())
                .chanceRollPercent(request.chanceRollPercent())
                .build();
    }

    // ------------------------------------------------------------ authorization

    /**
     * Pure 4-axis authorization (no effects, no budget consumption). Also enforces,
     * at runtime, the same matrix/REDSTONE_ON/pulse-physics rules the validator
     * enforces pre-charge, plus teleport-safety pre-checks for teleport nodes.
     */
    public AuthorizationResult authorize(BlockScriptAst ast, VmExecutionRequest request) {
        Objects.requireNonNull(request, "request");
        List<String> state = new ArrayList<>();
        List<String> revision = new ArrayList<>();
        List<String> target = new ArrayList<>();
        List<String> distribution = new ArrayList<>();

        List<ScriptNode> matching = matchingNodes(ast, request.trigger());
        if (ast == null || ast.nodes().isEmpty()) {
            target.add("EMPTY_SCRIPT");
        } else {
            try {
                ast.validate();
            } catch (IllegalArgumentException ex) {
                target.add("SCRIPT_AST_INVALID: " + ex.getMessage());
            }
        }
        for (ScriptNode node : matching) {
            if (!BlockScriptPolicyValidator.isAllowed(node.trigger(), node.action())) {
                target.add("INVALID_SCRIPT_COMBINATION trigger=" + node.trigger() + " action=" + node.action());
            }
            if (node.condition() == Condition.REDSTONE_ON
                    && (node.trigger() == Trigger.ON_INVENTORY || node.trigger() == Trigger.ON_BREAK)) {
                target.add("INVALID_SCRIPT_COMBINATION trigger=" + node.trigger() + " condition=REDSTONE_ON");
            }
        }

        // Subject/trigger consistency (design 4.1 three subjects).
        boolean humanLike = request.subjectKind() != VmSubjectKind.UNMANNED;
        switch (request.subjectKind()) {
            case HUMAN_ACTOR -> {
                if (request.trigger() == Trigger.ON_INVENTORY
                        || request.trigger() == Trigger.ON_PERIODIC
                        || request.trigger() == Trigger.ON_REDSTONE_POWER) {
                    target.add("SUBJECT_TRIGGER_MISMATCH HUMAN_ACTOR cannot fire " + request.trigger());
                }
                if (isBlank(request.actorUuid())) {
                    target.add("ACTOR_REQUIRED for HUMAN_ACTOR");
                }
            }
            case UNMANNED -> {
                if (request.trigger() != Trigger.ON_PERIODIC
                        && request.trigger() != Trigger.ON_REDSTONE_POWER) {
                    target.add("SUBJECT_TRIGGER_MISMATCH UNMANNED cannot fire " + request.trigger()
                            + " (unmanned ON_BREAK is never authorized)");
                }
                if (!isBlank(request.actorUuid())) {
                    target.add("UNMANNED subject must not carry an actor uuid");
                }
            }
            case INVENTORY_HOLDER -> {
                if (request.trigger() != Trigger.ON_INVENTORY) {
                    target.add("SUBJECT_TRIGGER_MISMATCH INVENTORY_HOLDER cannot fire " + request.trigger());
                }
                if (isBlank(request.actorUuid())) {
                    target.add("ACTOR_REQUIRED for INVENTORY_HOLDER");
                }
            }
        }

        // Axis 1 STATE.
        if (request.lifecycleState() != BlockLifecycleState.ACTIVE) {
            state.add("lifecycle_state != ACTIVE: " + request.lifecycleState());
        }
        if (request.trigger() == Trigger.ON_BREAK) {
            if (!request.frozenRecordPresent()) {
                state.add("FROZEN_BREAK_RECORD_MISSING");
            }
            if (!"ACTIVE".equals(request.cellState())) {
                state.add("prev_cell_state != ACTIVE: " + request.cellState());
            }
            if (!request.placedRowAbsent()) {
                state.add("PLACED_ROW_STILL_EXISTS (boundary-1 must have deleted it)");
            }
        } else if (request.trigger() == Trigger.ON_INVENTORY) {
            if (!request.inventoryItemMatches()) {
                state.add("INVENTORY_ITEM_MISMATCH (rev/creator/def/host)");
            }
        } else if (!"ACTIVE".equals(request.cellState())) {
            state.add("cell_state != ACTIVE: " + request.cellState());
        }

        // Axis 2 REVISION.
        if (request.contentRev() < 1 || request.placedDefRevision() != request.contentRev()) {
            revision.add("revision mismatch placed/frozen/item=" + request.placedDefRevision()
                    + " content_rev=" + request.contentRev());
        }

        // Axis 3 TARGET.
        ProtectionDecision protection = evaluateProtectionAt(request);
        if (protection == ProtectionDecision.UNKNOWN) {
            target.add("PROTECTION_UNKNOWN_FAIL_CLOSED");
        } else if (protection == ProtectionDecision.DENY) {
            target.add("PROTECTION_DENY");
        }
        if (!request.chunkLoaded()) {
            target.add("CHUNK_NOT_LOADED");
        }
        if (!request.withinBorder()) {
            target.add("OUTSIDE_WORLD_BORDER");
        }
        if (humanLike) {
            if (!request.sameWorld()) {
                target.add("ACTOR_NOT_SAME_WORLD");
            }
            if (!request.actorAliveOnline()) {
                target.add("ACTOR_NOT_ALIVE_ONLINE");
            }
        }
        if (request.trigger() == Trigger.ON_BREAK && !request.breakTokenValid()) {
            target.add("BREAK_TOKEN_INVALID");
        }
        boolean hasPulse = matching.stream().anyMatch(n -> n.action() == ActionKind.PULSE_REDSTONE);
        if (hasPulse && !BlockScriptPolicyValidator.isPulsePhysicsCompatible(request.physics())) {
            target.add("PULSE_PHYSICS_INCOMPATIBLE (needs conductive + SOLID)");
        }
        for (ScriptNode node : matching) {
            if (node.action() == ActionKind.TELEPORT) {
                for (String violation : teleportSafetyViolations(request, node)) {
                    target.add("TELEPORT_" + violation);
                }
            }
        }

        // Axis 4 DISTRIBUTION (tombstone stops; PRIVATE placed/inventory still works).
        if (request.lifecycleState() == BlockLifecycleState.DELETED_TOMBSTONE) {
            distribution.add("DELETED_TOMBSTONE");
        }
        // P-2 #9: visibility is mandatory — null (a forgotten builder field) denies
        // exactly like a wrong value; only PRIVATE/PUBLIC may pass the axis.
        if (request.visibility() == null) {
            distribution.add("VISIBILITY_REQUIRED (PRIVATE/PUBLIC)");
        } else if (!"PRIVATE".equals(request.visibility()) && !"PUBLIC".equals(request.visibility())) {
            distribution.add("VISIBILITY_MISMATCH: " + request.visibility());
        }

        return new AuthorizationResult(List.of(
                new AxisAuthorization(Axis.STATE, state.isEmpty(), state),
                new AxisAuthorization(Axis.REVISION, revision.isEmpty(), revision),
                new AxisAuthorization(Axis.TARGET, target.isEmpty(), target),
                new AxisAuthorization(Axis.DISTRIBUTION, distribution.isEmpty(), distribution)));
    }

    /** Teleport landing violations for one node; empty means the landing is safe. */
    public List<String> teleportSafetyViolations(VmExecutionRequest request, ScriptNode node) {
        TeleportSafetyEvidence ev = request.teleportSafety();
        if (ev == null) {
            return List.of("SAFETY_EVIDENCE_MISSING");
        }
        List<String> violations = new ArrayList<>();
        if (!ev.sameWorld()) {
            violations.add("NOT_SAME_WORLD");
        }
        if (!ev.withinBorder()) {
            violations.add("OUTSIDE_WORLD_BORDER");
        }
        if (!ev.chunkLoadedAtDestination()) {
            violations.add("DESTINATION_CHUNK_NOT_LOADED");
        }
        if (!ev.footingSolidSafe()) {
            violations.add("FOOTING_NOT_SOLID_SAFE");
        }
        if (!ev.headroomTwoPassable()) {
            violations.add("HEADROOM_TWO_BLOCKS_BLOCKED");
        }
        if (!ev.landingSafe()) {
            violations.add("LANDING_SPACE_UNSAFE");
        }
        double maxDistance = node.teleportDistance() == null ? 0.0 : node.teleportDistance();
        // P-2 #10: the VM re-checks finiteness itself (records reject these too, so a
        // non-finite value can only arrive via a hostile/buggy port implementation).
        if (!Double.isFinite(ev.destinationX()) || !Double.isFinite(ev.destinationY())
                || !Double.isFinite(ev.destinationZ())) {
            violations.add("NONFINITE_DESTINATION_COORDINATES");
        }
        if (!Double.isFinite(ev.actualDistance())) {
            violations.add("NONFINITE_ACTUAL_DISTANCE: " + ev.actualDistance());
        } else if (ev.actualDistance() < 0) {
            violations.add("NEGATIVE_ACTUAL_DISTANCE: " + ev.actualDistance());
        }
        if (!Double.isFinite(maxDistance)) {
            violations.add("NONFINITE_NODE_DISTANCE: " + maxDistance);
        }
        try {
            CanonicalDecimal.requireTeleportDistance(CanonicalDecimal.format(maxDistance));
        } catch (IllegalArgumentException ex) {
            violations.add("NONCANONICAL_DISTANCE: " + ex.getMessage());
        }
        if (ev.actualDistance() > maxDistance) {
            violations.add("DISTANCE_EXCEEDS_NODE_LIMIT actual=" + ev.actualDistance() + " max=" + maxDistance);
        }
        if (ev.actualDistance() > BlockScriptAst.MAX_TELEPORT_DISTANCE) {
            violations.add("DISTANCE_EXCEEDS_GLOBAL_LIMIT actual=" + ev.actualDistance());
        }
        ProtectionDecision destProtection = evaluateProtection(new ProtectionQuery(
                ev.destinationWorldName(),
                (int) Math.floor(ev.destinationX()),
                (int) Math.floor(ev.destinationY()),
                (int) Math.floor(ev.destinationZ())));
        if (destProtection == ProtectionDecision.UNKNOWN) {
            violations.add("DESTINATION_PROTECTION_UNKNOWN_FAIL_CLOSED");
        } else if (destProtection == ProtectionDecision.DENY) {
            violations.add("DESTINATION_PROTECTION_DENY");
        }
        return List.copyOf(violations);
    }

    // --------------------------------------------------------------- execution

    /**
     * Executes all nodes matching the request trigger, in script order. Authorization
     * runs first; the per-tick trigger slot (64/tick, 65th skipped) is acquired only
     * for authorized executions. Each node spends its causal cost before condition
     * evaluation; each action re-checks protection (and, for teleport/pulse, its
     * route-specific safety) immediately before the port effect. Any port exception
     * stops execution as {@link VmOutcome#UNKNOWN_PARTIAL} -- never replayed.
     */
    public synchronized VmExecutionResult execute(BlockScriptAst ast, VmExecutionRequest request) {
        Objects.requireNonNull(request, "request");
        AuthorizationResult authorization = authorize(ast, request);
        if (!authorization.allowed()) {
            return new VmExecutionResult(VmOutcome.DENIED, authorization, 0, 0, 0, false,
                    List.of(), authorization.reasons());
        }
        List<ScriptNode> matching = matchingNodes(ast, request.trigger());
        if (matching.isEmpty()) {
            return new VmExecutionResult(VmOutcome.NO_MATCHING_NODES, authorization, 0, 0, 0, false,
                    List.of(), List.of("NO_MATCHING_NODES trigger=" + request.trigger()));
        }
        if (!tryAcquireTickSlot(request.serverTick())) {
            return new VmExecutionResult(VmOutcome.SKIPPED_TICK_BUDGET, authorization, 0, 0, 0, false,
                    List.of(), List.of("TICK_BUDGET_EXCEEDED tick=" + request.serverTick()
                            + " limit=" + MAX_TRIGGERS_PER_TICK));
        }
        if (request.trigger() == Trigger.ON_INVENTORY) {
            Long last = lastInventoryTick.get(request.actorUuid());
            if (last != null && request.serverTick() - last < COOLDOWN_TICKS) {
                return new VmExecutionResult(VmOutcome.DENIED, authorization, 0, 0, 0, false,
                        List.of(), List.of("INVENTORY_COOLDOWN tick=" + request.serverTick()
                                + " last=" + last + " cooldown=" + COOLDOWN_TICKS));
            }
            lastInventoryTick.put(request.actorUuid(), request.serverTick());
        }

        CausalBudgetToken token = request.causalToken() != null ? request.causalToken()
                : new CausalBudgetToken("ephemeral:" + request.serverTick() + ":" + request.trigger(),
                        request.placementId(), request.placementGen());
        List<String> log = new ArrayList<>();
        List<String> reasons = new ArrayList<>();
        int executed = 0;
        int skippedByCondition = 0;
        int deniedActions = 0;

        for (int i = 0; i < matching.size(); i++) {
            ScriptNode node = matching.get(i);
            if (!token.trySpendSteps(node.estimatedSteps())) {
                String reason = "CAUSAL_BUDGET_EXCEEDED node[" + i + "] cost=" + node.estimatedSteps()
                        + " remaining=" + token.remainingSteps();
                if (executed == 0) {
                    return new VmExecutionResult(VmOutcome.DENIED, authorization, 0, skippedByCondition,
                            deniedActions, false, log, withReason(reasons, reason));
                }
                return new VmExecutionResult(VmOutcome.UNKNOWN_PARTIAL, authorization, executed,
                        skippedByCondition, deniedActions, true, log, withReason(reasons, reason));
            }
            if (!evaluateCondition(node, request)) {
                skippedByCondition++;
                log.add("node[" + i + "] CONDITION_NOT_MET action=" + node.action());
                continue;
            }
            // Per-action full re-authorization (design 4.3 / P-2 #8): before every
            // action apply, re-read the world facts and re-run all four axes — not
            // protection alone, and never a silent initial-snapshot fallback.
            VmExecutionRequest freshRequest;
            try {
                freshRequest = freshRequestForAction(request);
                AuthorizationResult actionAuthorization = authorize(ast, freshRequest);
                if (!actionAuthorization.allowed()) {
                    deniedActions++;
                    reasons.add("node[" + i + "] REAUTHORIZATION_DENIED action=" + node.action()
                            + ": " + String.join(";", actionAuthorization.reasons()));
                    continue;
                }
            } catch (RuntimeException ex) {
                deniedActions++;
                reasons.add("node[" + i + "] REAUTHORIZATION_REFRESH_FAILURE action=" + node.action()
                        + ": " + ex.getMessage());
                continue;
            }
            try {
                ActionOutcome outcome = applyAction(node, freshRequest, i, token);
                switch (outcome) {
                    case EXECUTED -> executed++;
                    case DENIED_ACTION -> deniedActions++;
                }
            } catch (RuntimeException ex) {
                String reason = "ACTION_PORT_FAILURE node[" + i + "] action=" + node.action()
                        + ": " + ex.getMessage();
                return new VmExecutionResult(VmOutcome.UNKNOWN_PARTIAL, authorization, executed,
                        skippedByCondition, deniedActions, true, log, withReason(reasons, reason));
            }
        }
        VmOutcome outcome = deniedActions == 0 ? VmOutcome.COMPLETED : VmOutcome.COMPLETED_WITH_DENIALS;
        return new VmExecutionResult(outcome, authorization, executed, skippedByCondition, deniedActions,
                executed > 0, log, reasons);
    }

    private enum ActionOutcome { EXECUTED, DENIED_ACTION }

    private ActionOutcome applyAction(
            ScriptNode node, VmExecutionRequest request, int index, CausalBudgetToken token) {
        String actor = request.actorUuid();
        switch (node.action()) {
            case MESSAGE -> {
                worldPort.sendMessage(actor, node.message());
                return ActionOutcome.EXECUTED;
            }
            case SOUND -> {
                worldPort.playSound(request.worldUuid(), request.x(), request.y(), request.z(), node.soundId());
                return ActionOutcome.EXECUTED;
            }
            case PARTICLE -> {
                worldPort.spawnParticle(request.worldUuid(), request.x(), request.y(), request.z(), node.particleId());
                return ActionOutcome.EXECUTED;
            }
            case EFFECT -> {
                worldPort.applyEffect(actor, node.effectId(), node.effectAmplifier(), node.effectDurationSeconds());
                return ActionOutcome.EXECUTED;
            }
            case LAUNCH -> {
                double speed = canonicalLaunchSpeed(node, index);
                if (!tryConsumeActionCooldown(actor, node.action(), request.serverTick())) {
                    return ActionOutcome.DENIED_ACTION;
                }
                worldPort.launchActor(actor, speed);
                return ActionOutcome.EXECUTED;
            }
            case TELEPORT -> {
                if (!teleportSafetyViolations(request, node).isEmpty()) {
                    return ActionOutcome.DENIED_ACTION;
                }
                if (!tryConsumeActionCooldown(actor, node.action(), request.serverTick())) {
                    return ActionOutcome.DENIED_ACTION;
                }
                TeleportSafetyEvidence ev = request.teleportSafety();
                worldPort.teleportActor(actor, ev.destination());
                return ActionOutcome.EXECUTED;
            }
            case GLOW -> {
                worldPort.glowCell(request.worldUuid(), request.x(), request.y(), request.z(), node.durationTicks());
                return ActionOutcome.EXECUTED;
            }
            case PULSE_REDSTONE -> {
                return applyPulseAction(node, request, token);
            }
            case BREAK_SELF -> {
                boolean accepted = worldPort.requestBreakSelf(
                        request.worldUuid(), request.x(), request.y(), request.z(), actor);
                return accepted ? ActionOutcome.EXECUTED : ActionOutcome.DENIED_ACTION;
            }
        }
        throw new IllegalStateException("unhandled action " + node.action());
    }

    private ActionOutcome applyPulseAction(
            ScriptNode node, VmExecutionRequest request, CausalBudgetToken token) {
        if (request.placementId() == null || request.placementGen() < 1) {
            return ActionOutcome.DENIED_ACTION;
        }
        Optional<ActivePulse> active = pulsePort.findActivePulse(
                request.worldUuid(), request.x(), request.y(), request.z(),
                request.placementId(), request.placementGen());
        PulseResult result;
        if (active.isPresent() && "POWERED".equals(active.get().pulseState())) {
            ActivePulse existing = active.get();
            result = pulsePort.requestExtend(new PulseRequest(
                    PulseRequestKind.EXTEND, request.worldUuid(), request.x(), request.y(), request.z(),
                    request.placementId(), request.placementGen(), request.blockDefId(),
                    node.durationTicks(), token.originId(), node.chainDepth(),
                    existing.pulseId(), existing.pulseGen(), request.serverTick(), request.physics()));
        } else if (active.isEmpty()) {
            result = pulsePort.requestStart(new PulseRequest(
                    PulseRequestKind.START, request.worldUuid(), request.x(), request.y(), request.z(),
                    request.placementId(), request.placementGen(), request.blockDefId(),
                    node.durationTicks(), token.originId(), node.chainDepth(),
                    null, null, request.serverTick(), request.physics()));
        } else {
            // PREPARED/EXTENDING/RESTORING/UNKNOWN rows are owned by their own
            // pulse boundary; the VM must not start, extend or restore over them.
            return ActionOutcome.DENIED_ACTION;
        }
        if (result == null) {
            throw new IllegalStateException("pulse port returned null result");
        }
        return switch (result.outcome()) {
            case STARTED, EXTENDED -> ActionOutcome.EXECUTED;
            case UNKNOWN -> throw new IllegalStateException(
                    "pulse port UNKNOWN: " + result.detail());
            case RESTORED, REJECTED_CONFLICT, REJECTED_PHYSICS -> ActionOutcome.DENIED_ACTION;
        };
    }

    // ------------------------------------------------------------- pulse delegation

    /** START delegation with the frozen pulse-physics gate applied before the port. */
    public PulseResult startPulse(PulseRequest request) {
        requireKind(request, PulseRequestKind.START);
        if (!BlockScriptPolicyValidator.isPulsePhysicsCompatible(request.physics())) {
            return PulseResult.rejected(PulseOutcome.REJECTED_PHYSICS,
                    "PULSE_REDSTONE requires redstoneConductive==true && renderLayer==SOLID");
        }
        return pulsePort.requestStart(request);
    }

    /** EXTEND delegation (existing POWERED row only; plugin lane owns pls-e boundary). */
    public PulseResult extendPulse(PulseRequest request) {
        requireKind(request, PulseRequestKind.EXTEND);
        if (!BlockScriptPolicyValidator.isPulsePhysicsCompatible(request.physics())) {
            return PulseResult.rejected(PulseOutcome.REJECTED_PHYSICS,
                    "PULSE_REDSTONE requires redstoneConductive==true && renderLayer==SOLID");
        }
        return pulsePort.requestExtend(request);
    }

    /**
     * RESTORE delegation: the port/plugin lane restores the original block data and
     * stamps a restore-only new {@code mirror_gen} (pls-r boundary); the returned
     * {@link PulseResult#mirrorGen()} is that fresh generation.
     */
    public PulseResult restorePulse(PulseRequest request) {
        requireKind(request, PulseRequestKind.RESTORE);
        if (!BlockScriptPolicyValidator.isPulsePhysicsCompatible(request.physics())) {
            return PulseResult.rejected(PulseOutcome.REJECTED_PHYSICS,
                    "PULSE_REDSTONE requires redstoneConductive==true && renderLayer==SOLID");
        }
        return pulsePort.requestRestore(request);
    }

    private static void requireKind(PulseRequest request, PulseRequestKind expected) {
        Objects.requireNonNull(request, "request");
        if (request.kind() != expected) {
            throw new IllegalArgumentException("expected pulse request kind " + expected
                    + " but got " + request.kind());
        }
    }

    // ------------------------------------------------------------------ internals

    private boolean evaluateCondition(ScriptNode node, VmExecutionRequest request) {
        return switch (node.condition()) {
            case ALWAYS -> true;
            case CHANCE_PERCENT -> request.chanceRollPercent() >= 1 && request.chanceRollPercent() <= 100
                    && node.chancePercent() != null && request.chanceRollPercent() <= node.chancePercent();
            case IS_DAY -> worldPort.isDay(request.worldUuid());
            case IS_NIGHT -> !worldPort.isDay(request.worldUuid());
            case REDSTONE_ON -> worldPort.isRedstonePowered(
                    request.worldUuid(), request.x(), request.y(), request.z());
            case PLAYER_WITHIN_RADIUS -> node.playerRadius() != null && worldPort.hasPlayerWithinRadius(
                    request.worldUuid(), request.x(), request.y(), request.z(), node.playerRadius());
        };
    }

    private double canonicalLaunchSpeed(ScriptNode node, int index) {
        String canonical = CanonicalDecimal.format(node.launchSpeed());
        CanonicalDecimal.requireLaunchSpeed(canonical);
        return CanonicalDecimal.toDoubleBounded(canonical);
    }

    /** 20-tick per-(actor, action-kind) cooldown; consumable only by an allowed attempt. */
    private boolean tryConsumeActionCooldown(String actorUuid, ActionKind action, long serverTick) {
        String key = actorUuid + "|" + action.name();
        Long last = lastActionCooldownTick.get(key);
        if (last != null && serverTick - last < COOLDOWN_TICKS) {
            return false;
        }
        lastActionCooldownTick.put(key, serverTick);
        return true;
    }

    synchronized boolean tryAcquireTickSlot(long serverTick) {
        if (serverTick != tickBudgetEpoch) {
            tickBudgetEpoch = serverTick;
            tickBudgetUsed = 0;
        }
        if (tickBudgetUsed >= MAX_TRIGGERS_PER_TICK) {
            return false;
        }
        tickBudgetUsed++;
        return true;
    }

    /** Test/observability peek at the current tick's trigger consumption. */
    public synchronized int tickBudgetUsed(long serverTick) {
        return serverTick == tickBudgetEpoch ? tickBudgetUsed : 0;
    }

    /** Clears cooldown memory (plugin reload/shutdown paths only; never per-trigger). */
    public synchronized void clearCooldowns() {
        lastActionCooldownTick.clear();
        lastInventoryTick.clear();
    }

    private static List<ScriptNode> matchingNodes(BlockScriptAst ast, Trigger trigger) {
        if (ast == null) {
            return List.of();
        }
        List<ScriptNode> out = new ArrayList<>();
        for (ScriptNode node : ast.nodes()) {
            if (node.trigger() == trigger) {
                out.add(node);
            }
        }
        return out;
    }

    /** Policy pre-check helper for the plugin lane (save/quote/confirm reuse). */
    public ScriptValidationResult validatePolicy(BlockScriptAst ast, BlockPhysicsSpec physics) {
        return policyValidator.validate(ast, physics);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static List<String> withReason(List<String> reasons, String reason) {
        List<String> out = new ArrayList<>(reasons);
        out.add(reason);
        return out;
    }
}
