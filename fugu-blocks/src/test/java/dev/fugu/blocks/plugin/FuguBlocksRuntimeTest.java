package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.compat.OptionalPluginPresence;
import dev.fugu.blocks.compat.VaultEconomyGate;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.verify.StartupGateChain;
import dev.fugu.blocks.verify.UpstreamDrainAttestationVerifier;
import dev.fugu.blocks.vm.BlockScriptPolicyValidator;
import dev.fugu.blocks.vm.VmPulsePort;
import dev.fugu.blocks.vm.VmWorldPort;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.blocks.world.WorldProtectionListenerSupport;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * FuguBlocksRuntime + FuguBlocksConfig (design 1.2 ranks 1..7, 6.2): full
 * pass, single-gate fail-closed stops with zero writes, coexistence deny,
 * Vault rank-2 separation, read-only classification halt (no implicit
 * repair), map-SPI non-registration, shutdown drain, and strict config loading.
 */
class FuguBlocksRuntimeTest {

    private static final class Counters {
        final AtomicInteger rank1 = new AtomicInteger();
        final AtomicInteger vault = new AtomicInteger();
        final AtomicInteger rank3 = new AtomicInteger();
        final AtomicInteger presence = new AtomicInteger();
        final AtomicInteger classification = new AtomicInteger();
        final AtomicInteger preflight = new AtomicInteger();
        final AtomicInteger upstream = new AtomicInteger();
    }

