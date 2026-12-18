package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.blocks.PlacedBlockSnapshot;
import dev.fugu.blocks.anchor.DelegatingExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.compat.OptionalPluginPresence;
import dev.fugu.blocks.compat.VaultEconomyGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.verify.UpstreamDrainAttestationVerifier;
import dev.fugu.blocks.vm.BlockScriptPolicyValidator;
import dev.fugu.blocks.vm.VmPulsePort;
import dev.fugu.blocks.vm.VmWorldPort;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.blocks.world.WorldProtectionListenerSupport;
import dev.fugu.contracts.codec.Sha256;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Stage-2 patrol wiring (P1-1/P1-7/P2-6/P2-7/P2-12): WAL-backed anchor
 * publisher genesis + checkpoint/WAL publication, independent WAL proof
 * semantics, expected-identity StartupClassifier factory, bound-copy
 * Step-4 area inspections, expired-draft candidates, HMAC secret loading,
 * and runtime writer-promotion enforcement.
 */
class Stage2AnchorWiringTest {
    @TempDir
    Path tempDir;

    private static ExternalEvidenceReader allReadableReader() {
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (var area : IndependentEvidenceArea.values()) {
            probes.put(area, request -> new ExternalEvidenceReader.AreaEvidence(
                    area, true, "READABLE", request.expectedTargetObservedGen(),
                    "a".repeat(64), Set.of()));
        }
        return new DelegatingExternalEvidenceReader(probes);
    }

    private DbStudioActionPort.WalAnchorPublisher publisher(
            ExternalWalStore wal, RuntimeExecutionGate gate, BlocksDatabase db, java.util.function.LongSupplier clock) {
        return new DbStudioActionPort.WalAnchorPublisher(
                wal, gate, () -> db, allReadableReader(), "dep1", 1L, clock);
    }

    private void publishBoundary(
            DbStudioActionPort.WalAnchorPublisher publisher, BlocksDatabase db,
            String boundaryId, long step, String phase, String outcome) throws Exception {
        var permit = publisher.grantPublishPermit(boundaryId, phase, "ORDER_PAYMENT");
        assertNotNull(permit);
        var cp = db.inImmediateTransaction(conn -> {
            var next = publisher.nextCheckpoint(conn, boundaryId, step, phase, outcome,
                    "ORDER_PAYMENT", boundaryId);
            DbStudioActionPort.insertCheckpoint(conn, next);
            return next;
        });
        assertEquals(cp.anchorSeq(), publisher.publishCheckpoint(cp, permit));
    }

    @Test
    void walPublisherGenesisPublishesInitThenBoundaries() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            var wal = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var publisher = publisher(wal, gate, db, () -> 1_700_000_000_000L);
            publisher.ensureInitialized();
            Connection c = db.connection();
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints WHERE boundary_phase = 'INIT_EMPTY'"));
            assertEquals(1, wal.readWalEntriesStrict().size());
            assertTrue(wal.verifyExternalSelfConsistency().ok(), wal.verifyExternalSelfConsistency().problems().toString());

