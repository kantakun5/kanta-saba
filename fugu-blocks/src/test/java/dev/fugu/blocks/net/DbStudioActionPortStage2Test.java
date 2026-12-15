package dev.fugu.blocks.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.DelegatingExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.client.GatewayTextureClient;
import dev.fugu.blocks.client.HttpTransportPort;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.blocks.order.OrderQuoteService;
import dev.fugu.blocks.order.OrderRejectedException;
import dev.fugu.blocks.order.ScriptPolicyPort;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.blocks.plugin.DbDefinitionRegistrationPort;
import dev.fugu.blocks.plugin.FuguBlocksPlugin;
import dev.fugu.blocks.plugin.FuguBlocksRuntime;
import dev.fugu.blocks.vm.BlockScriptPolicyValidator;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockOrderKind;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockRenderLayer;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockToolKind;
import dev.fugu.contracts.blocks.BlockHardnessTier;
import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockWireChannel;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.error.FuguErrorCode;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Stage-2 patrol fixes in DbStudioActionPort: anchor checkpoint+WAL on every
 * durable write (P1-1), permit-before-ensureWorldAssetUse (P2-9),
 * GatewayTextureClient.putWorld before the world-file SINK check (P1-6),
 * independent WAL proof for logical-delete ABORT retry (P1-8), and
 * HALTED/DRAINING mutation rejection (P2-8).
 */
class DbStudioActionPortStage2Test {
    @TempDir
    Path tempDir;

    private static final ScriptPolicyPort SCRIPT_POLICY =
            FuguBlocksRuntime.scriptPolicyPort(new BlockScriptPolicyValidator());
    private static final String PHYSICS_JSON =
            "{\"hostMaterialKey\":\"minecraft:stone\",\"baseCraftMaterialKey\":\"minecraft:cobblestone\"}";
    private static final Set<BlockCapability> ALL_CAPS = EnumSet.allOf(BlockCapability.class);

    private record Sent(String uuid, BlockWireChannel channel, byte[] frame) {}

    private static final class RecordingSink implements BlocksWireRouter.OutboundSink {
        final List<Sent> sent = new ArrayList<>();

        @Override
        public void send(String playerUuid, BlockWireChannel channel, byte[] frame) {
            sent.add(new Sent(playerUuid, channel, frame));
        }

        @Override
        public void chat(String playerUuid, String message) {}
    }

    private static final class FakeGatewayTransport implements HttpTransportPort {
        final Path gatewayRoot;
        int putCount;
        boolean failPut;
        /** Side-effect hook run inside a world PUT (Round 3 prepare-failure test). */
        Runnable onPutWorld;

        FakeGatewayTransport(Path gatewayRoot) {
            this.gatewayRoot = gatewayRoot;
        }

        @Override
        public CompletableFuture<Response> send(Request request) {
            String path = request.uri().getPath();
            if ("PUT".equals(request.method()) && path.contains("/world/")) {
                putCount++;
                if (failPut) {
                    return CompletableFuture.completedFuture(new Response(500, "boom"));
                }
                if (onPutWorld != null) {
                    onPutWorld.run();
                }
                String sha = path.substring(path.lastIndexOf('/') + 1);
                try {
                    Files.createDirectories(gatewayRoot.resolve("world"));
                    Files.write(gatewayRoot.resolve("world").resolve(sha + ".png"), request.body());
                } catch (IOException ex) {
                    throw new IllegalStateException(ex);
                }
                return CompletableFuture.completedFuture(new Response(200, "ok"));
            }
            return CompletableFuture.completedFuture(new Response(404, ""));
        }
    }

    private static ExternalEvidenceReader allReadableReader() {
        java.util.Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (var area : IndependentEvidenceArea.values()) {
            probes.put(area, request -> new ExternalEvidenceReader.AreaEvidence(
                    area, true, "READABLE", request.expectedTargetObservedGen(),
                    "a".repeat(64), Set.of()));
        }
        return new DelegatingExternalEvidenceReader(probes);
    }

    /** N-7 probe: records whether isExternallyCommitted ran inside a DB transaction. */
    private static final class RecordingAnchorPort implements DbStudioActionPort.AnchorPublishPort {
        final DbStudioActionPort.WalAnchorPublisher delegate;
        final java.util.function.Supplier<BlocksDatabase> dbSupplier;
        final List<Boolean> externallyCommittedInsideTx = new ArrayList<>();