    private static Map<String, OptionalPluginPresence> absentPresence() {
        Map<String, OptionalPluginPresence> presence = new HashMap<>();
        for (String name : dev.fugu.blocks.compat.CoexistenceGate.DENIED_COPRESENCE_PLUGINS) {
            presence.put(name, OptionalPluginPresence.NOT_INSTALLED);
        }
        return presence;
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type) {
        return (T) Proxy.newProxyInstance(
                FuguBlocksRuntimeTest.class.getClassLoader(), new Class<?>[] {type},
                (instance, method, args) -> {
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return false;
                    }
                    if (ret == Optional.class) {
                        return Optional.empty();
                    }
                    if (method.getName().equals("requestStart")
                            || method.getName().equals("requestExtend")
                            || method.getName().equals("requestRestore")) {
                        return VmPulsePort.PulseResult.unknown("fake");
                    }
                    if (ret.isPrimitive()) {
                        return 0;
                    }
                    return null;
                });
    }

    private static FuguBlocksRuntime.Ports fakePorts(RuntimeExecutionGate gate) {
        BlockTextureTokenService.TokenEligibilityPort eligibility =
                new BlockTextureTokenService.TokenEligibilityPort() {
                    @Override
                    public Optional<BlockTextureTokenService.WorldSnapshot> worldSnapshot(
                            String playerUuid, String sha256) {
                        return Optional.empty();
                    }

                    @Override
                    public Optional<BlockTextureTokenService.DraftSnapshot> draftSnapshot(
                            String playerUuid, String draftId, String sha256) {
                        return Optional.empty();
                    }
                };
        return new FuguBlocksRuntime.Ports(
                FuguBlocksRuntime.scriptPolicyPort(new BlockScriptPolicyValidator()),
                proxy(VmWorldPort.class),
                proxy(VmPulsePort.class),
                request -> CompletableFuture.completedFuture(SinkSettlementService.SinkResult.ok("op-1")),
                (key, buyer, amount, reason, deployment, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 0L, true),
                (connection, context) -> {},
                eligibility,
                WorldProtectionListenerSupport.withoutSignShopProbe(),
                new ImmutableCustomBlockService(),
                new ChunkSyncManager(),
                gate);
    }

    private static FuguBlocksRuntime.GateFacts passingFacts(Counters counters) {
        return new FuguBlocksRuntime.GateFacts(
                () -> { counters.rank1.incrementAndGet(); return true; },
                () -> { counters.vault.incrementAndGet(); return VaultEconomyGate.Observation.VAULT_READY; },
                () -> { counters.rank3.incrementAndGet(); return FuguBlocksRuntime.DependencyVerdict.ok(); },
                () -> { counters.presence.incrementAndGet(); return absentPresence(); },
                () -> { counters.classification.incrementAndGet(); return StartupClassificationReport.normalStart(); },
                () -> { counters.preflight.incrementAndGet(); return true; },
                () -> {
                    counters.upstream.incrementAndGet();
                    return new UpstreamDrainAttestationVerifier.VerificationResult(true, List.of(), null);
                });
    }

    private static FuguBlocksRuntime runtime(FuguBlocksRuntime.GateFacts facts, RuntimeExecutionGate gate) {
        var runtime = new FuguBlocksRuntime(facts, fakePorts(gate));
        runtime.setAnchorPublishPort(new dev.fugu.blocks.net.DbStudioActionPort.AnchorPublishPort() {
            @Override public void ensureInitialized() {}

            @Override public dev.fugu.blocks.anchor.EffectLaunchPermit grantPublishPermit(
                    String boundaryId, String phase, String domain) {
                return null;
            }

            @Override public dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint nextCheckpoint(
                    java.sql.Connection connection, String boundaryId, long stepSeq, String phase,
                    String outcome, String domain, String refId) {
                return null;
            }

            @Override public long publishCheckpoint(
                    dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint checkpoint,
                    dev.fugu.blocks.anchor.EffectLaunchPermit permit) {
                return 0L;
            }

            @Override public boolean isExternallyCommitted(String boundaryId) {
                return false;
            }
        });
        return runtime;
    }

    @Test
    void startPassesAllRanksOneToSeven() {
        var counters = new Counters();
        var gate = new RuntimeExecutionGate();
        var runtime = runtime(passingFacts(counters), gate);
        var result = runtime.start();
        assertTrue(result.passed());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7), result.passedRanks());
        assertEquals(FuguBlocksRuntime.State.RUNNING, runtime.state());
        assertEquals(GateState.OPEN, runtime.gateState());
        assertFalse(runtime.isMapQuerySpiRegistered(), "map SPI must stay unregistered in Wave 2");
        assertFalse(ImmutableCustomBlockService.MAP_QUERY_SPI_REGISTERED);
        assertEquals(1, counters.classification.get());
        assertEquals(1, counters.upstream.get());
    }

    @Test
    void singleGateFailureStopsChainImmediatelyWithZeroWrites() {
        var counters = new Counters();
        var base = passingFacts(counters);
        var facts = new FuguBlocksRuntime.GateFacts(
                base.rank1Active(), base.vaultObservation(),
                () -> {
                    counters.rank3.incrementAndGet();
                    return FuguBlocksRuntime.DependencyVerdict.fail(List.of("missing-class:org.sqlite.JDBC"));
                },
                base.copresencePresence(), base.classification(), base.preflightProved(), base.upstreamDrain());
        var gate = new RuntimeExecutionGate();
        var runtime = runtime(facts, gate);
        var result = runtime.start();
        assertFalse(result.passed());
        assertEquals(List.of(1, 2), result.passedRanks(), "only genuinely passed ranks are logged");
        assertEquals(StartupGateChain.CODE_RANK3, result.firstFailure().gateCode());
        assertEquals(FuguBlocksRuntime.State.HALTED, runtime.state());
        assertEquals(GateState.HALTED, runtime.gateState());
        assertTrue(runtime.haltReason().contains(StartupGateChain.CODE_RANK3));
        assertEquals(0, counters.classification.get(), "later gates must never be evaluated");
        assertEquals(0, counters.preflight.get());
        assertEquals(0, counters.upstream.get());
        assertTrue(runtime.statusLines().stream()
                .anyMatch(line -> line.contains("firstFailure") && line.contains("GATE_INNER_DEPENDENCY_INVALID")));
    }

    @Test
    void coexistenceAnyEnabledDeniedAtRank4() {
        var counters = new Counters();
        var base = passingFacts(counters);
        var presence = absentPresence();
        presence.put("FuguSignShop", OptionalPluginPresence.INSTALLED_ENABLED);
        var facts = new FuguBlocksRuntime.GateFacts(
                base.rank1Active(), base.vaultObservation(), base.rank3Dependencies(),
                () -> presence, base.classification(), base.preflightProved(), base.upstreamDrain());
        var result = runtime(facts, new RuntimeExecutionGate()).start();
        assertFalse(result.passed());
        assertEquals(List.of(1, 2, 3), result.passedRanks());
        assertEquals(StartupGateChain.CODE_RANK4, result.firstFailure().gateCode());
        assertEquals(0, counters.classification.get());
    }

    @Test
    void copresenceInvalidFailureCarriesRank4CanonicalCode() {
        var counters = new Counters();
        var base = passingFacts(counters);
        var presence = absentPresence();
        presence.put("FuguCombat", OptionalPluginPresence.INSTALLED_INVALID);
        var facts = new FuguBlocksRuntime.GateFacts(
                base.rank1Active(), base.vaultObservation(), base.rank3Dependencies(),
                () -> presence, base.classification(), base.preflightProved(), base.upstreamDrain());
        var result = runtime(facts, new RuntimeExecutionGate()).start();
        assertFalse(result.passed());
        assertEquals(4, result.firstFailure().rank());
        assertEquals(StartupGateChain.CODE_RANK4, result.firstFailure().gateCode(),
                "rank-4 failures always carry the rank-4 canonical code");
        assertTrue(result.firstFailure().reasons().stream()
                        .anyMatch(r -> r.contains("DEPENDENCY_INVALID")),
                "the underlying decision stays visible in reasons: " + result.firstFailure().reasons());
    }

    @Test
    void vaultMissingAndDependencyHaltStaySeparated() {
        var counters = new Counters();
        var base = passingFacts(counters);
        var missing = new FuguBlocksRuntime.GateFacts(
                base.rank1Active(),
                () -> VaultEconomyGate.Observation.GATE_INNER_VAULT_MISSING,
                base.rank3Dependencies(), base.copresencePresence(), base.classification(),
                base.preflightProved(), base.upstreamDrain());
        var missingResult = runtime(missing, new RuntimeExecutionGate()).start();
        assertEquals(StartupGateChain.CODE_RANK2, missingResult.firstFailure().gateCode());
        assertEquals(List.of(1), missingResult.passedRanks());

        var halt = new FuguBlocksRuntime.GateFacts(
                base.rank1Active(),
                () -> VaultEconomyGate.Observation.OBSERVED_DEPENDENCY_LOAD_HALT,
                base.rank3Dependencies(), base.copresencePresence(), base.classification(),
                base.preflightProved(), base.upstreamDrain());
        var haltResult = runtime(halt, new RuntimeExecutionGate()).start();
        assertEquals("OBSERVED_DEPENDENCY_LOAD_HALT", haltResult.firstFailure().gateCode(),
                "dependency-load halt is never counted as the rank-2 outcome");
    }

    @Test
    void classificationAnomalyHaltsReadonlyWithoutRetryOrRepair() {
        var counters = new Counters();
        var base = passingFacts(counters);
        var residual = StartupClassificationReport.halt(
                HaltCode.RESIDUAL_UNFINISHED,
                List.of(HaltCode.RESIDUAL_UNFINISHED.haltCode()), List.of());
        var facts = new FuguBlocksRuntime.GateFacts(
                base.rank1Active(), base.vaultObservation(), base.rank3Dependencies(),
                base.copresencePresence(),
                () -> { counters.classification.incrementAndGet(); return residual; },
                base.preflightProved(), base.upstreamDrain());
        var runtime = runtime(facts, new RuntimeExecutionGate());
        var result = runtime.start();
        assertFalse(result.passed());
        assertEquals(StartupGateChain.CODE_RANK5_RESIDUAL, result.firstFailure().gateCode());
        assertEquals(1, counters.classification.get(), "no implicit re-classification/repair attempts");
        assertEquals(0, counters.preflight.get());
        assertEquals(0, counters.upstream.get());
        assertEquals(HaltCode.RESIDUAL_UNFINISHED, runtime.lastClassification().primaryHaltCode());
        assertTrue(runtime.statusLines().stream()
                .anyMatch(line -> line.contains("primaryHaltCode=HALT-RESIDUAL-UNFINISHED")));
        assertTrue(runtime.statusLines().stream()
                .anyMatch(line -> line.contains("HALT_AND_INSPECT_READONLY")));
    }

    @Test
    void shutdownDrainsThroughExecutionGate() {
        var runtime = runtime(passingFacts(new Counters()), new RuntimeExecutionGate());
        assertTrue(runtime.start().passed());
        assertEquals(GateState.DRAINING, runtime.shutdown());
        assertEquals(GateState.DRAINING, runtime.gateState());
        assertEquals(FuguBlocksRuntime.State.STOPPED, runtime.state());
        assertFalse(runtime.isRunning());
        // Idempotent: a second shutdown keeps the drained state and never throws.
        assertEquals(GateState.DRAINING, runtime.shutdown());
    }

    @Test
    void scriptPolicyAdapterWiresValidatorFailClosed() {
        var port = FuguBlocksRuntime.scriptPolicyPort(new BlockScriptPolicyValidator());
        String valid = "{\"scriptVersion\":1,\"nodes\":[{"
                + "\"trigger\":\"ON_PLACE\",\"condition\":\"ALWAYS\",\"action\":\"MESSAGE\","
                + "\"message\":\"hi\",\"chainDepth\":0}]}";
        assertTrue(port.isValid(valid));
        String invalidCombo = "{\"scriptVersion\":1,\"nodes\":[{"
                + "\"trigger\":\"ON_BREAK\",\"condition\":\"ALWAYS\",\"action\":\"PULSE_REDSTONE\","
                + "\"durationTicks\":20,\"chainDepth\":0}]}";
        assertFalse(port.isValid(invalidCombo), "7x6x9 matrix violation must be invalid");
        assertFalse(port.isValid("not json at all"));
        assertTrue(port.isValid("{\"scriptVersion\":1,\"nodes\":[]}"), "empty script normalizes valid");
        assertTrue(port.isValid(null));
    }

    // ------------------------------------------------------------------ config

    private static Map<String, String> validConfig() {
        Map<String, String> flat = new HashMap<>();
        flat.put("deployment-id", "dep-test");
        flat.put("control-epoch", "3");
        flat.put("config-profile-id", "cfg-1");
        flat.put("run-execution-id", "run-1");
        flat.put("upstream-drain-controller.id", "controller-1");
        flat.put("upstream-drain-controller.attestation-path", "C:/tmp/att.json");
        flat.put("preflight-proof-path", "C:/tmp/proof.json");
        flat.put("external-anchor-dir", "C:/tmp/anchor");
        flat.put("blocks-db-path", "C:/tmp/blocks.db");
        flat.put("blocks-db.inspection-copy-set-id", "set-b");
        flat.put("blocks-db.inspection-copy-generation-proof", "gen-b");
        flat.put("blocks-db.inspection-copy-path", "C:/tmp/blocks-copy.db");
        flat.put("core-db.inspection-copy-set-id", "set-c");
        flat.put("core-db.inspection-copy-generation-proof", "gen-c");
        flat.put("core-db.inspection-copy-path", "C:/tmp/core-copy.db");
        flat.put("gateway-blocks-root", "C:/tmp/gw-root");
        flat.put("worker-base-uri", "http://127.0.0.1:8791");
        flat.put("gateway-base-uri", "http://127.0.0.1:8810");
        flat.put("isolated-verification-mode", "true");
        flat.put("texture-token-master-secret", "test-secret-123");
        flat.put("worker-secret", "worker-secret-1");
        flat.put("gateway-media-secret", "gateway-secret-1");
        return flat;
    }

    @Test
    void configLoadsStrictLoopbackBinding() {
        var config = FuguBlocksConfig.load(validConfig());
        assertEquals("dep-test", config.deploymentId());
        assertEquals(3L, config.controlEpoch());
        assertFalse(config.advertiseChunkSplit(), "chunk-split advertising defaults off (fail-closed)");
        assertEquals(List.of("fugu_raid", "fugu_hunt_arena"), config.protectedWorlds());
        assertEquals("set-c", config.coreInspectionCopySet().inspectionCopySetId());
    }

    @Test
    void configRejectsMissingNonLoopbackAndNonIsolated() {
        var missing = validConfig();
        missing.remove("upstream-drain-controller.attestation-path");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(missing));

        var external = validConfig();
        external.put("worker-base-uri", "http://example.com:8791");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(external));

        var hostname = validConfig();
        hostname.put("gateway-base-uri", "http://localhost:8810");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(hostname));

        var notIsolated = validConfig();
        notIsolated.put("isolated-verification-mode", "false");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(notIsolated));

        var unknown = validConfig();
        unknown.put("some-typo-key", "x");
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(unknown));

        var sameUri = validConfig();
        sameUri.put("gateway-base-uri", sameUri.get("worker-base-uri"));
        assertThrows(IllegalArgumentException.class, () -> FuguBlocksConfig.load(sameUri));
    }
}