            publishBoundary(publisher, db, "pay:o1:1:sink1", 1L, "PRE_BOUNDARY", null);
            assertFalse(publisher.isExternallyCommitted("pay:o1:1:sink1"),
                    "PRE_BOUNDARY alone is not an external commit proof");
            publishBoundary(publisher, db, "pay:o1:1:sink1", 2L, "COMMITTED_BOUNDARY", "COMMITTED");
            assertTrue(publisher.isExternallyCommitted("pay:o1:1:sink1"));
            assertFalse(publisher.isExternallyCommitted("pay:never-published"));
            assertEquals(3, wal.readWalEntriesStrict().size());
            assertEquals(3L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM integrity_checkpoints"));
            assertTrue(wal.verifyExternalSelfConsistency().ok(),
                    wal.verifyExternalSelfConsistency().problems().toString());
        }
    }

    @Test
    void walPublisherFailsClosedWhenGateClosed() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            var wal = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var publisher = publisher(wal, gate, db, () -> 1_700_000_000_000L);
            publisher.ensureInitialized();
            gate.beginDrain();
            assertEquals(null, publisher.grantPublishPermit("b1", "LOCAL_COMMIT", "DRAFT_LIFECYCLE"),
                    "DRAINING grants no publish permit");
            gate.triggerHalt("test-halt");
            assertEquals(null, publisher.grantPublishPermit("b1", "LOCAL_COMMIT", "DRAFT_LIFECYCLE"));
        }
    }

    // ------------------------------------------ Stage 2 Round 2 N-9 (lane join)

    /**
     * Real-evidence-reader equivalent (N-9): each of the four independent
     * areas reports its own unrelated observed generation, ignoring the
     * request's expected generation — exactly what
     * {@code FuguBlocksPlugin.realEvidenceReader} probes do. Optionally
     * drifts one area immediately after the next capture returns, i.e.
     * between {@code WalAnchorPublisher}'s pre-capture and the publish
     * gate's re-capture.
     */
    private static final class MutableDistinctEvidence implements ExternalEvidenceReader {
        private final EnumMap<IndependentEvidenceArea, Long> gens =
                new EnumMap<>(IndependentEvidenceArea.class);
        private final DelegatingExternalEvidenceReader delegate;
        private final java.util.concurrent.atomic.AtomicBoolean driftArmed =
                new java.util.concurrent.atomic.AtomicBoolean();
        private final java.util.concurrent.atomic.AtomicInteger armedCaptures =
                new java.util.concurrent.atomic.AtomicInteger();

        MutableDistinctEvidence() {
            gens.put(IndependentEvidenceArea.CORE, 11L);
            gens.put(IndependentEvidenceArea.GATEWAY, 22L);
            gens.put(IndependentEvidenceArea.WORLD, 33L);
            gens.put(IndependentEvidenceArea.PLAYERS, 44L);
            String[] digestChars = {"a", "b", "c", "d"};
            Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                    new EnumMap<>(IndependentEvidenceArea.class);
            int index = 0;
            for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
                String digest = digestChars[index++].repeat(64);
                probes.put(area, request -> new ExternalEvidenceReader.AreaEvidence(
                        area, true, "READABLE", gens.get(area), digest, Set.of()));
            }
            this.delegate = new DelegatingExternalEvidenceReader(probes);
        }

        void armDriftAfterNextCapture() {
            armedCaptures.set(0);
            driftArmed.set(true);
        }

        @Override
        public CapturedEvidence capture(EvidenceRequest request) {
            CapturedEvidence captured = delegate.capture(request);
            if (driftArmed.get() && armedCaptures.incrementAndGet() == 1) {
                gens.put(IndependentEvidenceArea.WORLD, gens.get(IndependentEvidenceArea.WORLD) + 1000L);
            }
            return captured;
        }
    }

    private DbStudioActionPort.WalAnchorPublisher publisher(
            ExternalWalStore wal, RuntimeExecutionGate gate, BlocksDatabase db,
            ExternalEvidenceReader evidence, java.util.function.LongSupplier clock) {
        return new DbStudioActionPort.WalAnchorPublisher(
                wal, gate, () -> db, evidence, "dep1", 1L, clock);
    }

    @Test
    void walPublisherPublishesGenesisAndCheckpointWithDistinctAreaGenerations() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            var wal = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var evidence = new MutableDistinctEvidence();
            var publisher = publisher(wal, gate, db, evidence, () -> 1_700_000_000_000L);

            // Genesis pre-captures the composite of the distinct generations.
            publisher.ensureInitialized();
            assertEquals(1, wal.readWalEntriesStrict().size());
            var probed = evidence.capture(
                    new ExternalEvidenceReader.EvidenceRequest("probe", 0L, 0L, 0L));
            assertTrue(probed.allReadable());
            assertTrue(probed.targetObservedGen() >= 0L
                            && probed.targetObservedGen() < (1L << 60),
                    "composite gen must be in [0, 2^60): " + probed.targetObservedGen());

            publishBoundary(publisher, db, "pay:o-distinct:1", 1L, "PRE_BOUNDARY", null);
            publishBoundary(publisher, db, "pay:o-distinct:1", 2L, "COMMITTED_BOUNDARY", "COMMITTED");
            assertTrue(publisher.isExternallyCommitted("pay:o-distinct:1"));
            assertEquals(3, wal.readWalEntriesStrict().size());
            assertTrue(wal.verifyExternalSelfConsistency().ok(),
                    wal.verifyExternalSelfConsistency().problems().toString());
            assertFalse(gate.isHalted());
        }
    }

    @Test
    void walPublisherHaltsWhenAreaDriftsBetweenPreCaptureAndPublish() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            var wal = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var evidence = new MutableDistinctEvidence();
            var publisher = publisher(wal, gate, db, evidence, () -> 1_700_000_000_000L);
            publisher.ensureInitialized();

            String boundaryId = "pay:o-drift:1";
            var permit = publisher.grantPublishPermit(boundaryId, "PRE_BOUNDARY", "ORDER_PAYMENT");
            assertNotNull(permit);
            var cp = db.inImmediateTransaction(conn -> {
                var next = publisher.nextCheckpoint(conn, boundaryId, 1L, "PRE_BOUNDARY", null,
                        "ORDER_PAYMENT", boundaryId);
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            });

            // WORLD drifts after the pre-capture inside publishCheckpoint,
            // so the gate's re-capture composite differs from the expected
            // generation: CAS mismatch -> publisher refuses and halts.
            evidence.armDriftAfterNextCapture();
            assertThrows(IllegalStateException.class,
                    () -> publisher.publishCheckpoint(cp, permit));
            assertTrue(gate.isHalted(), "generation CAS mismatch must halt fail-closed");
            assertEquals(1, wal.readWalEntriesStrict().size(),
                    "only the genesis row; the drifted publish wrote nothing");
            assertFalse(publisher.isExternallyCommitted(boundaryId));
        }
    }

    private static Map<String, String> validConfig(Path temp) {
        Map<String, String> flat = new HashMap<>();
        flat.put("deployment-id", "dep-test");
        flat.put("control-epoch", "3");
        flat.put("config-profile-id", "cfg-1");
        flat.put("run-execution-id", "run-1");
        flat.put("upstream-drain-controller.id", "controller-1");
        flat.put("upstream-drain-controller.attestation-path", temp.resolve("att.json").toString());
        flat.put("upstream-drain-controller.hmac-secret-file", temp.resolve("hmac.secret").toString());
        flat.put("preflight-proof-path", temp.resolve("proof.json").toString());
        flat.put("external-anchor-dir", temp.resolve("anchor").toString());
        flat.put("blocks-db-path", temp.resolve("blocks.db").toString());
        flat.put("blocks-db.inspection-copy-set-id", "set-b");
        flat.put("blocks-db.inspection-copy-generation-proof", "gen-b");
        flat.put("blocks-db.inspection-copy-path", temp.resolve("blocks-copy.db").toString());
        flat.put("core-db.inspection-copy-set-id", "set-c");
        flat.put("core-db.inspection-copy-generation-proof", "gen-c");
        flat.put("core-db.inspection-copy-path", temp.resolve("core-copy.db").toString());
        flat.put("gateway-blocks-root", temp.resolve("gw-root").toString());
        flat.put("worker-base-uri", "http://127.0.0.1:8791");
        flat.put("gateway-base-uri", "http://127.0.0.1:8810");
        flat.put("isolated-verification-mode", "true");
        flat.put("texture-token-master-secret", "test-secret-123");
        flat.put("worker-secret", "worker-secret-1");
        flat.put("gateway-media-secret", "gateway-secret-1");
        return flat;
    }

    @Test
    void startupClassifierFactoryCarriesExpectedIdentity() throws Exception {
        Files.writeString(tempDir.resolve("hmac.secret"), "stage2-hmac-secret\n");
        var config = FuguBlocksConfig.load(validConfig(tempDir));
        var wal = new ExternalWalStore(tempDir.resolve("wal2"), directory -> {});
        var classifier = FuguBlocksPlugin.startupClassifier(wal, config);
        assertTrue(classifier.hasExpectedIdentity());
        assertEquals("dep-test", classifier.expectedDeploymentId());
        assertEquals(3L, classifier.expectedControlEpoch());
        // The legacy identity-less constructor remains distinguishable.
        assertFalse(new StartupClassifier(wal).hasExpectedIdentity());
    }

    @Test
    void hmacSecretLoadsFromFileAndVerifiesAttestation() throws Exception {
        Files.writeString(tempDir.resolve("hmac.secret"), "stage2-hmac-secret\n");
        var config = FuguBlocksConfig.load(validConfig(tempDir));
        assertTrue(config.hasUpstreamDrainHmacSecret());
        assertEquals("stage2-hmac-secret", new String(config.upstreamDrainHmacSecret(), StandardCharsets.UTF_8));
        byte[] secret = config.upstreamDrainHmacSecret();
        String json = UpstreamDrainAttestationVerifier.mintJson(
                "att-1", "dep-test", 3L, "cfg-1", "run-1", "controller-1",
                "DRAINED", true, true, 0L, 100L, 9_999_999L, secret);
        Path attPath = tempDir.resolve("att.json");
        Files.writeString(attPath, json);
        var expected = new UpstreamDrainAttestationVerifier.Expected(
                "dep-test", 3L, "cfg-1", "run-1", "controller-1", 200L);
        assertTrue(UpstreamDrainAttestationVerifier.verify(attPath, expected, secret).passed());
        assertFalse(UpstreamDrainAttestationVerifier.verify(
                attPath, expected, "wrong-secret".getBytes(StandardCharsets.UTF_8)).passed());
        var missing = UpstreamDrainAttestationVerifier.verify(attPath, expected, null);
        assertFalse(missing.passed());
        assertTrue(missing.problems().contains("hmac-secret-missing"));
    }

    @Test
    void step4AreaInspectionsReportAbsenceCorruptionAndMismatch() throws Exception {
        // Gateway: absent root.
        var absent = FuguBlocksPlugin.inspectGatewayArea(tempDir.resolve("no-gw"));
        assertEquals(StartupClassifier.AreaAvailability.FILE_ABSENT, absent.availability());
        assertFalse(absent.anomalies().isEmpty());

        // Gateway: sha-mismatched world file is an anomaly, area still readable.
        Path gw = tempDir.resolve("gw");
        Files.createDirectories(gw.resolve("world"));
        String fakeSha = "b".repeat(64);
        Files.write(gw.resolve("world").resolve(fakeSha + ".png"),
                new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        var corrupt = FuguBlocksPlugin.inspectGatewayArea(gw);
        assertEquals(StartupClassifier.AreaAvailability.READABLE, corrupt.availability());
        assertTrue(corrupt.anomalies().stream().anyMatch(a -> a.contains("gateway-sha-mismatch")), corrupt.anomalies().toString());

        // World: corrupt .mca size.
        Path world = tempDir.resolve("world");
        Files.createDirectories(world.resolve("region"));
        Files.write(world.resolve("region").resolve("r.0.0.mca"), new byte[] {1, 2, 3});
        var region = FuguBlocksPlugin.inspectWorldRegion(world);
        assertTrue(region.anomalies().stream().anyMatch(a -> a.contains("world-mca-corrupt")), region.anomalies().toString());

        // Players: absent dir, then invalid-name + empty dat corruption.
        assertEquals(StartupClassifier.AreaAvailability.FILE_ABSENT,
                FuguBlocksPlugin.inspectPlayerData(tempDir.resolve("nowhere"), null).availability());
        Path pworld = tempDir.resolve("pworld");
        Path pdata = pworld.resolve("playerdata");
        Files.createDirectories(pdata);
        Files.write(pdata.resolve("not-a-uuid.dat"), new byte[0]);
        var players = FuguBlocksPlugin.inspectPlayerData(pworld, null);
        assertEquals(StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE, players.availability());
        assertTrue(players.anomalies().stream().anyMatch(a -> a.contains("playerdata-name-invalid")));
    }

    @Test
    void expiredDraftCandidatesRequireAbsentGatewayDirectory() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO block_drafts(draft_id, owner_uuid, display_name, display_rev,"
                            + " processing_gen, active_request_id, resolution_edge, physics_json,"
                            + " current_sha256, current_texture_ast_json, script_json, status,"
                            + " history_json, unique_sha_count, created_epoch_sec, expires_epoch_sec,"
                            + " updated_epoch_sec) VALUES ('draft-exp', ?, 'expired', 0, 0, NULL, 16,"
                            + " '{}', ?, '{}', NULL, 'ready', '[]', 1, 100, 100, 100)",
                    BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A);
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                            + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                            + " VALUES ('draft-exp', ?, 10, 50, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                    BlocksDbTestSupport.SHA_A);
            Path gw = tempDir.resolve("gw2");
            Files.createDirectories(gw);
            var eligible = FuguBlocksPlugin.expiredDraftCandidates(c, gw, 1_000L);
            assertEquals(1, eligible.size());
            assertTrue(eligible.get(0).isEligible(), eligible.get(0).toString());

            Files.createDirectories(gw.resolve("draft").resolve("draft-exp"));
            var present = FuguBlocksPlugin.expiredDraftCandidates(c, gw, 1_000L);
            assertFalse(present.get(0).isEligible(),
                    "existing gateway draft directory blocks sweep eligibility");
            assertFalse(present.get(0).directoryAbsentProved());
        }
    }

    @Test
    void changedWorldRemovesPendingChunksAndTimingIsValid() {
        // P2-3: old-world pending entries drop so they can never re-subscribe.
        Map<String, Set<dev.fugu.blocks.sync.ChunkKey>> pending = new HashMap<>();
        pending.put("uuid-1", new java.util.HashSet<>(Set.of(
                new dev.fugu.blocks.sync.ChunkKey("minecraft:overworld", 0, 0),
                new dev.fugu.blocks.sync.ChunkKey("minecraft:overworld", 1, 0))));
        pending.put("uuid-2", new java.util.HashSet<>(Set.of(
                new dev.fugu.blocks.sync.ChunkKey("minecraft:overworld", 2, 0))));
        PaperBlockEventAdapter.removePendingChunks(pending, "uuid-1");
        assertFalse(pending.containsKey("uuid-1"));
        assertTrue(pending.containsKey("uuid-2"));

        var timing = PaperBlockEventAdapter.eventTiming(10L, 3L);
        assertTrue(timing.isValid());
        assertEquals(12L, timing.order().serverTick());
        assertEquals(3L, timing.order().durableSeq());
    }

    @Test
    void confirmedInventoryLoadsFromSnapshot() {
        var placed = new PlacedBlockSnapshot(
                BlocksDbTestSupport.WORLD1, "minecraft:overworld", 0, 0, 3L,
                1, 64, 2, "def1", 1L, "minecraft:stone", 0);
        var snapshot = ImmutableCustomBlockService.Snapshot.proved(7L, Map.of(),
                Map.of(ImmutableCustomBlockService.PlacedKey.of(placed),
                        new ImmutableCustomBlockService.PlacedEntry(placed, "pl-1", 1L, "ACTIVE")));
        var inventory = FuguBlocksPlugin.loadConfirmedInventory(snapshot);
        assertEquals(7L, inventory.lastVerifiedAnchorSeq());
        assertEquals(1, inventory.size());
        assertTrue(inventory.containsCell(
                new dev.fugu.blocks.world.WorldCell(BlocksDbTestSupport.WORLD1, 1, 64, 2)));
    }

    // ------------------------------------------------------------ runtime promotion

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type) {
        return (T) Proxy.newProxyInstance(
                Stage2AnchorWiringTest.class.getClassLoader(), new Class<?>[] {type},
                (instance, method, args) -> {
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return false;
                    }
                    if (ret == Optional.class) {
                        return Optional.empty();
                    }
                    if (method.getName().startsWith("request")) {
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
                (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 0L, true),
                (connection, context) -> {},
                eligibility,
                WorldProtectionListenerSupport.withoutSignShopProbe(),
                new ImmutableCustomBlockService(),
                new ChunkSyncManager(),
                gate);
    }

    private static Map<String, OptionalPluginPresence> absentPresence() {
        Map<String, OptionalPluginPresence> presence = new HashMap<>();
        for (String name : dev.fugu.blocks.compat.CoexistenceGate.DENIED_COPRESENCE_PLUGINS) {
            presence.put(name, OptionalPluginPresence.NOT_INSTALLED);
        }
        return presence;
    }

    private static DbStudioActionPort.AnchorPublishPort fakeAnchor() {
        return new DbStudioActionPort.AnchorPublishPort() {
            @Override public void ensureInitialized() {}

            @Override public dev.fugu.blocks.anchor.EffectLaunchPermit grantPublishPermit(
                    String boundaryId, String phase, String domain) {
                return null;
            }

            @Override public dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint nextCheckpoint(
                    Connection connection, String boundaryId, long stepSeq, String phase,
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
        };
    }

    private static FuguBlocksRuntime.GateFacts passingFacts(BooleanSupplier promotion) {
        return new FuguBlocksRuntime.GateFacts(
                () -> true,
                () -> VaultEconomyGate.Observation.VAULT_READY,
                FuguBlocksRuntime.DependencyVerdict::ok,
                Stage2AnchorWiringTest::absentPresence,
                StartupClassificationReport::normalStart,
                () -> true,
                () -> new UpstreamDrainAttestationVerifier.VerificationResult(true, List.of(), null),
                promotion);
    }

    @Test
    void runtimeHaltsWithoutAnchorWiredEvenWhenChainPasses() {
        var gate = new RuntimeExecutionGate();
        var runtime = new FuguBlocksRuntime(passingFacts(() -> true), fakePorts(gate));
        var result = runtime.start();
        assertTrue(result.passed());
        assertEquals(FuguBlocksRuntime.State.HALTED, runtime.state());
        assertTrue(runtime.haltReason().contains("anchor-publish-gate-not-wired"), runtime.haltReason());
        assertEquals(GateState.HALTED, runtime.gateState());
    }

    // ------------------------------------------ Stage 2 Round 2 N-4/N-9

    private static PlacedBlockSnapshot placedAt(int x, int y, int z, long chunkGen) {
        return new PlacedBlockSnapshot(BlocksDbTestSupport.WORLD1, "minecraft:overworld",
                Math.floorDiv(x, 16), Math.floorDiv(z, 16), chunkGen, x, y, z, "def1", 1L,
                "minecraft:stone", 0);
    }

    private static void publishPlaced(ImmutableCustomBlockService service, long anchorSeq,
            PlacedBlockSnapshot... placed) {
        Map<ImmutableCustomBlockService.PlacedKey, ImmutableCustomBlockService.PlacedEntry> entries =
                new java.util.LinkedHashMap<>();
        for (PlacedBlockSnapshot p : placed) {
            entries.put(ImmutableCustomBlockService.PlacedKey.of(p),
                    new ImmutableCustomBlockService.PlacedEntry(p, "pl-" + p.x() + "-" + p.y() + "-" + p.z(),
                            1L, "ACTIVE"));
        }
        service.publish(ImmutableCustomBlockService.Snapshot.proved(anchorSeq, Map.of(), entries));
    }

    @Test
    void syncSharedChunksAfterCommitAppliesContentGenAdvanceAndRemoval() {
        var manager = new ChunkSyncManager();
        var service = new ImmutableCustomBlockService();
        var known = new java.util.HashSet<dev.fugu.blocks.sync.ChunkKey>();
        var key = new dev.fugu.blocks.sync.ChunkKey("minecraft:overworld", 0, 0);
        var a = placedAt(1, 64, 1, 5L);
        var b = placedAt(2, 64, 2, 5L);

        // 1) first sight: plain registration.
        publishPlaced(service, 1L, a);
        FuguBlocksPlugin.syncSharedChunksAfterCommit(manager, service, known, 1_000L);
        var shared = manager.requireSharedChunk(key);
        assertEquals(5L, shared.chunkGen());
        assertEquals(0L, shared.contentVersion());
        assertEquals(List.of(a), shared.blocks());
        assertTrue(known.contains(key));

        // 2) content change at the same generation: server change (this is
        //    the case that used to throw IllegalArgumentException via
        //    re-registration and keep serving the stale image).
        publishPlaced(service, 2L, a, b);
        FuguBlocksPlugin.syncSharedChunksAfterCommit(manager, service, known, 2_000L);
        shared = manager.requireSharedChunk(key);
        assertEquals(5L, shared.chunkGen());
        assertEquals(1L, shared.contentVersion());
        assertEquals(2, shared.blocks().size());

        // 3) identical snapshot: no version bump.
        publishPlaced(service, 3L, a, b);
        FuguBlocksPlugin.syncSharedChunksAfterCommit(manager, service, known, 3_000L);
        assertEquals(1L, manager.requireSharedChunk(key).contentVersion());

        // 4) anchor-proved generation advance: gen propagation path.
        var a6 = placedAt(1, 64, 1, 6L);
        publishPlaced(service, 4L, a6);
        FuguBlocksPlugin.syncSharedChunksAfterCommit(manager, service, known, 4_000L);
        shared = manager.requireSharedChunk(key);
        assertEquals(6L, shared.chunkGen());
        assertEquals(2L, shared.contentVersion());
        assertEquals(List.of(a6), shared.blocks());

        // 5) every custom block removed: empty change is issued so
        //    subscribers observe the removal, and tracking stops.
        publishPlaced(service, 5L);
        FuguBlocksPlugin.syncSharedChunksAfterCommit(manager, service, known, 5_000L);
        shared = manager.requireSharedChunk(key);
        assertEquals(6L, shared.chunkGen());
        assertEquals(3L, shared.contentVersion());
        assertTrue(shared.blocks().isEmpty());
        assertFalse(known.contains(key));
    }

    @Test
    void liteWorldAndPlayerDigestsAreContentBasedWithRealObservedGen() throws Exception {
        // WORLD: same path, same size, different bytes -> different digest/gen.
        Path world = tempDir.resolve("world-a");
        Files.createDirectories(world.resolve("region"));
        Path mca = world.resolve("region").resolve("r.0.0.mca");
        Files.write(mca, new byte[8192]);
        var lite1 = FuguBlocksPlugin.inspectWorldRegionLite(world);
        assertEquals(StartupClassifier.AreaAvailability.READABLE, lite1.availability());
        byte[] changed = new byte[8192];
        java.util.Arrays.fill(changed, (byte) 7);
        Files.write(mca, changed);
        var lite2 = FuguBlocksPlugin.inspectWorldRegionLite(world);
        assertNotEquals(lite1.digestSha256(), lite2.digestSha256(),
                "world digest must depend on .mca content, not the path");
        assertNotEquals(lite1.observedGen(), lite2.observedGen());
        Files.write(mca, new byte[8192]);
        assertEquals(lite1.digestSha256(), FuguBlocksPlugin.inspectWorldRegionLite(world).digestSha256(),
                "identical content at the same path yields the identical digest");

        // Path independence: identical content in another world folder hashes alike.
        Path worldB = tempDir.resolve("world-b");
        Files.createDirectories(worldB.resolve("region"));
        Files.write(worldB.resolve("region").resolve("r.0.0.mca"), new byte[8192]);
        assertEquals(lite1.digestSha256(), FuguBlocksPlugin.inspectWorldRegionLite(worldB).digestSha256());

        // N-9: toAreaEvidence returns the real observed generation, never the expectation.
        var request = new ExternalEvidenceReader.EvidenceRequest("target-1", 0L, 0L, 424_242L);
        var evidence = FuguBlocksPlugin.toAreaEvidence(IndependentEvidenceArea.WORLD, lite2, request);
        assertEquals(lite2.observedGen(), evidence.targetObservedGen());
        assertNotEquals(424_242L, evidence.targetObservedGen());

        // PLAYERS: same-size .dat content change moves digest/gen.
        Path pworld = tempDir.resolve("pworld");
        Files.createDirectories(pworld.resolve("playerdata"));
        Files.write(pworld.resolve("playerdata").resolve(BlocksDbTestSupport.UUID1 + ".dat"),
                "player-one".getBytes(StandardCharsets.UTF_8));
        var players1 = FuguBlocksPlugin.inspectPlayerDataLite(pworld);
        Files.write(pworld.resolve("playerdata").resolve(BlocksDbTestSupport.UUID1 + ".dat"),
                "player-two".getBytes(StandardCharsets.UTF_8));
        var players2 = FuguBlocksPlugin.inspectPlayerDataLite(pworld);
        assertEquals(StartupClassifier.AreaAvailability.READABLE, players1.availability());
        assertNotEquals(players1.digestSha256(), players2.digestSha256());
        assertNotEquals(players1.observedGen(), players2.observedGen());
        var pEvidence = FuguBlocksPlugin.toAreaEvidence(
                IndependentEvidenceArea.PLAYERS, players2, request);
        assertEquals(players2.observedGen(), pEvidence.targetObservedGen());
    }

    @Test
    void liteWorldRegionAbsentUnderExistingFolderIsReadableEmpty() throws Exception {
        // Fresh Paper world: the world (dimension) folder exists but Paper
        // has not saved spawn chunks yet, so no region directory exists.
        // Zero .mca files is a readable empty area, not FILE_ABSENT.
        Path freshWorld = tempDir.resolve("world-fresh-no-region");
        Files.createDirectories(freshWorld);
        var absentRegion = FuguBlocksPlugin.inspectWorldRegionLite(freshWorld);
        assertEquals(StartupClassifier.AreaAvailability.READABLE, absentRegion.availability());
        assertTrue(absentRegion.anomalies().isEmpty(), absentRegion.anomalies().toString());
        assertEquals(Sha256.hexOfUtf8("world-region|"), absentRegion.digestSha256());
        assertEquals(FuguBlocksPlugin.observedGenFromDigest(absentRegion.digestSha256()),
                absentRegion.observedGen());

        // Identical to an existing empty region directory (content/path
        // independent): same empty digest and same observed generation.
        Path emptyWorld = tempDir.resolve("world-empty-region");
        Files.createDirectories(emptyWorld.resolve("region"));
        var emptyRegion = FuguBlocksPlugin.inspectWorldRegionLite(emptyWorld);
        assertEquals(StartupClassifier.AreaAvailability.READABLE, emptyRegion.availability());
        assertTrue(emptyRegion.anomalies().isEmpty(), emptyRegion.anomalies().toString());
        assertEquals(emptyRegion.digestSha256(), absentRegion.digestSha256(),
                "absent region in a fresh world must digest like an empty region directory");
        assertEquals(emptyRegion.observedGen(), absentRegion.observedGen());

        // A missing/null world folder is still FILE_ABSENT, and a region
        // path that exists as a file is UNREADABLE_UNKNOWN (not empty).
        assertEquals(StartupClassifier.AreaAvailability.FILE_ABSENT,
                FuguBlocksPlugin.inspectWorldRegionLite(null).availability());
        assertEquals(StartupClassifier.AreaAvailability.FILE_ABSENT,
                FuguBlocksPlugin.inspectWorldRegionLite(tempDir.resolve("world-missing")).availability());
        Path fileWorld = tempDir.resolve("world-region-file");
        Files.createDirectories(fileWorld);
        Files.write(fileWorld.resolve("region"), new byte[] {1});
        var fileRegion = FuguBlocksPlugin.inspectWorldRegionLite(fileWorld);
        assertEquals(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN, fileRegion.availability());
        assertFalse(fileRegion.anomalies().isEmpty());
    }

    /**
     * P2-6 (Round 3): the N-9 content digest must be a full streaming
     * SHA-256. A 200 KiB {@code .mca} with a single byte flipped at
     * offset 80 KiB (past the old 64 KiB head window and before the old
     * 64 KiB tail window — the old head+tail hash's blind spot) must
     * change both the area digest and the real observed generation.
     */
    @Test
    void streamingHashDetectsSingleByteChangeInMiddleOf200KiBFile() throws Exception {
        int size = 200 * 1024;
        byte[] original = new byte[size];
        for (int i = 0; i < size; i++) {
            original[i] = (byte) (i % 251);
        }
        Path world = tempDir.resolve("world-mid");
        Files.createDirectories(world.resolve("region"));
        Path mca = world.resolve("region").resolve("r.0.0.mca");
        Files.write(mca, original);

        var lite1 = FuguBlocksPlugin.inspectWorldRegionLite(world);
        assertEquals(StartupClassifier.AreaAvailability.READABLE, lite1.availability());
        assertEquals(Sha256.hex(Sha256.digest(original)),
                FuguBlocksPlugin.streamingContentSha256(mca),
                "the streaming hash must equal a plain full-content SHA-256");
        assertEquals(FuguBlocksPlugin.streamingContentSha256(mca),
                FuguBlocksPlugin.boundedContentSha256(mca, size),
                "the legacy boundedContentSha256 delegate must also hash every byte");

        byte[] changed = original.clone();
        int offset = 80 * 1024;
        changed[offset] ^= (byte) 0xFF;
        Files.write(mca, changed);
        var lite2 = FuguBlocksPlugin.inspectWorldRegionLite(world);
        assertNotEquals(lite1.digestSha256(), lite2.digestSha256(),
                "P2-6: a 1-byte change at 80 KiB in a 200 KiB file must move the digest");
        assertNotEquals(lite1.observedGen(), lite2.observedGen(),
                "P2-6: the real observed generation must follow the changed content");
        assertEquals(Sha256.hex(Sha256.digest(changed)),
                FuguBlocksPlugin.streamingContentSha256(mca));

        Files.write(mca, original);
        var lite3 = FuguBlocksPlugin.inspectWorldRegionLite(world);
        assertEquals(lite1.digestSha256(), lite3.digestSha256(),
                "restoring the original bytes restores the original digest");
        assertEquals(lite1.observedGen(), lite3.observedGen());
    }

    @Test
    void runtimeHaltsWhenLiveSourcePromotionUnproved() {
        var gate = new RuntimeExecutionGate();
        var runtime = new FuguBlocksRuntime(passingFacts(() -> false), fakePorts(gate));
        runtime.setAnchorPublishPort(fakeAnchor());
        var result = runtime.start();
        assertTrue(result.passed());
        assertEquals(FuguBlocksRuntime.State.HALTED, runtime.state());
        assertTrue(runtime.haltReason().contains("writer-promotion-unproved"), runtime.haltReason());
    }
}
