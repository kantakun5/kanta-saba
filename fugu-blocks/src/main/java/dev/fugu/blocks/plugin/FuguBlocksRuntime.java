package dev.fugu.blocks.plugin;

import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.compat.OptionalPluginPresence;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.blocks.order.ScriptPolicyPort;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.verify.StartupGateChain;
import dev.fugu.blocks.verify.UpstreamDrainAttestationVerifier;
import dev.fugu.blocks.vm.BlockScriptPolicyValidator;
import dev.fugu.blocks.vm.VmPulsePort;
import dev.fugu.blocks.vm.VmWorldPort;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.blocks.world.WorldProtectionListenerSupport;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CanonicalDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Paper-independent assembly and lifecycle core (B-233b design 1.2 B, ranks
 * 1..7): runs the single-gate-at-a-time {@link StartupGateChain}, holds every
 * port adapter, publishes only the immutable {@link ImmutableCustomBlockService}
 * SPI, and owns the drain/halt lifecycle through {@link RuntimeExecutionGate}.
 *
 * <p>Fail-closed discipline: the first failing gate stops the chain (later
 * gates are never evaluated), the runtime flips to {@code HALTED} with that
 * single gate code as the reason, and no port is ever invoked by {@link #start()}
 * itself — startup performs zero durable writes. A non-{@code NORMAL_START}
 * classification (rank 5) is a read-only halt: no implicit repair, sweep,
 * anchor follow or writer promotion is attempted here. The map query SPI is
 * never registered in Wave 2 ({@link ImmutableCustomBlockService#MAP_QUERY_SPI_REGISTERED}
 * stays {@code false}).
 */
public final class FuguBlocksRuntime {

    public enum State { NEW, RUNNING, DRAINING, HALTED, STOPPED }

    /** Rank-3 dependency verdict supplied by the plugin lane (class supply + currency gate + adapter init). */
    public record DependencyVerdict(boolean passed, List<String> problems) {
        public DependencyVerdict {
            problems = problems == null ? List.of() : List.copyOf(problems);
            if (passed && !problems.isEmpty()) {
                throw new IllegalArgumentException("a passing dependency verdict carries no problems");
            }
            if (!passed && problems.isEmpty()) {
                throw new IllegalArgumentException("a failing dependency verdict must carry its problems");
            }
        }

        public static DependencyVerdict ok() {
            return new DependencyVerdict(true, List.of());
        }

        public static DependencyVerdict fail(List<String> problems) {
            return new DependencyVerdict(false, problems);
        }
    }

    /** Probe facts for ranks 1..7, supplied fresh by the plugin lane at evaluation time. */
    public record GateFacts(
            BooleanSupplier rank1Active,
            Supplier<dev.fugu.blocks.compat.VaultEconomyGate.Observation> vaultObservation,
            Supplier<DependencyVerdict> rank3Dependencies,
            Supplier<Map<String, OptionalPluginPresence>> copresencePresence,
            Supplier<StartupClassificationReport> classification,
            BooleanSupplier preflightProved,
            Supplier<UpstreamDrainAttestationVerifier.VerificationResult> upstreamDrain,
            BooleanSupplier writerPromotionProved) {
        public GateFacts {
            Objects.requireNonNull(rank1Active, "rank1Active");
            Objects.requireNonNull(vaultObservation, "vaultObservation");
            Objects.requireNonNull(rank3Dependencies, "rank3Dependencies");
            Objects.requireNonNull(copresencePresence, "copresencePresence");
            Objects.requireNonNull(classification, "classification");
            Objects.requireNonNull(preflightProved, "preflightProved");
            Objects.requireNonNull(upstreamDrain, "upstreamDrain");
            Objects.requireNonNull(writerPromotionProved, "writerPromotionProved");
        }

        /** Legacy 7-fact form: writer promotion is not additionally proved (test compatibility). */
        public GateFacts(
                BooleanSupplier rank1Active,
                Supplier<dev.fugu.blocks.compat.VaultEconomyGate.Observation> vaultObservation,
                Supplier<DependencyVerdict> rank3Dependencies,
                Supplier<Map<String, OptionalPluginPresence>> copresencePresence,
                Supplier<StartupClassificationReport> classification,
                BooleanSupplier preflightProved,
                Supplier<UpstreamDrainAttestationVerifier.VerificationResult> upstreamDrain) {
            this(rank1Active, vaultObservation, rank3Dependencies, copresencePresence,
                    classification, preflightProved, upstreamDrain, () -> true);
        }
    }

    /** Every adapter port wired by the plugin lane; construction order is fixed by the plugin. */
    public record Ports(
            ScriptPolicyPort scriptPolicyPort,
            VmWorldPort vmWorldPort,
            VmPulsePort vmPulsePort,
            SinkSettlementService.SinkGatewayPort sinkGatewayPort,
            SinkSettlementService.CoreEvidencePort coreEvidencePort,
            SinkSettlementService.DefinitionRegistrationPort definitionRegistrationPort,
            BlockTextureTokenService.TokenEligibilityPort tokenEligibilityPort,
            WorldProtectionListenerSupport protectionSupport,
            ImmutableCustomBlockService customBlockService,
            ChunkSyncManager chunkSyncManager,
            RuntimeExecutionGate executionGate) {
        public Ports {
            Objects.requireNonNull(scriptPolicyPort, "scriptPolicyPort");
            Objects.requireNonNull(vmWorldPort, "vmWorldPort");
            Objects.requireNonNull(vmPulsePort, "vmPulsePort");
            Objects.requireNonNull(sinkGatewayPort, "sinkGatewayPort");
            Objects.requireNonNull(coreEvidencePort, "coreEvidencePort");
            Objects.requireNonNull(definitionRegistrationPort, "definitionRegistrationPort");
            Objects.requireNonNull(tokenEligibilityPort, "tokenEligibilityPort");
            Objects.requireNonNull(protectionSupport, "protectionSupport");
            Objects.requireNonNull(customBlockService, "customBlockService");
            Objects.requireNonNull(chunkSyncManager, "chunkSyncManager");
            Objects.requireNonNull(executionGate, "executionGate");
        }
    }

    private final GateFacts facts;
    private final Ports ports;
    private final Consumer<String> probeLog;
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    private final AtomicReference<StartupGateChain.ChainResult> chainResult = new AtomicReference<>();
    private final AtomicReference<StartupClassificationReport> lastClassification = new AtomicReference<>();
    private final AtomicReference<String> haltReason = new AtomicReference<>();
    private volatile dev.fugu.blocks.net.DbStudioActionPort.AnchorPublishPort anchorPublishPort;

    public FuguBlocksRuntime(GateFacts facts, Ports ports) {
        this(facts, ports, message -> {});
    }

    public FuguBlocksRuntime(GateFacts facts, Ports ports, Consumer<String> probeLog) {
        this.facts = Objects.requireNonNull(facts, "facts");
        this.ports = Objects.requireNonNull(ports, "ports");
        this.probeLog = Objects.requireNonNull(probeLog, "probeLog");
    }

    /**
     * Runs ranks 1..7 in strict order. On the first failure the runtime halts
     * fail-closed (single gate code, zero writes, later gates unevaluated);
     * on full pass it becomes {@code RUNNING} and the plugin lane may register
     * the service and open the writer connection.
     */
    public synchronized StartupGateChain.ChainResult start() {
        State current = state.get();
        if (current == State.RUNNING || current == State.DRAINING) {
            return chainResult.get();
        }
        if (current == State.HALTED || current == State.STOPPED) {
            throw new IllegalStateException("runtime already terminally stopped: " + current);
        }
        StartupGateChain chain = new StartupGateChain(List.of(
                new StartupGateChain.SimpleGate(1, () -> facts.rank1Active().getAsBoolean()
                        ? StartupGateChain.GateOutcome.pass("desired-state-active")
                        : StartupGateChain.GateOutcome.fail(
                                StartupGateChain.CODE_RANK1, "desired-state-not-active")),
                StartupGateChain.rank2VaultGate(facts.vaultObservation()),
                new StartupGateChain.SimpleGate(3, () -> {
                    DependencyVerdict verdict = facts.rank3Dependencies().get();
                    if (verdict == null) {
                        return StartupGateChain.GateOutcome.fail(
                                StartupGateChain.CODE_RANK3, "dependency-verdict-missing");
                    }
                    return verdict.passed()
                            ? StartupGateChain.GateOutcome.pass("dependencies-supplied:" + verdict.problems().size())
                            : StartupGateChain.GateOutcome.fail(StartupGateChain.CODE_RANK3, verdict.problems());
                }),
                new StartupGateChain.SimpleGate(4, () -> {
                    WorldProtectionListenerSupport.CoexistenceStop stop =
                            ports.protectionSupport().checkInternalCoexistence(facts.copresencePresence().get());
                    if (!stop.stop()) {
                        return StartupGateChain.GateOutcome.pass("no-unproven-copresence");
                    }
                    // Rank 4 failures always carry the rank-4 canonical code
                    // (StartupGateChain enforces canonical codes per rank);
                    // the underlying decision stays visible in the reasons.
                    String code = StartupGateChain.CODE_RANK4;
                    return StartupGateChain.GateOutcome.fail(code,
                            "copresence-decision=" + stop.decision()
                                    + (stop.pluginName() == null ? "" : " plugin=" + stop.pluginName()));
                }),
                StartupGateChain.rank5ClassificationGate(() -> {
                    StartupClassificationReport report = facts.classification().get();
                    lastClassification.set(report);
                    return report;
                }),
                new StartupGateChain.SimpleGate(6, () -> facts.preflightProved().getAsBoolean()
                        ? StartupGateChain.GateOutcome.pass("p1-preflight-proved")
                        : StartupGateChain.GateOutcome.fail(
                                StartupGateChain.CODE_RANK6, "p1-preflight-unproved")),
                StartupGateChain.rank7UpstreamDrainGate(facts.upstreamDrain())),
                probeLog);
        StartupGateChain.ChainResult result = chain.run();
        chainResult.set(result);
        if (!result.passed()) {
            String reason = result.firstFailure().gateCode() + ":" + result.firstFailure().reasons();
            haltReason.set(reason);
            // In-memory O(1) halt only: no durable write is performed by start() on any path.
            ports.executionGate().triggerHalt(reason);
            state.set(State.HALTED);
            return result;
        }
        if (ports.customBlockService().isMapQuerySpiRegistered()) {
            // Defensive: Wave 2 must never register the map SPI (Immutable returns false by construction).
            String reason = "map-query-spi-registered-forbidden";
            haltReason.set(reason);
            ports.executionGate().triggerHalt(reason);
            state.set(State.HALTED);
            return result;
        }
        // P1-1: a writer is never promoted without the anchor publish gate wired.
        if (anchorPublishPort == null) {
            String reason = "anchor-publish-gate-not-wired";
            haltReason.set(reason);
            ports.executionGate().triggerHalt(reason);
            state.set(State.HALTED);
            return result;
        }
        // P1-7 part 2: the bound live-source/copy generation match is re-proved
        // immediately before writer promotion; a mismatch halts fail-closed.
        boolean promotionProved;
        try {
            promotionProved = facts.writerPromotionProved().getAsBoolean();
        } catch (RuntimeException ex) {
            promotionProved = false;
        }
        if (!promotionProved) {
            String reason = "writer-promotion-unproved:live-source-copy-mismatch";
            haltReason.set(reason);
            ports.executionGate().triggerHalt(reason);
            state.set(State.HALTED);
            return result;
        }
        state.set(State.RUNNING);
        return result;
    }

    /** Planned drain: stops new admissions through the single execution gate (never softens HALTED). */
    public synchronized GateState drain() {
        GateState gate = ports.executionGate().beginDrain();
        if (state.get() == State.RUNNING) {
            state.set(State.DRAINING);
        }
        return gate;
    }

    /** Irreversible halt with a recorded reason (abnormality overwrites any drain). */
    public synchronized GateState halt(String reason) {
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) {
            throw new IllegalArgumentException("halt reason must not be blank");
        }
        haltReason.compareAndSet(null, reason);
        ports.executionGate().triggerHalt(reason);
        state.set(State.HALTED);
        return ports.executionGate().state();
    }

    /**
     * Safe shutdown: begins the planned drain and stops this runtime. In-flight
     * durable work is left to the ledger/anchor for next-start reconciliation —
     * shutdown never waits on the main thread and never marks unfinished work done.
     */
    public synchronized GateState shutdown() {
        GateState gate = drain();
        if (state.get() != State.HALTED) {
            state.set(State.STOPPED);
        }
        return gate;
    }

    public boolean isRunning() {
        return state.get() == State.RUNNING;
    }

    public State state() {
        return state.get();
    }

    public GateState gateState() {
        return ports.executionGate().state();
    }

    public StartupGateChain.ChainResult chainResult() {
        return chainResult.get();
    }

    public StartupClassificationReport lastClassification() {
        return lastClassification.get();
    }

    public String haltReason() {
        String reason = haltReason.get();
        if (reason != null) {
            return reason;
        }
        return ports.executionGate().haltReason().orElse(null);
    }

    public Ports ports() {
        return ports;
    }

    /**
     * Wires the anchor publish port (plugin lane, before {@link #start()}).
     * {@code start()} halts fail-closed when a passing chain has no wired
     * publisher, so writer promotion can never happen without the gate.
     */
    public void setAnchorPublishPort(dev.fugu.blocks.net.DbStudioActionPort.AnchorPublishPort port) {
        this.anchorPublishPort = Objects.requireNonNull(port, "anchorPublishPort");
    }

    public dev.fugu.blocks.net.DbStudioActionPort.AnchorPublishPort anchorPublishPort() {
        return anchorPublishPort;
    }

    public boolean isAnchorWired() {
        return anchorPublishPort != null;
    }

    public RuntimeExecutionGate executionGate() {
        return ports.executionGate();
    }

    public ImmutableCustomBlockService customBlockService() {
        return ports.customBlockService();
    }

    /** Wave 2 invariant: the map query SPI is never registered. */
    public boolean isMapQuerySpiRegistered() {
        return ports.customBlockService().isMapQuerySpiRegistered();
    }

    /**
     * Read-only status lines for {@code /blockadmin status|info|diag}: gate
     * chain measured passes, the single failure (if any), the 3-frame
     * classification report, and the HALTED reason. This method performs no
     * writes and invokes no mutating port.
     */
    public List<String> statusLines() {
        List<String> lines = new ArrayList<>();
        lines.add("state=" + state.get() + " gate=" + gateState());
        StartupGateChain.ChainResult result = chainResult.get();
        if (result == null) {
            lines.add("gates=NOT_RUN passedRanks=[]");
        } else {
            lines.add("gates=" + (result.passed() ? "PASS" : "FAIL")
                    + " passedRanks=" + result.passedRanks());
            if (result.firstFailure() != null) {
                lines.add("firstFailure rank=" + result.firstFailure().rank()
                        + " code=" + result.firstFailure().gateCode()
                        + " reasons=" + result.firstFailure().reasons());
            }
        }
        StartupClassificationReport report = lastClassification.get();
        if (report == null) {
            lines.add("classification=NOT_RUN");
        } else {
            lines.add("classification primaryHaltCode=" + report.primaryHaltCode().haltCode());
            lines.add("classification observedReasons=" + report.observedReasons());
            lines.add("classification unobservableChecks=" + report.unobservableChecks());
            lines.add("classification unresolvedReconciliation=" + report.unresolvedReconciliation());
            lines.add("classification action=" + report.action());
        }
        String reason = haltReason();
        lines.add("haltReason=" + (reason == null ? "-" : reason));
        lines.add("mapQuerySpiRegistered=" + isMapQuerySpiRegistered() + " (Wave2 must be false)");
        lines.add("customBlockServiceInitialized=" + ports.customBlockService().isInitialized());
        return List.copyOf(lines);
    }

    // ------------------------------------------------------------ script policy adapter

    /**
     * Wires the VM-lane {@link BlockScriptPolicyValidator} behind the order
     * lane's {@link ScriptPolicyPort} (canonical script JSON in, verdict out).
     * Any unparseable script is invalid (fail-closed); an empty node list is valid.
     */
    public static ScriptPolicyPort scriptPolicyPort(BlockScriptPolicyValidator validator) {
        Objects.requireNonNull(validator, "validator");
        return canonicalScriptJson -> {
            if (canonicalScriptJson == null || canonicalScriptJson.isBlank()) {
                return true;
            }
            try {
                BlockScriptAst ast = parseCanonicalScriptJson(canonicalScriptJson);
                return validator.validate(ast).valid();
            } catch (RuntimeException ex) {
                return false;
            }
        };
    }

    /**
     * Parses the canonical stored script JSON
     * ({@code {"scriptVersion":1,"nodes":[{...}]}} — the same node shape the
     * V2 wire decoder produces) into a {@link BlockScriptAst}. Numbers arrive
     * as {@link Long} from the integer-only strict parser; launch/teleport
     * quantities must be canonical decimal strings.
     */
    public static BlockScriptAst parseCanonicalScriptJson(String canonicalScriptJson) {
        Object parsed = BlockWireProtocol.parseStrictJson(canonicalScriptJson);
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("script JSON must be an object");
        }
        long versionRaw = optLong(map, "scriptVersion", BlockScriptAst.SCRIPT_VERSION);
        if (versionRaw != BlockScriptAst.SCRIPT_VERSION) {
            throw new IllegalArgumentException("scriptVersion must be 1");
        }
        Object nodesRaw = map.get("nodes");
        if (!(nodesRaw instanceof List<?> nodes)) {
            throw new IllegalArgumentException("script JSON must carry a nodes list");
        }
        List<BlockScriptAst.ScriptNode> out = new ArrayList<>(nodes.size());
        for (Object raw : nodes) {
            if (!(raw instanceof Map<?, ?> node)) {
                throw new IllegalArgumentException("script node must be an object");
            }
            out.add(new BlockScriptAst.ScriptNode(
                    BlockScriptAst.Trigger.fromWireName(reqString(node, "trigger")),
                    BlockScriptAst.Condition.fromWireName(reqString(node, "condition")),
                    BlockScriptAst.ActionKind.fromWireName(reqString(node, "action")),
                    optInt(node, "periodicIntervalTicks"),
                    optInt(node, "chancePercent"),
                    optInt(node, "playerRadius"),
                    optString(node, "message"),
                    optString(node, "soundId"),
                    optString(node, "particleId"),
                    optString(node, "effectId"),
                    optInt(node, "effectAmplifier"),
                    optInt(node, "effectDurationSeconds"),
                    optCanonicalDecimal(node, "launchSpeed"),
                    optCanonicalDecimal(node, "teleportDistance"),
                    optInt(node, "durationTicks"),
                    reqInt(node, "chainDepth")));
        }
        return new BlockScriptAst(BlockScriptAst.SCRIPT_VERSION, out);
    }

    private static String reqString(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("script field must be a non-blank string: " + key);
        }
        return s;
    }

    private static String optString(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException("script field must be a string: " + key);
        }
        return s;
    }

    private static Integer optInt(Map<?, ?> map, String key) {
        Long value = optLongBoxed(map, key);
        if (value == null) {
            return null;
        }
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("script field out of int range: " + key);
        }
        return value.intValue();
    }

    private static int reqInt(Map<?, ?> map, String key) {
        Long value = optLongBoxed(map, key);
        if (value == null) {
            throw new IllegalArgumentException("script field must be present: " + key);
        }
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("script field out of int range: " + key);
        }
        return value.intValue();
    }

    private static long optLong(Map<?, ?> map, String key, long fallback) {
        Long value = optLongBoxed(map, key);
        return value == null ? fallback : value;
    }

    private static Long optLongBoxed(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Long n)) {
            throw new IllegalArgumentException("script field must be an integer: " + key);
        }
        return n;
    }

    private static Double optCanonicalDecimal(Map<?, ?> map, String key) {
        String text = optString(map, key);
        if (text == null) {
            return null;
        }
        return CanonicalDecimal.toDoubleBounded(CanonicalDecimal.requireCanonical(text, key));
    }

    /** Capabilities the server may advertise in {@code server_hello} (intersection happens per connection). */
    public static Set<dev.fugu.contracts.blocks.BlockCapability> serverCapabilities(boolean advertiseChunkSplit) {
        EnumSet<dev.fugu.contracts.blocks.BlockCapability> caps = EnumSet.of(
                dev.fugu.contracts.blocks.BlockCapability.V1_BASE,
                dev.fugu.contracts.blocks.BlockCapability.V1_STUDIO_V2,
                dev.fugu.contracts.blocks.BlockCapability.V1_TOKEN_GRANT);
        if (advertiseChunkSplit) {
            caps.add(dev.fugu.contracts.blocks.BlockCapability.V1_CHUNK_SPLIT);
        }
        return Set.copyOf(caps);
    }
}