        RecordingAnchorPort(DbStudioActionPort.WalAnchorPublisher delegate,
                            java.util.function.Supplier<BlocksDatabase> dbSupplier) {
            this.delegate = delegate;
            this.dbSupplier = dbSupplier;
        }

        @Override
        public void ensureInitialized() {
            delegate.ensureInitialized();
        }

        @Override
        public dev.fugu.blocks.anchor.EffectLaunchPermit grantPublishPermit(
                String boundaryId, String phase, String domain) {
            return delegate.grantPublishPermit(boundaryId, phase, domain);
        }

        @Override
        public dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint nextCheckpoint(
                Connection connection, String boundaryId, long stepSeq, String phase,
                String outcome, String domain, String refId) throws SQLException {
            return delegate.nextCheckpoint(connection, boundaryId, stepSeq, phase, outcome, domain, refId);
        }

        @Override
        public long publishCheckpoint(
                dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint checkpoint,
                dev.fugu.blocks.anchor.EffectLaunchPermit permit) {
            return delegate.publishCheckpoint(checkpoint, permit);
        }

        @Override
        public boolean isExternallyCommitted(String boundaryId) {
            boolean insideTx;
            try {
                insideTx = !dbSupplier.get().connection().getAutoCommit();
            } catch (Exception ex) {
                insideTx = false;
            }
            externallyCommittedInsideTx.add(insideTx);
            return delegate.isExternallyCommitted(boundaryId);
        }
    }

    private static final class Fixture {
        BlocksDatabase db;
        Path gatewayRoot;
        FakeGatewayTransport transport;
        ExternalWalStore walStore;
        DbStudioActionPort.WalAnchorPublisher publisher;
        RecordingAnchorPort recordingAnchor;
        RecordingSink sink = new RecordingSink();
        AtomicInteger refreshCount = new AtomicInteger();
        AtomicInteger sinkChargeCount = new AtomicInteger();
        AtomicLong clockMs = new AtomicLong(1_000_000L);
        RuntimeExecutionGate gate = new RuntimeExecutionGate();
        DbStudioActionPort port;
        DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
    }

    private static byte[] pngStripBytes() {
        ByteBuffer buf = ByteBuffer.allocate(33);
        buf.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        buf.putInt(13);
        buf.put("IHDR".getBytes(StandardCharsets.UTF_8));
        buf.putInt(96);
        buf.putInt(16);
        buf.put(new byte[] {8, 6, 0, 0, 0});
        buf.putInt(0);
        return buf.array();
    }

    private Fixture openFixture() throws Exception {
        return openFixtureWithSink(
                f -> req -> {
                    f.sinkChargeCount.incrementAndGet();
                    return CompletableFuture.completedFuture(
                            SinkSettlementService.SinkResult.ok("core-op-stage2"));
                },
                f -> (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 1L, true),
                f -> new DbDefinitionRegistrationPort(
                        new DraftLifecycleService(SCRIPT_POLICY), f.clockMs::get));
    }

