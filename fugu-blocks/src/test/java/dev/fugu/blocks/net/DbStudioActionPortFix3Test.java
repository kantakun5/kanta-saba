package dev.fugu.blocks.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockOrderKind;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockWireChannel;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * DbStudioActionPort Fix-3 wiring: quote baseRev/processingGen concurrency
 * (item 12), confirm -> real SINK settlement -> registration + eligibility
 * refresh (items 1+3), claim delegation to the mandatory ClaimPort (item 1),
 * edit_region post-update draft_state (item 11), and generation dispatch
 * failure leaving no stuck SUBMITTED row (item 11).
 */
class DbStudioActionPortFix3Test {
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
        final List<String> chats = new ArrayList<>();

        @Override
        public void send(String playerUuid, BlockWireChannel channel, byte[] frame) {
            sent.add(new Sent(playerUuid, channel, frame));
        }

        @Override
        public void chat(String playerUuid, String message) {
            chats.add(message);
        }
    }

    private static final class FakeGeneration implements DbStudioActionPort.GenerationDispatchPort {
        boolean failGenerate;
        int generateCalls;
        int editCalls;

        @Override
        public void dispatchGenerate(String playerUuid, String workerRequestId, String draftId,
                                     long draftRev, String prompt, int resolutionEdge) {
            generateCalls++;
            if (failGenerate) {
                throw new IllegalStateException("worker dispatch boom");
            }
        }

        @Override
        public void dispatchEditRegion(String playerUuid, String workerRequestId, String draftId,
                                       long draftRev, String baseSha256, String face,
                                       int x0, int y0, int x1, int y1, int resolutionEdge) {
            editCalls++;
        }

        @Override
        public void dispatchCancel(String workerRequestId) {}
    }

    private static final class FakeClaim implements DbStudioActionPort.ClaimPort {
        final List<String> claims = new ArrayList<>();

        @Override
        public void claim(String playerUuid, String orderId, String requestId) {
            claims.add(playerUuid + "|" + orderId + "|" + requestId);
        }
    }

    /** Fake Gateway HTTP transport: PUT /world/<sha> lands the bytes on the shared temp gateway disk. */
    private static final class FakeGatewayTransport implements HttpTransportPort {
        final Path gatewayRoot;
        int putCount;
        boolean failPut;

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

    static ExternalEvidenceReader allReadableReader() {
        java.util.Map<dev.fugu.blocks.model.IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                new java.util.EnumMap<>(dev.fugu.blocks.model.IndependentEvidenceArea.class);
        for (var area : dev.fugu.blocks.model.IndependentEvidenceArea.values()) {
            probes.put(area, request -> new ExternalEvidenceReader.AreaEvidence(
                    area, true, "READABLE", request.expectedTargetObservedGen(),
                    "a".repeat(64), java.util.Set.of()));
        }
        return new DelegatingExternalEvidenceReader(probes);
    }

    private static final class Fixture {
        BlocksDatabase db;
        Path gatewayRoot;
        FakeGatewayTransport gatewayTransport;
        ExternalWalStore walStore;
        RecordingSink sink = new RecordingSink();
        FakeGeneration generation = new FakeGeneration();
        FakeClaim claim = new FakeClaim();
        AtomicInteger refreshCount = new AtomicInteger();
        AtomicInteger sinkChargeCount = new AtomicInteger();
        AtomicLong clockMs = new AtomicLong(1_000_000L);
        RuntimeExecutionGate gate = new RuntimeExecutionGate();
        DbStudioActionPort port;
        DraftLifecycleService drafts = new DraftLifecycleService(SCRIPT_POLICY);
        OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
    }

    /** Minimal PNG-strip bytes: signature + IHDR(96x16); the probe reads only IHDR dims. */
    private static byte[] pngStripBytes() {
        ByteBuffer buf = ByteBuffer.allocate(33);
        buf.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        buf.putInt(13);
        buf.put("IHDR".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        buf.putInt(96);
        buf.putInt(16);
        buf.put(new byte[] {8, 6, 0, 0, 0});
        buf.putInt(0); // CRC placeholder (probe does not verify image data)
        return buf.array();
    }

    private Fixture openFixture(boolean withWorldFile) throws Exception {
        Fixture f = new Fixture();
        f.db = BlocksDbTestSupport.openFresh(tempDir);
        f.gatewayRoot = tempDir.resolve("gw-root");
        Files.createDirectories(f.gatewayRoot.resolve("world"));
        SinkSettlementService sinkService = new SinkSettlementService(
                f.gate,
                req -> {
                    f.sinkChargeCount.incrementAndGet();
                    return CompletableFuture.completedFuture(
                            SinkSettlementService.SinkResult.ok("core-op-fix3"));
                },
                (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 1L, true),
                new DbDefinitionRegistrationPort(new DraftLifecycleService(SCRIPT_POLICY),
                        f.clockMs::get));
        f.gatewayTransport = new FakeGatewayTransport(f.gatewayRoot);
        var gatewayClient = new GatewayTextureClient(
                java.net.URI.create("http://127.0.0.1:8810"), "gw-secret",
                f.gatewayTransport, java.time.Duration.ofSeconds(5),
                FuguBlocksPlugin.everPutSubmittedPort(() -> f.db),
                FuguBlocksPlugin.worldAssetStatusPort(() -> f.db),
                FuguBlocksPlugin.deletePreparedPort(() -> f.db));
        f.walStore = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
        var publisher = new DbStudioActionPort.WalAnchorPublisher(
                f.walStore, f.gate, () -> f.db, allReadableReader(), "dep1", 1L, f.clockMs::get);
        f.port = new DbStudioActionPort(
                () -> f.db,
                f.drafts, f.quotes, new dev.fugu.blocks.order.BlockLogicalDeleteService(),
                new BlockScriptPolicyValidator(), new ImmutableCustomBlockService(), f.sink,
                f.generation, f.claim, sinkService, f.gate,
                () -> f.gatewayRoot,
                () -> f.refreshCount.incrementAndGet(),
                "dep1", 1L, f.clockMs::get, publisher, gatewayClient);
        return f;
    }

    private static String queryString(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Inserts a ready draft whose texture file also lands in the Gateway world root. Returns its sha. */
    private String insertReadyDraftWithWorldFile(Fixture f, String draftId) throws Exception {
        byte[] png = pngStripBytes();
        String sha = Sha256.hex(Sha256.digest(png));
        Files.write(f.gatewayRoot.resolve("world").resolve(sha + ".png"), png);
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

    private String quoteViaStudio(Fixture f, String requestId, long baseRev, long processingGen) {
        f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.RequestQuoteAction(
                requestId, BlockOrderKind.REGISTER_PAID, baseRev, "draft-1", processingGen, null));
        Sent quoteFrame = f.sink.sent.stream()
                .filter(s -> s.channel() == BlockWireChannel.STUDIO_S2C)
                .reduce((a, b) -> b).orElseThrow();
        var msg = BlockWireMessagesV2.decodeOrderQuote(quoteFrame.frame(), ALL_CAPS);
        return msg.termsFingerprint();
    }

    @Test
    void requestQuoteEnforcesBaseRevAndProcessingGenBeforeQuoting() throws Exception {
        Fixture f = openFixture(false);
        try (BlocksDatabase ignoredDb = f.db) {
            insertReadyDraftWithWorldFile(f, "draft-1");
            Connection c = f.db.connection();
            OrderRejectedException staleRev = assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1,
                            new BlockStudioActionsV2.RequestQuoteAction(
                                    "rq-stale", BlockOrderKind.REGISTER_PAID, 99L, "draft-1", 0L, null)));
            assertEquals(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, staleRev.errorCode());
            OrderRejectedException staleGen = assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1,
                            new BlockStudioActionsV2.RequestQuoteAction(
                                    "rq-stale2", BlockOrderKind.REGISTER_PAID, 0L, "draft-1", 7L, null)));
            assertEquals(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, staleGen.errorCode());
            assertEquals(0L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM block_quotes"),
                    "no quote row is written for a stale base revision");

            String fingerprint = quoteViaStudio(f, "rq-ok", 0L, 0L);
            assertFalse(fingerprint.isBlank());
            assertEquals(1L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM block_quotes"));
        }
    }

    @Test
    void confirmSettlesRegisterPaidThroughSinkAndRefreshesEligibility() throws Exception {
        Fixture f = openFixture(true);
        try (BlocksDatabase ignoredDb = f.db) {
            insertReadyDraftWithWorldFile(f, "draft-1");
            Connection c = f.db.connection();
            String fingerprint = quoteViaStudio(f, "rq-1", 0L, 0L);

            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                    "cf-1", "q-rq-1", fingerprint));

            assertEquals(1, f.sinkChargeCount.get(), "exactly one SINK charge");
            assertEquals("PAID_PENDING_DELIVERY", queryString(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o-cf-1'"));
            assertEquals(1L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM block_defs"));
            assertEquals("ACTIVE", queryString(c, "SELECT lifecycle_state FROM block_defs LIMIT 1"));
            assertEquals("BOUND_ACTIVE", queryString(c,
                    "SELECT phase FROM world_asset_uses WHERE order_id = 'o-cf-1'"));
            assertTrue(f.refreshCount.get() >= 1,
                    "registration mutation must refresh token eligibility immediately");
            // order_result frame carries the settled status, not stale CREATED.
            Sent resultFrame = f.sink.sent.stream()
                    .filter(s -> s.channel() == BlockWireChannel.STUDIO_S2C)
                    .reduce((a, b) -> b).orElseThrow();
            var resultMsg = BlockWireMessagesV2.decodeOrderResult(resultFrame.frame(), ALL_CAPS);
            assertEquals("PAID_PENDING_DELIVERY", resultMsg.orderStatus().name());

            // Claim delegates to the mandatory real ClaimPort seam.
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ClaimOrderAction(
                    "cl-1", "o-cf-1"));
            assertEquals(List.of(BlocksDbTestSupport.UUID1 + "|o-cf-1|cl-1"), f.claim.claims);
        }
    }

    @Test
    void confirmRefusesRetryablyWhenGatewayWorldFileMissing() throws Exception {
        Fixture f = openFixture(false);
        try (BlocksDatabase ignoredDb = f.db) {
            // Draft exists but no Gateway world file: charge must never happen.
            insertReadyDraftWithWorldFile(f, "draft-1");
            String deletedSha = queryString(f.db.connection(),
                    "SELECT current_sha256 FROM block_drafts WHERE draft_id = 'draft-1'");
            Files.delete(f.gatewayRoot.resolve("world").resolve(deletedSha + ".png"));
            // P1-6: with the draft bytes also gone, putWorld cannot cure the
            // missing world file and settlement still refuses retryably.
            Files.delete(f.gatewayRoot.resolve("draft").resolve("draft-1").resolve(deletedSha + ".png"));
            Connection c = f.db.connection();
            String fingerprint = quoteViaStudio(f, "rq-2", 0L, 0L);
            OrderRejectedException rejected = assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.ConfirmOrderAction(
                            "cf-2", "q-rq-2", fingerprint)));
            assertEquals(CustomBlockErrorCode.BLOCK_UNKNOWN_STATE, rejected.errorCode());
            assertEquals(0, f.sinkChargeCount.get(), "unproved world asset: no charge attempted");
            assertEquals("CREATED", queryString(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o-cf-2'"));
        }
    }

    @Test
    void editRegionSendsPostUpdateDraftStateNotPreUpdate() throws Exception {
        Fixture f = openFixture(false);
        try (BlocksDatabase ignoredDb = f.db) {
            Connection c = f.db.connection();
            f.drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-e", BlocksDbTestSupport.UUID1, "editme", 16L, PHYSICS_JSON, 100L));
            f.drafts.submitGeneration(c, new DraftLifecycleService.GenerationSubmitCommand(
                    "req-e1", "draft-e", BlocksDbTestSupport.UUID1, "hash-e", 900L, 900_000L));
            f.drafts.applyGenerationResult(c, new DraftLifecycleService.GenerationResultCommand(
                    "req-e1", "draft-e", BlocksDbTestSupport.UUID1, 1L,
                    BlocksDbTestSupport.SHA_A, "{\"faces\":[]}", 950L));
            f.clockMs.set(950_000L);
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.EditRegionV2Action(
                    "edit-1", "draft-e", 0L, 1L, BlockFace6.UP, 0, 0, 4, 4));
            assertEquals(1, f.generation.editCalls);
            Sent stateFrame = f.sink.sent.stream()
                    .filter(s -> s.channel() == BlockWireChannel.STUDIO_S2C)
                    .reduce((a, b) -> b).orElseThrow();
            var state = BlockWireMessagesV2.decodeDraftState(stateFrame.frame(), ALL_CAPS);
            assertEquals(2L, state.processingGen(),
                    "draft_state after edit_region must be the post-update (submitted) row");
            assertEquals("edit-1", state.activeRequestId());
        }
    }

    @Test
    void synchronousDispatchFailureLeavesNoStuckSubmittedGeneration() throws Exception {
        Fixture f = openFixture(false);
        try (BlocksDatabase ignoredDb = f.db) {
            Connection c = f.db.connection();
            f.drafts.createDraft(c, new DraftLifecycleService.CreateCommand(
                    "draft-g", BlocksDbTestSupport.UUID1, "genme", 16L, PHYSICS_JSON, 100L));
            f.generation.failGenerate = true;
            OrderRejectedException rejected = assertThrows(OrderRejectedException.class, () ->
                    f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.GenerateV2Action(
                            "gen-1", "draft-g", 0L, 0L, "a stone cube")));
            assertEquals(CustomBlockErrorCode.WORKER_UNAVAILABLE, rejected.errorCode());
            assertEquals("CANCELLED", queryString(c,
                    "SELECT status FROM generation_requests WHERE request_id = 'gen-1'"),
                    "failed dispatch must close the SUBMITTED request, never leave it stuck");
            var draft = f.drafts.findDraft(c, "draft-g").orElseThrow();
            assertEquals(null, draft.activeRequestId());
            assertEquals("created", draft.status());
        }
    }

    @Test
    void publishMutationRefreshesEligibility() throws Exception {
        Fixture f = openFixture(false);
        try (BlocksDatabase ignoredDb = f.db) {
            Connection c = f.db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def-pub");
            f.port.handleV2(BlocksDbTestSupport.UUID1, new BlockStudioActionsV2.PublishBlockAction(
                    "pub-1", "def-pub", 0L, 20_000L));
            assertEquals("PUBLIC", queryString(c,
                    "SELECT visibility FROM block_defs WHERE block_def_id = 'def-pub'"));
            assertEquals(1, f.refreshCount.get(),
                    "publication mutation refreshes token eligibility immediately");
        }
    }
}