    private Fixture openFixtureWithSink(
            java.util.function.Function<Fixture, SinkSettlementService.SinkGatewayPort> gatewayFactory,
            java.util.function.Function<Fixture, SinkSettlementService.CoreEvidencePort> coreFactory,
            java.util.function.Function<Fixture, SinkSettlementService.DefinitionRegistrationPort> registrationFactory)
            throws Exception {
        Fixture f = new Fixture();
        f.db = BlocksDbTestSupport.openFresh(tempDir);
        f.gatewayRoot = tempDir.resolve("gw-root");
        Files.createDirectories(f.gatewayRoot.resolve("world"));
        f.transport = new FakeGatewayTransport(f.gatewayRoot);
        var gatewayClient = new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "gw-secret", f.transport,
                Duration.ofSeconds(5),
                FuguBlocksPlugin.everPutSubmittedPort(() -> f.db),
                FuguBlocksPlugin.worldAssetStatusPort(() -> f.db),
                FuguBlocksPlugin.deletePreparedPort(() -> f.db));
        f.walStore = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
        f.publisher = new DbStudioActionPort.WalAnchorPublisher(
                f.walStore, f.gate, () -> f.db, allReadableReader(), "dep1", 1L, f.clockMs::get);
        f.recordingAnchor = new RecordingAnchorPort(f.publisher, () -> f.db);
        SinkSettlementService sinkService = new SinkSettlementService(
                f.gate, gatewayFactory.apply(f), coreFactory.apply(f), registrationFactory.apply(f));
        DbStudioActionPort.GenerationDispatchPort generation = new DbStudioActionPort.GenerationDispatchPort() {
            @Override
            public void dispatchGenerate(String u, String r, String d, long rev, String p, int edge) {}

            @Override
            public void dispatchEditRegion(String u, String r, String d, long rev, String base,
                                           String face, int x0, int y0, int x1, int y1, int edge) {}

            @Override
            public void dispatchCancel(String r) {}
        };
        f.port = new DbStudioActionPort(
                () -> f.db, f.drafts, new OrderQuoteService(SCRIPT_POLICY),
                new dev.fugu.blocks.order.BlockLogicalDeleteService(),
                new BlockScriptPolicyValidator(), new ImmutableCustomBlockService(), f.sink,
                generation, (uuid, orderId, requestId) -> {}, sinkService, f.gate,
                () -> f.gatewayRoot, () -> f.refreshCount.incrementAndGet(),
                "dep1", 1L, f.clockMs::get, f.recordingAnchor, gatewayClient);
        return f;
    }

    private String insertReadyDraft(Fixture f, String draftId, boolean withWorldFile) throws Exception {
        byte[] png = pngStripBytes();
        String sha = Sha256.hex(Sha256.digest(png));
        if (withWorldFile) {
            Files.write(f.gatewayRoot.resolve("world").resolve(sha + ".png"), png);
        }
        Path draftDir = f.gatewayRoot.resolve("draft").resolve(draftId);
        Files.createDirectories(draftDir);
        Files.write(draftDir.resolve(sha + ".png"), png);
        Files.writeString(draftDir.resolve("meta.properties"),
                "ownerUuid=" + BlocksDbTestSupport.UUID1
                        + "\ncreatedEpochSec=100\nexpiresEpochSec=999999\n");
        Connection c = f.db.connection();
        BlocksDbTestSupport.exec(c,
                "INSERT INTO block_drafts(draft_id, owner_uuid, display_name, display_rev,"
                        + " processing_gen, active_request_id, resolution_edge, physics_json,"
                        + " current_sha256, current_texture_ast_json, script_json, status,"
                        + " history_json, unique_sha_count, created_epoch_sec, expires_epoch_sec,"
                        + " updated_epoch_sec) VALUES (?, ?, 'draft-name', 0, 0, NULL, 16, ?, ?,"
                        + " '{\"faces\":[]}', NULL, 'ready', '[]', 1, 100, 999999, 100)",
                draftId, BlocksDbTestSupport.UUID1, PHYSICS_JSON, sha);
        BlocksDbTestSupport.exec(c,
                "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                        + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                        + " VALUES (?, ?, ?, 999999, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                draftId, sha, (long) png.length);
        return sha;
    }

    private String quoteAndConfirm(Fixture f) {
        f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.RequestQuoteAction(
                "rq-1", BlockOrderKind.REGISTER_PAID, 0L, "draft-1", 0L, null));
        Sent quoteFrame = f.sink.sent.stream()
                .filter(s -> s.channel() == BlockWireChannel.STUDIO_S2C)
                .reduce((a, b) -> b).orElseThrow();
        String fingerprint = dev.fugu.contracts.blocks.BlockWireMessagesV2
                .decodeOrderQuote(quoteFrame.frame(), ALL_CAPS).termsFingerprint();
        return fingerprint;
    }

    private static String query(Connection c, String sql) throws Exception {
        try (var ps = c.prepareStatement(sql); var rs = ps.executeQuery()) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    @Test
    void createDraftPublishesCheckpointAndWalRow() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            var physics = new BlockPhysicsSpec(
                    BlockRenderLayer.SOLID, 0, false, BlockToolKind.ANY,
                    BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.CreateDraftAction(
                    "create-1", 16, physics, "stage2 draft"));
            Connection c = f.db.connection();
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM block_drafts WHERE draft_id = 'draft-create-1'"));
            assertEquals(2L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints"),
                    "INIT_EMPTY genesis + draft LOCAL_COMMIT checkpoint rows");
            assertEquals("LOCAL_COMMIT", query(c,
                    "SELECT boundary_phase FROM integrity_checkpoints ORDER BY anchor_seq DESC LIMIT 1"));
            assertEquals(2, f.walStore.readWalEntriesStrict().size(),
                    "every durable write publishes its external WAL row");
            assertTrue(f.walStore.verifyExternalSelfConsistency().ok(),
                    f.walStore.verifyExternalSelfConsistency().problems().toString());
        }
    }

    @Test
    void haltedGateRejectsMutationsWithoutWrites() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            f.gate.triggerHalt("stage2-test-halt");
            var physics = new BlockPhysicsSpec(
                    BlockRenderLayer.SOLID, 0, false, BlockToolKind.ANY,
                    BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
            OrderRejectedException rejected = assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1,
                            new BlockStudioActionsV2.CreateDraftAction(
                                    "create-halted", 16, physics, "nope")));
            assertEquals(dev.fugu.contracts.blocks.CustomBlockErrorCode.BLOCK_UNKNOWN_STATE,
                    rejected.errorCode());
            Connection c = f.db.connection();
            assertEquals(0L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM block_drafts"));
            assertEquals(0L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM integrity_checkpoints"));
            assertEquals(0, f.walStore.readWalEntriesStrict().size());
        }
    }

    @Test
    void drainingGateRejectsPublishMutation() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            Connection c = f.db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def-pub");
            f.gate.beginDrain();
            assertEquals(GateState.DRAINING, f.gate.state());
            assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.PublishBlockAction(
                            "pub-drain", "def-pub", 0L, 20_000L)));
            assertEquals("PRIVATE", query(c,
                    "SELECT visibility FROM block_defs WHERE block_def_id = 'def-pub'"));
        }
    }

    @Test
    void registerPaidPutsWorldFromDraftBeforeSinkCharge() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            String sha = insertReadyDraft(f, "draft-1", false);
            assertTrue(!Files.exists(f.gatewayRoot.resolve("world").resolve(sha + ".png")));
            String fingerprint = quoteAndConfirm(f);
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                    "cf-1", "q-rq-1", fingerprint));
            assertTrue(f.transport.putCount >= 1,
                    "GatewayTextureClient.putWorld must run before the SINK world-file check");
            assertTrue(Files.exists(f.gatewayRoot.resolve("world").resolve(sha + ".png")),
                    "putWorld lands the verified world file on Gateway disk");
            assertEquals(1, f.sinkChargeCount.get());
            Connection c = f.db.connection();
            assertEquals("PAID_PENDING_DELIVERY", query(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o-cf-1'"));
            assertEquals("BOUND_ACTIVE", query(c,
                    "SELECT phase FROM world_asset_uses WHERE order_id = 'o-cf-1'"));
            assertTrue(f.walStore.verifyExternalSelfConsistency().ok(),
                    f.walStore.verifyExternalSelfConsistency().problems().toString());
        }
    }

    @Test
    void putWorldFailureLeavesNoPutConfirmedOrphanAndNoCharge() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            insertReadyDraft(f, "draft-1", false);
            f.transport.failPut = true;
            String fingerprint = quoteAndConfirm(f);
            assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                            "cf-1", "q-rq-1", fingerprint)));
            Connection c = f.db.connection();
            assertEquals(0, f.sinkChargeCount.get(), "no SINK charge without a proved world asset");
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM world_asset_uses WHERE phase = 'PUT_CONFIRMED'"),
                    "P2-9: permit-first ordering leaves no uncharged PUT_CONFIRMED orphan");
            assertEquals("CREATED", query(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o-cf-1'"));
        }
    }

    @Test
    void logicalDeleteAbortRetrySucceedsWithIndependentWalProof() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            Connection c = f.db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def-del");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q-del", "o-del", "def-del");

            // First attempt aborts (non-terminal order blocks condition 1);
            // its fence lands at COMMITTED_AWAITING_ANCHOR and the boundary
            // is published to the external WAL by the anchored COMMITTED row.
            assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.DeleteBlockAction(
                            "del-1", "def-del", 0L)));
            String abortedBoundary = "del:def-del:0:del-1";
            assertTrue(f.publisher.isExternallyCommitted(abortedBoundary),
                    "abort boundary must be independently proved in the external WAL");
            assertEquals("COMMITTED_AWAITING_ANCHOR", query(c,
                    "SELECT fence_state FROM operation_fences WHERE bound_boundary_id = '" + abortedBoundary + "'"));

            // Clear the blocker; the retry passes previous=true only because
            // the WAL proof above is independent of local fence state.
            BlocksDbTestSupport.exec(c,
                    "UPDATE block_orders SET order_status = 'DELIVERED' WHERE order_id = 'o-del'");
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.DeleteBlockAction(
                    "del-2", "def-del", 0L));
            assertEquals("DELETED_TOMBSTONE", query(c,
                    "SELECT lifecycle_state FROM block_defs WHERE block_def_id = 'def-del'"));
            assertTrue(!f.recordingAnchor.externallyCommittedInsideTx.isEmpty(),
                    "the retry must consult the independent WAL proof");
            assertTrue(f.recordingAnchor.externallyCommittedInsideTx.stream().noneMatch(b -> b),
                    "N-7: the WAL proof is read outside the held writer transaction");
            assertTrue(f.walStore.verifyExternalSelfConsistency().ok(),
                    f.walStore.verifyExternalSelfConsistency().problems().toString());
        }
    }

    @Test
    void haltedGateBeforeConfirmLeavesNoWorldUseOrCharge() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            insertReadyDraft(f, "draft-1", false);
            String fingerprint = quoteAndConfirm(f);
            f.gate.triggerHalt("stage2-halt-before-settle");
            // Confirm's own anchored QUOTE_ORDER tx refuses while HALTED, so
            // no order row advances and no PUT_CONFIRMED use can appear.
            assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                            "cf-1", "q-rq-1", fingerprint)));
            Connection c = f.db.connection();
            assertEquals(0, f.sinkChargeCount.get());
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM world_asset_uses"));
            assertEquals(0, f.transport.putCount);
            assertNotEquals(null, fingerprint);
        }
    }

    /**
     * N-6 CLASS2: a proved Core pre-rejection must retire the handed-off SINK
     * permit (SEALED_UNKNOWN — a started permit can never retire
     * FAILED_PRE_HANDOFF), leaving no live permit behind.
     */
    @Test
    void class2SinkPreRejectRetiresSinkPermitAndLeavesNoLivePermit() throws Exception {
        Fixture f = openFixtureWithSink(
                fixture -> req -> {
                    fixture.sinkChargeCount.incrementAndGet();
                    return CompletableFuture.completedFuture(
                            SinkSettlementService.SinkResult.error(FuguErrorCode.VALIDATION_FAILED));
                },
                fixture -> (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 0L, false),
                fixture -> new DbDefinitionRegistrationPort(
                        new DraftLifecycleService(SCRIPT_POLICY), fixture.clockMs::get));
        try (BlocksDatabase ignored = f.db) {
            insertReadyDraft(f, "draft-1", false);
            String fingerprint = quoteAndConfirm(f);
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                    "cf-1", "q-rq-1", fingerprint));
            Connection c = f.db.connection();
            assertEquals(1, f.sinkChargeCount.get(), "the SINK handoff really happened");
            assertEquals("FAILED_PRE_SETTLEMENT", query(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o-cf-1'"));
            assertEquals(GateState.OPEN, f.gate.state(), "CLASS2 is a proved terminal, not a halt");
            assertEquals(0, f.gate.livePermitCount(),
                    "N-6: CLASS2 must retire the SINK permit; the live registry stays empty");
            assertTrue(f.walStore.verifyExternalSelfConsistency().ok(),
                    f.walStore.verifyExternalSelfConsistency().problems().toString());
        }
    }

    /**
     * N-6 CLASS3A: an unknown-but-readable Core outcome quarantines the order
     * as COMMIT_UNKNOWN with both fences ACTIVE and seals/retires the SINK
     * permit, leaving no live permit and no halt.
     */
    @Test
    void class3aSinkUnknownSealsSinkPermitAndLeavesNoLivePermit() throws Exception {
        Fixture f = openFixtureWithSink(
                fixture -> req -> {
                    fixture.sinkChargeCount.incrementAndGet();
                    return CompletableFuture.completedFuture(
                            SinkSettlementService.SinkResult.ok("core-op-stage2"));
                },
                fixture -> (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 1L, false),
                fixture -> new DbDefinitionRegistrationPort(
                        new DraftLifecycleService(SCRIPT_POLICY), fixture.clockMs::get));
        try (BlocksDatabase ignored = f.db) {
            insertReadyDraft(f, "draft-1", false);
            String fingerprint = quoteAndConfirm(f);
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                    "cf-1", "q-rq-1", fingerprint));
            Connection c = f.db.connection();
            assertEquals(1, f.sinkChargeCount.get(), "the SINK handoff really happened");
            assertEquals("COMMIT_UNKNOWN", query(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o-cf-1'"));
            assertEquals("ACTIVE", query(c,
                    "SELECT fence_state FROM operation_fences WHERE resource_key = 'order:o-cf-1'"
                            + " AND fence_kind = 'OP_SHORT_TERM'"));
            assertEquals("ACTIVE", query(c,
                    "SELECT fence_state FROM operation_fences WHERE resource_key = 'order:o-cf-1'"
                            + " AND fence_kind = 'RIGHT_LONG_TERM'"));
            assertEquals(GateState.OPEN, f.gate.state());
            assertEquals(0, f.gate.livePermitCount(),
                    "N-6: CLASS3A must seal/retire the SINK permit; the live registry stays empty");
            assertTrue(f.walStore.verifyExternalSelfConsistency().ok(),
                    f.walStore.verifyExternalSelfConsistency().problems().toString());
        }
    }

    /**
     * N-6 exception path: when CLASS1 registration throws inside
     * classifyAndFinalize (post-handoff), the settlement must quarantine the
     * order out of SINK_SUBMITTING, retire/seal the SINK permit, HALT the
     * gate, leave no live permit, and rethrow the original failure.
     */
    @Test
    void sinkFinalizeExceptionQuarantinesSealsPermitAndHalts() throws Exception {
        Fixture f = openFixtureWithSink(
                fixture -> req -> {
                    fixture.sinkChargeCount.incrementAndGet();
                    return CompletableFuture.completedFuture(
                            SinkSettlementService.SinkResult.ok("core-op-stage2"));
                },
                fixture -> (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 1L, true),
                fixture -> (connection, context) -> {
                    throw new IllegalStateException("class1 registration boom");
                });
        try (BlocksDatabase ignored = f.db) {
            insertReadyDraft(f, "draft-1", false);
            String fingerprint = quoteAndConfirm(f);
            IllegalStateException thrown = assertThrows(IllegalStateException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                            "cf-1", "q-rq-1", fingerprint)));
            assertEquals("class1 registration boom", thrown.getMessage(),
                    "the original finalize failure is rethrown, not swallowed");
            Connection c = f.db.connection();
            assertEquals(1, f.sinkChargeCount.get(), "the failure happened post-handoff");
            assertEquals(GateState.HALTED, f.gate.state(),
                    "N-6: a post-handoff finalize failure halts fail-closed");
            assertEquals(0, f.gate.livePermitCount(),
                    "N-6: no live permit may survive the halted finalize failure");
            assertEquals("COMMIT_UNKNOWN", query(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o-cf-1'"),
                    "the stranded SINK_SUBMITTING submission is quarantined as UNKNOWN");
            assertEquals("ACTIVE", query(c,
                    "SELECT fence_state FROM operation_fences WHERE resource_key = 'order:o-cf-1'"
                            + " AND fence_kind = 'OP_SHORT_TERM'"),
                    "UNKNOWN keeps the short fence ACTIVE (class-3a posture)");
        }
    }

    /**
     * P2-3 (Round 3): a failure inside the SINK {@code prepare} anchored
     * transaction (here the short-fence acquire hitting the unique index
     * because a pre-existing ACTIVE fence for the order was planted during
     * the world PUT, i.e. after the order row exists and before prepare)
     * must retire the EXTERNAL_HANDOFF sink permit. Before the fix the
     * prepare call sat outside the permit-retiring try/catch and leaked a
     * live permit ({@code livePermitCount() == 1}).
     */
    @Test
    void prepareFailureRetiresSinkPermitAndLeavesNoLivePermit() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            insertReadyDraft(f, "draft-1", false);
            java.util.concurrent.atomic.AtomicBoolean planted =
                    new java.util.concurrent.atomic.AtomicBoolean();
            f.transport.onPutWorld = () -> {
                if (!planted.compareAndSet(false, true)) {
                    return;
                }
                try {
                    BlocksDbTestSupport.exec(f.db.connection(),
                            "INSERT INTO operation_fences(fence_id, resource_key, owner_kind,"
                                    + " owner_id, order_id, fence_kind, bound_boundary_id,"
                                    + " fence_state, step_gen)"
                                    + " VALUES ('fence-preexisting', 'order:o-cf-1', 'ORDER',"
                                    + " 'o-cf-1', 'o-cf-1', 'OP_SHORT_TERM', 'pay:preexisting',"
                                    + " 'ACTIVE', 1)");
                } catch (Exception ex) {
                    throw new IllegalStateException("planting fence failed", ex);
                }
            };
            String fingerprint = quoteAndConfirm(f);
            assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                            "cf-1", "q-rq-1", fingerprint)),
                    "the prepare failure surfaces as a rejection, not a swallowed success");
            assertTrue(planted.get(), "the prepare conflict must be planted before prepare runs");
            assertEquals(0, f.sinkChargeCount.get(),
                    "prepare fails before any SINK handoff/charge");
            assertEquals(GateState.OPEN, f.gate.state(),
                    "a pre-handoff prepare rejection is not a halt");
            assertEquals(0, f.gate.livePermitCount(),
                    "P2-3: prepare failure must retire the sink permit; no live permit may leak");
            Connection c = f.db.connection();
            assertEquals("CREATED", query(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o-cf-1'"),
                    "the failed prepare transaction rolls back to CREATED");
            assertEquals("ACTIVE", query(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-preexisting'"),
                    "the pre-existing fence survives the rolled-back prepare");
        }
    }

    private static List<String> queryAllStrings(Connection c, String sql) throws Exception {
        List<String> out = new ArrayList<>();
        try (var ps = c.prepareStatement(sql); var rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    private static List<Long> queryAllLongs(Connection c, String sql) throws Exception {
        List<Long> out = new ArrayList<>();
        try (var ps = c.prepareStatement(sql); var rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getLong(1));
            }
        }
        return out;
    }

    /** Numeric step suffix of a boundary id tail ({@code <runTag>-<step>}), or -1 when absent. */
    private static long boundaryStepSuffix(String boundaryId) {
        String tail = boundaryId.substring(boundaryId.lastIndexOf(':') + 1);
        try {
            return Long.parseLong(tail.substring(tail.lastIndexOf('-') + 1));
        } catch (RuntimeException ex) {
            return -1L;
        }
    }

    /** Run-tag segment of a boundary id tail, or "" when the tail carries none. */
    private static String boundaryRunTag(String boundaryId) {
        String tail = boundaryId.substring(boundaryId.lastIndexOf(':') + 1);
        int dash = tail.lastIndexOf('-');
        return dash > 0 ? tail.substring(0, dash) : "";
    }

    /** A second port instance over the same DB/WAL/gate: fresh stepSequence and runTag, as after a restart. */
    private DbStudioActionPort secondPort(Fixture f) {
        var gatewayClient = new GatewayTextureClient(
                URI.create("http://127.0.0.1:8810"), "gw-secret", f.transport,
                Duration.ofSeconds(5),
                FuguBlocksPlugin.everPutSubmittedPort(() -> f.db),
                FuguBlocksPlugin.worldAssetStatusPort(() -> f.db),
                FuguBlocksPlugin.deletePreparedPort(() -> f.db));
        var walPublisher = new DbStudioActionPort.WalAnchorPublisher(
                f.walStore, f.gate, () -> f.db, allReadableReader(), "dep1", 1L, f.clockMs::get);
        var recording = new RecordingAnchorPort(walPublisher, () -> f.db);
        var sinkService = new SinkSettlementService(
                f.gate,
                req -> CompletableFuture.completedFuture(
                        SinkSettlementService.SinkResult.ok("core-op-stage2")),
                (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 1L, true),
                new DbDefinitionRegistrationPort(
                        new DraftLifecycleService(SCRIPT_POLICY), f.clockMs::get));
        DbStudioActionPort.GenerationDispatchPort generation = new DbStudioActionPort.GenerationDispatchPort() {
            @Override
            public void dispatchGenerate(String u, String r, String d, long rev, String p, int edge) {}

            @Override
            public void dispatchEditRegion(String u, String r, String d, long rev, String base,
                                           String face, int x0, int y0, int x1, int y1, int edge) {}

            @Override
            public void dispatchCancel(String r) {}
        };
        return new DbStudioActionPort(
                () -> f.db, new DraftLifecycleService(SCRIPT_POLICY), new OrderQuoteService(SCRIPT_POLICY),
                new dev.fugu.blocks.order.BlockLogicalDeleteService(),
                new BlockScriptPolicyValidator(), new ImmutableCustomBlockService(), f.sink,
                generation, (uuid, orderId, requestId) -> {}, sinkService, f.gate,
                () -> f.gatewayRoot, () -> f.refreshCount.incrementAndGet(),
                "dep1", 1L, f.clockMs::get, recording, gatewayClient);
    }

    /**
     * Round 7 (S2R7-2) restart regression: after a simulated restart (a new
     * {@link DbStudioActionPort} whose stepSequence starts back at 0, over the
     * same DB and external WAL), same-kind operations on the same drafts must
     * succeed with no {@code boundary_id} unique-constraint collision, the
     * second run's boundary ids (and run tags) must be disjoint from the
     * first run's, its seeded step suffixes must exceed the first run's, and
     * {@code anchor_seq} must stay consecutive/monotonic across the restart.
     */
    @Test
    void restartSecondInstanceDoesNotCollideBoundaryIdsOrAnchorSeq() throws Exception {
        Fixture f = openFixture();
        try (BlocksDatabase ignored = f.db) {
            var physics = new BlockPhysicsSpec(
                    BlockRenderLayer.SOLID, 0, false, BlockToolKind.ANY,
                    BlockHardnessTier.NORMAL, BlockBlastTier.NORMAL, BlockPistonPolicy.IMMOVABLE);
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.CreateDraftAction(
                    "restart-create-1", 16, physics, "run1 draft one"));
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.CreateDraftAction(
                    "restart-create-2", 16, physics, "run1 draft two"));
            Connection c = f.db.connection();
            List<String> run1Boundaries = queryAllStrings(c,
                    "SELECT boundary_id FROM integrity_checkpoints ORDER BY anchor_seq");
            long run1MaxStep = run1Boundaries.stream()
                    .mapToLong(DbStudioActionPortStage2Test::boundaryStepSuffix)
                    .max().orElse(0L);
            java.util.Set<String> run1Tags = new java.util.HashSet<>();
            for (String boundaryId : run1Boundaries) {
                String tag = boundaryRunTag(boundaryId);
                if (!tag.isBlank()) {
                    run1Tags.add(tag);
                }
            }

            DbStudioActionPort restarted = secondPort(f);
            restarted.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.DiscardDraftAction(
                    "restart-discard-1", "draft-restart-create-1", 0L, 0L));
            restarted.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.CreateDraftAction(
                    "restart-create-3", 16, physics, "run2 draft three"));
            restarted.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.DiscardDraftAction(
                    "restart-discard-2", "draft-restart-create-2", 0L, 0L));

            List<String> allBoundaries = queryAllStrings(c,
                    "SELECT boundary_id FROM integrity_checkpoints ORDER BY anchor_seq");
            List<Long> allAnchorSeqs = queryAllLongs(c,
                    "SELECT anchor_seq FROM integrity_checkpoints ORDER BY anchor_seq");
            assertEquals(allBoundaries.size(), new java.util.HashSet<>(allBoundaries).size(),
                    "no boundary_id may repeat across the simulated restart");
            List<String> run2Boundaries =
                    allBoundaries.subList(run1Boundaries.size(), allBoundaries.size());
            assertEquals(3, run2Boundaries.size(), "genesis + two run1 writes precede the restart");
            assertTrue(java.util.Collections.disjoint(run1Boundaries, run2Boundaries),
                    "run2 boundary ids must be disjoint from run1: run1=" + run1Boundaries
                            + " run2=" + run2Boundaries);
            for (String boundaryId : run2Boundaries) {
                assertTrue(!run1Tags.contains(boundaryRunTag(boundaryId)),
                        "run2 boundary must carry the restarted instance's own run tag: " + boundaryId);
                long suffix = boundaryStepSuffix(boundaryId);
                assertTrue(suffix > run1MaxStep,
                        "seeded step must not rewind across restart: " + boundaryId
                                + " suffix=" + suffix + " run1Max=" + run1MaxStep);
            }
            for (int i = 0; i < allAnchorSeqs.size(); i++) {
                assertEquals(i + 1L, allAnchorSeqs.get(i).longValue(),
                        "anchor_seq stays consecutive/monotonic across the restart");
            }
            assertTrue(f.walStore.verifyExternalSelfConsistency().ok(),
                    f.walStore.verifyExternalSelfConsistency().problems().toString());
        }
    }
}
