package dev.fugu.blocks.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.model.PlayerDatProbeEvaluation;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.verify.CoreSchemaVerifier;
import dev.fugu.contracts.blocks.BlockOrderKind;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.OperationStatus;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Order quoting / SINK settlement / delivery grant (design 3.1-3.3):
 * 11-category canonical terms, verbatim FK-consistent confirm, re-quote on
 * change, APR-17 paid-catalog closure, SINK classes 0/1/2/3a and the
 * GRANT PREPARED -&gt; NO_EFFECT + PAID_PENDING_DELIVERY recovery.
 */
class OrderAndSinkSettlementTest {
    @TempDir
    Path tempDir;

    private static final String PHYSICS_JSON =
            "{\"hostMaterialKey\":\"minecraft:stone\",\"baseCraftMaterialKey\":\"minecraft:cobblestone\"}";

    private static final ScriptPolicyPort SCRIPT_POLICY =
            dev.fugu.blocks.plugin.FuguBlocksRuntime.scriptPolicyPort(
                    new dev.fugu.blocks.vm.BlockScriptPolicyValidator());

    // --------------------------------------------------------------- fixtures

    private static void insertDef(
            Connection c, String defId, String creator, String sha, String visibility,
            long price, long revision) throws SQLException {
        BlocksDbTestSupport.exec(c,
                "INSERT INTO block_defs(block_def_id, creator_uuid, display_name, resolution_edge,"
                        + " texture_sha256, host_material_key, base_craft_material_key, physics_json,"
                        + " visibility, lifecycle_state, deleted_actor_kind, deleted_boundary_id,"
                        + " public_price_minor, has_script, revision, content_rev, created_epoch_sec,"
                        + " updated_epoch_sec) VALUES (?, ?, 'name', 16, ?, 'minecraft:stone',"
                        + " 'minecraft:cobblestone', '{}', ?, 'ACTIVE', NULL, NULL, ?, 0, ?, 1, 100, 100)",
                defId, creator, sha, visibility, price, revision);
    }

    private static void insertDraftReady(Connection c, String draftId, String owner, String sha, String script)
            throws SQLException {
        BlocksDbTestSupport.exec(c,
                "INSERT INTO block_drafts(draft_id, owner_uuid, display_name, display_rev,"
                        + " processing_gen, active_request_id, resolution_edge, physics_json,"
                        + " current_sha256, current_texture_ast_json, script_json, status,"
                        + " history_json, unique_sha_count, created_epoch_sec, expires_epoch_sec,"
                        + " updated_epoch_sec) VALUES (?, ?, 'draft-name', 0, 0, NULL, 16, ?, ?,"
                        + " '{\"faces\":[]}', ?, 'ready', '[]', 1, 100, 999999, 100)",
                draftId, owner, PHYSICS_JSON, sha, script);
        BlocksDbTestSupport.exec(c,
                "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                        + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                        + " VALUES (?, ?, 10, 999999, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                draftId, sha);
    }

    private static OrderQuoteService.QuoteResult quote(
            Connection c, OrderQuoteService svc, String quoteId, BlockOrderKind kind,
            String actor, String draftId, String target) throws SQLException {
        return svc.createQuote(c, new OrderQuoteService.CreateQuoteCommand(
                quoteId, actor, kind, draftId, target, 2000L, 1000L));
    }

    private static OrderQuoteService.OrderResult quoteAndConfirm(
            Connection c, OrderQuoteService svc, String quoteId, String orderId, String submit,
            BlockOrderKind kind, String actor, String draftId, String target) throws SQLException {
        OrderQuoteService.QuoteResult q = quote(c, svc, quoteId, kind, actor, draftId, target);
        return svc.confirmOrder(c, new OrderQuoteService.ConfirmOrderCommand(
                orderId, quoteId, actor, submit, q.termsFingerprint(), "block.test", "dep1", 1L, 1000L));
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

    private static EffectLaunchPermit grantSinkPermit(RuntimeExecutionGate gate, String boundary, String attempt) {
        return gate.grantPermit(boundary, "ORDER_PAYMENT", "CORE_SINK",
                        EffectLaunchPermit.PathKind.EXTERNAL_HANDOFF, attempt, true)
                .orElseThrow(() -> new IllegalStateException("permit not granted"));
    }

    private static SinkSettlementService.PrepareResult prepareSink(
            Connection c, SinkSettlementService sink, String orderId, String suffix) throws SQLException {
        return sink.prepare(c, new SinkSettlementService.PrepareCommand(
                orderId, "fence-sink-" + suffix, "fence-long-" + suffix, "pay:" + orderId + ":1:a" + suffix,
                "a" + suffix, 1L, "fugu-blocks:sink:" + orderId, "block.mass_produce_coin",
                "dep1", 1L, 1050L, true));
    }

    private static SinkSettlementService.SettleCommand settleCommand(
            String orderId, String suffix, EffectLaunchPermit permit, long epoch) {
        return new SinkSettlementService.SettleCommand(
                orderId, "fence-sink-" + suffix, "pay:" + orderId + ":1:a" + suffix, "a" + suffix, 1L,
                "fugu-blocks:sink:" + orderId, "block.mass_produce_coin", "dep1", 1L,
                GatewayDiskProbeState.PRESENT_VERIFIED, true, permit, epoch, Duration.ofSeconds(5), 1060L);
    }

    /** Builds a mass-produce-coin order already in PAID_PENDING_DELIVERY. */
    private static String massCoinPaidOrder(
            BlocksDatabase db, RuntimeExecutionGate gate, String orderId) throws Exception {
        Connection c = db.connection();
        OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
        quoteAndConfirm(c, quotes, "q-" + orderId, orderId, "sub-" + orderId,
                BlockOrderKind.MASS_PRODUCE_COIN, BlocksDbTestSupport.UUID1, null, "def-coin");
        AtomicReference<SinkSettlementService.SinkResult> sinkResult =
                new AtomicReference<>(SinkSettlementService.SinkResult.ok("core-op-" + orderId));
        SinkSettlementService sink = new SinkSettlementService(
                gate,
                req -> CompletableFuture.completedFuture(sinkResult.get()),
                (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 1L, true),
                null);
        prepareSink(c, sink, orderId, orderId);
        EffectLaunchPermit permit = grantSinkPermit(gate, "pay:" + orderId + ":1:a" + orderId, "a" + orderId);
        SinkSettlementService.SettlementOutcome outcome =
                sink.settle(c, settleCommand(orderId, orderId, permit, gate.haltEpoch()));
        assertEquals(SinkSettlementService.Classification.CLASS1_REAL_SUCCESS, outcome.classification());
        assertEquals("PAID_PENDING_DELIVERY",
                queryString(c, "SELECT order_status FROM block_orders WHERE order_id = ?", orderId));
        return orderId;
    }

    // ------------------------------------------------------------ quote/confirm

    @Test
    void elevenCategoryQuoteConfirmVerbatimAndReplay() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            insertDraftReady(c, "draft-1", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, null);
            OrderQuoteService svc = new OrderQuoteService(SCRIPT_POLICY);

            OrderQuoteService.QuoteResult q = quote(c, svc, "q1", BlockOrderKind.REGISTER_PAID,
                    BlocksDbTestSupport.UUID1, "draft-1", "def-new-1");
            assertEquals(150_000L, q.amountMinor());
            assertEquals(16, q.quantity());
            assertEquals("EXPLICIT_CLAIM_ONLY", q.deliveryMode());
            String termsJson = queryString(c, "SELECT terms_json FROM block_quotes WHERE quote_id = 'q1'");
            assertEquals(q.termsFingerprint(), Sha256.hexOfUtf8(termsJson));
            for (String key : new String[] {"buyerUuid", "sellerUuid", "actorRole", "orderKind",
                    "targetBlockDefId", "expectedRevision", "expectedPublicPriceMinor", "draftId",
                    "draftDisplayName", "draftAssetStatus", "textureSha256", "textureBytes",
                    "hostMaterialKey", "physicsCanonicalSha256", "quantity", "currencyId",
                    "amountMinor", "baseMaterialKey", "baseMaterialCount", "deliveryMode",
                    "claimantUuid"}) {
                assertTrue(termsJson.contains("\"" + key + "\""), "missing category key " + key);
            }

            OrderQuoteService.OrderResult confirmed = svc.confirmOrder(c,
                    new OrderQuoteService.ConfirmOrderCommand("o1", "q1", BlocksDbTestSupport.UUID1,
                            "sub-1", q.termsFingerprint(), "block.register", "dep1", 1L, 1100L));
            assertFalse(confirmed.replayed());
            assertEquals("CREATED", confirmed.status().name());
            String immutable = queryString(c,
                    "SELECT immutable_terms_json FROM block_orders WHERE order_id = 'o1'");
            assertEquals(termsJson, immutable, "terms must be copied byte-for-byte");
            assertEquals("o1", queryString(c,
                    "SELECT consumed_order_id FROM block_quotes WHERE quote_id = 'q1'"));
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM block_order_events WHERE order_id = 'o1' AND to_status = 'CREATED'"));

            // Idempotent replay on full match; conflict on any difference.
            OrderQuoteService.OrderResult replay = svc.confirmOrder(c,
                    new OrderQuoteService.ConfirmOrderCommand("o-other", "q1", BlocksDbTestSupport.UUID1,
                            "sub-1", q.termsFingerprint(), "block.register", "dep1", 1L, 1200L));
            assertTrue(replay.replayed());
            assertEquals("o1", replay.orderId());
            assertEquals(1L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM block_orders"));
            OrderRejectedException conflict = assertThrows(OrderRejectedException.class, () ->
                    svc.confirmOrder(c, new OrderQuoteService.ConfirmOrderCommand("o2", "q1",
                            BlocksDbTestSupport.UUID1, "sub-1", "f".repeat(64), "block.register",
                            "dep1", 1L, 1200L)));
            assertEquals(CustomBlockErrorCode.IDEMPOTENCY_CONFLICT, conflict.errorCode());
        }
    }

    @Test
    void requoteOnChangePaidCatalogClosedAndSelfPurchase() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            insertDraftReady(c, "draft-1", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, null);
            OrderQuoteService svc = new OrderQuoteService(SCRIPT_POLICY);
            OrderQuoteService.QuoteResult q = quote(c, svc, "q1", BlockOrderKind.REGISTER_PAID,
                    BlocksDbTestSupport.UUID1, "draft-1", "def-new-2");
            BlocksDbTestSupport.exec(c, "UPDATE block_drafts SET display_name = 'changed'");
            OrderRejectedException requote = assertThrows(OrderRejectedException.class, () ->
                    svc.confirmOrder(c, new OrderQuoteService.ConfirmOrderCommand("o1", "q1",
                            BlocksDbTestSupport.UUID1, "sub-1", q.termsFingerprint(), "block.register",
                            "dep1", 1L, 1100L)));
            assertEquals(CustomBlockErrorCode.DRAFT_REVISION_CONFLICT, requote.errorCode());
            assertEquals("REQUOTE_REQUIRED", requote.detail());
            assertNull(queryString(c, "SELECT consumed_order_id FROM block_quotes WHERE quote_id = 'q1'"));
            assertEquals(0L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM block_orders"));

            OrderRejectedException paid = assertThrows(OrderRejectedException.class, () ->
                    quote(c, svc, "qpaid", BlockOrderKind.CATALOG_BUY_PAID,
                            BlocksDbTestSupport.UUID2, null, "def-whatever"));
            assertEquals(CustomBlockErrorCode.FORBIDDEN, paid.errorCode());
            assertEquals("PAID_CATALOG_HOLD_DISABLED_UNPROVED", paid.detail());

            // Self-purchase and role branches on a public free def.
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_B, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-free", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_B, "PUBLIC", 0L, 3L);
            OrderRejectedException self = assertThrows(OrderRejectedException.class, () ->
                    quote(c, svc, "qself", BlockOrderKind.CATALOG_BUY_FREE,
                            BlocksDbTestSupport.UUID1, null, "def-free"));
            assertEquals(CustomBlockErrorCode.FORBIDDEN, self.errorCode());
            assertEquals("SELF_PURCHASE_USE_MASS_PRODUCE", self.detail());

            OrderQuoteService.QuoteResult free = quote(c, svc, "qfree", BlockOrderKind.CATALOG_BUY_FREE,
                    BlocksDbTestSupport.UUID2, null, "def-free");
            assertEquals(0L, free.amountMinor());
            assertEquals(64, free.quantity());
            OrderQuoteService.QuoteResult material = quote(c, svc, "qmat",
                    BlockOrderKind.MASS_PRODUCE_MATERIAL, BlocksDbTestSupport.UUID1, null, "def-free");
            assertEquals("minecraft:cobblestone", material.baseMaterialKey());
            assertEquals(64, material.baseMaterialCount());
            assertEquals(0L, material.amountMinor());
        }
    }

    // ------------------------------------------------------------- SINK classes

    @Test
    void sinkClass1MassCoinPaidPending() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            AtomicReference<SinkSettlementService.SinkResult> sinkResult =
                    new AtomicReference<>(SinkSettlementService.SinkResult.ok("core-op-1"));
            SinkSettlementService sink = new SinkSettlementService(
                    gate,
                    req -> CompletableFuture.completedFuture(sinkResult.get()),
                    (key, buyer, amount, reason, dep, epoch) ->
                            new SinkSettlementService.CoreEvidence(true, 1L, true),
                    null);
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.MASS_PRODUCE_COIN,
                    BlocksDbTestSupport.UUID1, null, "def-coin");

            SinkSettlementService.PrepareResult prepared = prepareSink(c, sink, "o1", "o1");
            String expectedHash = CoreSchemaVerifier.computeExpectedCorePayloadHash(
                    "fugu-blocks:sink:o1", BlocksDbTestSupport.UUID1, 10_000L, "block.mass_produce_coin");
            assertEquals(expectedHash, prepared.expectedCorePayloadHash());
            assertEquals(expectedHash, queryString(c,
                    "SELECT expected_core_payload_hash FROM block_orders WHERE order_id = 'o1'"));

            EffectLaunchPermit permit = grantSinkPermit(gate, "pay:o1:1:ao1", "ao1");
            SinkSettlementService.SettlementOutcome outcome =
                    sink.settle(c, settleCommand("o1", "o1", permit, gate.haltEpoch()));
            assertEquals(SinkSettlementService.Classification.CLASS1_REAL_SUCCESS, outcome.classification());
            assertEquals("PAID_PENDING_DELIVERY", outcome.orderStatusAfter());
            assertEquals("PAID_PENDING_DELIVERY",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));
            assertEquals("core-op-1",
                    queryString(c, "SELECT core_operation_id FROM block_orders WHERE order_id = 'o1'"));
            assertEquals(ShortFenceGate.STATE_AWAITING, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-sink-o1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-long-o1'"));
        }
    }

    @Test
    void sinkClass0UnreadableHaltsAndConfirmsNothing() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            SinkSettlementService sink = new SinkSettlementService(
                    gate,
                    req -> CompletableFuture.completedFuture(SinkSettlementService.SinkResult.ok("core-op-1")),
                    (key, buyer, amount, reason, dep, epoch) -> SinkSettlementService.CoreEvidence.unreadable(),
                    null);
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.MASS_PRODUCE_COIN,
                    BlocksDbTestSupport.UUID1, null, "def-coin");
            prepareSink(c, sink, "o1", "o1");
            EffectLaunchPermit permit = grantSinkPermit(gate, "pay:o1:1:ao1", "ao1");
            SinkSettlementService.SettlementOutcome outcome =
                    sink.settle(c, settleCommand("o1", "o1", permit, gate.haltEpoch()));
            assertEquals(SinkSettlementService.Classification.CLASS0_UNREADABLE_HALT, outcome.classification());
            assertTrue(gate.isHalted());
            assertEquals("SINK_SUBMITTING",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-sink-o1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-long-o1'"));
            assertNull(queryString(c, "SELECT core_operation_id FROM block_orders WHERE order_id = 'o1'"));

            // Pure classification: unreadable beats even an otherwise perfect class 1.
            SinkSettlementService.ClassificationInputs perfectExceptGateway =
                    new SinkSettlementService.ClassificationInputs(
                            true, GatewayDiskProbeState.UNREADABLE_UNKNOWN,
                            SinkSettlementService.SinkResult.ok("op-1"), true, false, 1L,
                            true, true, true, true);
            assertEquals(SinkSettlementService.Classification.CLASS0_UNREADABLE_HALT,
                    SinkSettlementService.classify(perfectExceptGateway));
        }
    }

    @Test
    void sinkClass2SharedThenOrphanTermination() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_C, "UPLOADED_REFERENCED", 1L, 2L);
            // REGISTER scenario: no block_defs row references the sha yet, so
            // the last class-2 reference must become RETAINED_ORPHAN (design 3.2).
            insertDraftReady(c, "draft-a", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_C, null);
            insertDraftReady(c, "draft-b", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_C, null);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            SinkSettlementService sink = new SinkSettlementService(
                    gate,
                    req -> CompletableFuture.completedFuture(
                            SinkSettlementService.SinkResult.error(FuguErrorCode.VALIDATION_FAILED)),
                    (key, buyer, amount, reason, dep, epoch) ->
                            new SinkSettlementService.CoreEvidence(true, 0L, false),
                    null);
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.REGISTER_PAID,
                    BlocksDbTestSupport.UUID1, "draft-a", "def-reg-a");
            quoteAndConfirm(c, quotes, "q2", "o2", "sub-2", BlockOrderKind.REGISTER_PAID,
                    BlocksDbTestSupport.UUID1, "draft-b", "def-reg-b");
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO world_asset_uses VALUES ('o1', ?, 'PUT_CONFIRMED')", BlocksDbTestSupport.SHA_C);
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO world_asset_uses VALUES ('o2', ?, 'PUT_CONFIRMED')", BlocksDbTestSupport.SHA_C);

            settleClass2(c, sink, gate, "o1");
            assertEquals("FAILED_PRE_SETTLEMENT",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));
            assertEquals("RELEASED_POST_PUT_SHARED", queryString(c,
                    "SELECT phase FROM world_asset_uses WHERE order_id = 'o1'"));
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT ref_count FROM world_texture_assets WHERE sha256 = ?", BlocksDbTestSupport.SHA_C));
            assertEquals("UPLOADED_REFERENCED", queryString(c,
                    "SELECT asset_status FROM world_texture_assets WHERE sha256 = ?", BlocksDbTestSupport.SHA_C));
            assertEquals(ShortFenceGate.STATE_RELEASED, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-long-o1'"));

            settleClass2(c, sink, gate, "o2");
            assertEquals("RETAINED_ORPHAN", queryString(c,
                    "SELECT phase FROM world_asset_uses WHERE order_id = 'o2'"));
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT ref_count FROM world_texture_assets WHERE sha256 = ?", BlocksDbTestSupport.SHA_C));
            assertEquals("ORPHAN_UNRECLAIMED", queryString(c,
                    "SELECT asset_status FROM world_texture_assets WHERE sha256 = ?", BlocksDbTestSupport.SHA_C));
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT ever_put_submitted FROM world_texture_assets WHERE sha256 = ?",
                    BlocksDbTestSupport.SHA_C));
        }
    }

    private static void settleClass2(
            Connection c, SinkSettlementService sink, RuntimeExecutionGate gate, String orderId)
            throws Exception {
        prepareSink(c, sink, orderId, orderId);
        EffectLaunchPermit permit = grantSinkPermit(gate, "pay:" + orderId + ":1:a" + orderId, "a" + orderId);
        SinkSettlementService.SettlementOutcome outcome =
                sink.settle(c, settleCommand(orderId, orderId, permit, gate.haltEpoch()));
        assertEquals(SinkSettlementService.Classification.CLASS2_PRE_REJECT_PROVED, outcome.classification());
    }

    @Test
    void sinkClass3aKeepsActiveFences() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            SinkSettlementService.SinkResult replayResult = new SinkSettlementService.SinkResult(
                    FuguErrorCode.OK, Optional.of("core-op-9"), Optional.of(OperationStatus.COMMITTED), true);
            SinkSettlementService sink = new SinkSettlementService(
                    gate,
                    req -> CompletableFuture.completedFuture(replayResult),
                    (key, buyer, amount, reason, dep, epoch) ->
                            new SinkSettlementService.CoreEvidence(true, 1L, true),
                    null);
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.MASS_PRODUCE_COIN,
                    BlocksDbTestSupport.UUID1, null, "def-coin");
            prepareSink(c, sink, "o1", "o1");
            EffectLaunchPermit permit = grantSinkPermit(gate, "pay:o1:1:ao1", "ao1");
            SinkSettlementService.SettlementOutcome outcome =
                    sink.settle(c, settleCommand("o1", "o1", permit, gate.haltEpoch()));
            assertEquals(SinkSettlementService.Classification.CLASS3A_COMMIT_UNKNOWN, outcome.classification());
            assertEquals("COMMIT_UNKNOWN",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-sink-o1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-long-o1'"));
        }
    }

    @Test
    void sinkClass1RegisterCreatesDefinitionViaPort() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "RESERVED_UNSENT", 0L, 1L);
            insertDraftReady(c, "draft-1", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, null);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            SinkSettlementService sink = new SinkSettlementService(
                    gate,
                    req -> CompletableFuture.completedFuture(SinkSettlementService.SinkResult.ok("core-op-reg")),
                    (key, buyer, amount, reason, dep, epoch) ->
                            new SinkSettlementService.CoreEvidence(true, 1L, true),
                    (conn, ctx) -> {
                        BlocksDbTestSupport.exec(conn,
                                "INSERT INTO block_defs(block_def_id, creator_uuid, display_name,"
                                        + " resolution_edge, texture_sha256, host_material_key,"
                                        + " base_craft_material_key, physics_json, visibility,"
                                        + " lifecycle_state, deleted_actor_kind, deleted_boundary_id,"
                                        + " public_price_minor, has_script, revision, content_rev,"
                                        + " created_epoch_sec, updated_epoch_sec) VALUES (?, ?, 'draft-name',"
                                        + " 16, ?, 'minecraft:stone', 'minecraft:cobblestone', '{}', 'PRIVATE',"
                                        + " 'ACTIVE', NULL, NULL, 20000, 0, 0, 1, 1100, 1100)",
                                ctx.targetBlockDefId(), ctx.buyerUuid(), ctx.textureSha256());
                        BlocksDbTestSupport.exec(conn,
                                "UPDATE world_asset_uses SET phase = 'BOUND_ACTIVE' WHERE order_id = ?",
                                ctx.orderId());
                    });
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.REGISTER_PAID,
                    BlocksDbTestSupport.UUID1, "draft-1", "def-reg-1");
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO world_asset_uses VALUES ('o1', ?, 'PUT_CONFIRMED')", BlocksDbTestSupport.SHA_A);
            prepareSink(c, sink, "o1", "o1");
            EffectLaunchPermit permit = grantSinkPermit(gate, "pay:o1:1:ao1", "ao1");
            SinkSettlementService.SettlementOutcome outcome =
                    sink.settle(c, settleCommand("o1", "o1", permit, gate.haltEpoch()));
            assertEquals(SinkSettlementService.Classification.CLASS1_REAL_SUCCESS, outcome.classification());
            assertEquals("ACTIVE", queryString(c,
                    "SELECT lifecycle_state FROM block_defs WHERE block_def_id = 'def-reg-1'"));
            assertEquals("BOUND_ACTIVE", queryString(c,
                    "SELECT phase FROM world_asset_uses WHERE order_id = 'o1'"));
        }
    }

    // ------------------------------------------------------------ delivery grant

    private DeliveryGrantService.BeginCommand grantBegin(String orderId, String attemptId, long nowMs) {
        return new DeliveryGrantService.BeginCommand(
                attemptId, "asset:" + attemptId, "fence-grant-" + attemptId, orderId,
                BlocksDbTestSupport.UUID1, DeliveryGrantService.OP_GRANT, "session-1",
                "nonce-" + attemptId, "receipt-" + attemptId, "e".repeat(64),
                "{}", "{}", PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS,
                2L, 2000L, nowMs, true);
    }

    @Test
    void grantPreparedNoEffectRestoresPaidPendingAndBurnsGeneration() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            massCoinPaidOrder(db, gate, "o1");
            DeliveryGrantService delivery = new DeliveryGrantService(gate);

            DeliveryGrantService.BeginResult begin = db.inImmediateTransaction(conn ->
                    delivery.beginAttempt(conn, grantBegin("o1", "att-1", 2_000_000L)));
            assertEquals(1L, begin.reservedGen());
            assertEquals("DELIVERING", queryString(c,
                    "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));

            DeliveryGrantService.NoEffectResult closed = db.inImmediateTransaction(conn ->
                    delivery.closeNoEffectPrepared(conn, new DeliveryGrantService.NoEffectCommand(
                            "o1", "att-1", "asset:att-1", "fence-grant-att-1", BlocksDbTestSupport.UUID1,
                            DeliveryGrantService.OP_GRANT,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, true, 2100L, 2_100_000L)));
            assertEquals("PAID_PENDING_DELIVERY", closed.orderStatusAfter());
            assertEquals("NO_EFFECT", queryString(c,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = 'att-1'"));
            assertEquals("NO_EFFECT", queryString(c,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE attempt_ref_id = 'att-1'"));
            assertEquals("PAID_PENDING_DELIVERY",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));
            assertNull(queryString(c,
                    "SELECT delivery_attempt_id FROM block_orders WHERE order_id = 'o1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-long-o1'"),
                    "long-term claim right must survive GRANT NO_EFFECT");
            assertEquals(ShortFenceGate.STATE_AWAITING, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-grant-att-1'"));

            // Re-claim uses a fresh attempt and the next (non-reused) generation.
            DeliveryGrantService.BeginResult second = db.inImmediateTransaction(conn ->
                    delivery.beginAttempt(conn, grantBegin("o1", "att-2", 2_200_000L)));
            assertEquals(2L, second.reservedGen());
        }
    }

    @Test
    void grantNoEffectRefusedAfterHaltObservationOnly() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            massCoinPaidOrder(db, gate, "o1");
            DeliveryGrantService delivery = new DeliveryGrantService(gate);
            db.inImmediateTransaction(conn -> delivery.beginAttempt(conn, grantBegin("o1", "att-1", 2_000_000L)));

            gate.triggerHalt("test-halt");
            assertThrows(IllegalStateException.class, () ->
                    db.inImmediateTransaction(conn -> delivery.closeNoEffectPrepared(conn,
                            new DeliveryGrantService.NoEffectCommand(
                                    "o1", "att-1", "asset:att-1", "fence-grant-att-1",
                                    BlocksDbTestSupport.UUID1, DeliveryGrantService.OP_GRANT,
                                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, true,
                                    2100L, 2_100_000L))));
            assertEquals("PREPARED", queryString(c,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = 'att-1'"));
            assertEquals("DELIVERING",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));

            DeliveryGrantService.HaltObservation observation = delivery.observeAfterHalt(
                    c, BlocksDbTestSupport.UUID1, PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS);
            assertEquals(PlayerDatProbeEvaluation.Disposition.READONLY_OBSERVATION_ONLY,
                    observation.disposition());
            assertEquals(0L, observation.minCommittedGen());
            // Observation changed nothing.
            assertEquals("PREPARED", queryString(c,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = 'att-1'"));
        }
    }

    @Test
    void freePurchaseSettlesToPaidPendingWithLongRight() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_B, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-free", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_B, "PUBLIC", 0L, 3L);
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.CATALOG_BUY_FREE,
                    BlocksDbTestSupport.UUID2, null, "def-free");
            DeliveryGrantService delivery = new DeliveryGrantService(new RuntimeExecutionGate());
            db.inImmediateTransaction(conn -> {
                delivery.confirmFreePurchase(conn, new DeliveryGrantService.FreePurchaseCommand(
                        "o1", BlocksDbTestSupport.UUID2, "fence-free-short", "fence-free-long",
                        "free:o1:a1", 1L, true, false, 1500L));
                return null;
            });
            assertEquals("PAID_PENDING_DELIVERY",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));
            assertEquals(ShortFenceGate.STATE_AWAITING, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-free-short'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-free-long'"),
                    "free purchase keeps the long claim right for GRANT");
        }
    }

    @Test
    void debitPreparedNoEffectCancelsPreSettlement() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.MASS_PRODUCE_MATERIAL,
                    BlocksDbTestSupport.UUID1, null, "def-coin");
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            DeliveryGrantService delivery = new DeliveryGrantService(gate);
            db.inImmediateTransaction(conn -> delivery.beginAttempt(conn,
                    new DeliveryGrantService.BeginCommand(
                            "att-d1", "asset:att-d1", "fence-debit-att-d1", "o1",
                            BlocksDbTestSupport.UUID1, DeliveryGrantService.OP_DEBIT, "session-1",
                            "nonce-d1", "receipt-d1", "e".repeat(64), "{}", "{}",
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, 1L, 2000L, 2_000_000L, true)));
            assertEquals("MATERIAL_DEBITING",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));

            DeliveryGrantService.NoEffectResult closed = db.inImmediateTransaction(conn ->
                    delivery.closeNoEffectPrepared(conn, new DeliveryGrantService.NoEffectCommand(
                            "o1", "att-d1", "asset:att-d1", "fence-debit-att-d1",
                            BlocksDbTestSupport.UUID1, DeliveryGrantService.OP_DEBIT,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, true, 2100L, 2_100_000L)));
            assertEquals("CANCELLED_PRE_SETTLEMENT", closed.orderStatusAfter());
            assertEquals(ShortFenceGate.STATE_RELEASED, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-debit-att-d1-long'"),
                    "DEBIT NO_EFFECT releases the long fence taken at BEGIN");
            assertNull(queryString(c,
                    "SELECT material_attempt_id FROM block_orders WHERE order_id = 'o1'"));
        }
    }

    // ------------------------------------------------- Fix-3 additions

    @Test
    void scriptPolicyPortIsMandatoryInQuoteAndDraftServices() {
        assertThrows(NullPointerException.class, () -> new OrderQuoteService(null));
        assertThrows(NullPointerException.class, () -> new DraftLifecycleService(null));
    }

    @Test
    void sinkDispatchRejectsNullTimeoutAndPermit() throws Exception {
        RuntimeExecutionGate gate = new RuntimeExecutionGate();
        SinkSettlementService sink = new SinkSettlementService(
                gate,
                req -> CompletableFuture.completedFuture(SinkSettlementService.SinkResult.ok("op-1")),
                (key, buyer, amount, reason, dep, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 1L, true),
                null);
        EffectLaunchPermit permit = grantSinkPermit(gate, "pay:o1:1:a1", "a1");
        var request = new SinkSettlementService.SinkChargeRequest(
                "fugu-blocks:sink:o1", BlocksDbTestSupport.UUID1, 10_000L,
                "block.mass_produce_coin", "dep1", 1L);
        assertThrows(NullPointerException.class, () -> sink.dispatch(
                new SinkSettlementService.DispatchCommand(permit, gate.haltEpoch(), request, null)));
        assertThrows(NullPointerException.class, () -> sink.dispatch(
                new SinkSettlementService.DispatchCommand(null, gate.haltEpoch(), request, Duration.ofSeconds(1))));
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            assertThrows(NullPointerException.class, () -> sink.settle(c,
                    new SinkSettlementService.SettleCommand(
                            "o1", "f", "b", "a", 1L, "fugu-blocks:sink:o1", "block.mass_produce_coin",
                            "dep1", 1L, GatewayDiskProbeState.PRESENT_VERIFIED, true, permit,
                            gate.haltEpoch(), null, 1000L)));
            assertThrows(NullPointerException.class, () -> sink.classifyAndFinalize(c,
                    new SinkSettlementService.FinalizeCommand(
                            "o1", "f", "b", "a", 1L, "fugu-blocks:sink:o1", "block.mass_produce_coin",
                            "dep1", 1L, GatewayDiskProbeState.PRESENT_VERIFIED, true, null, 1000L)));
        }
    }

    @Test
    void abortBeforeHandoffWithUnreadableGatewayHaltsAndConfirmsNothing() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            SinkSettlementService sink = new SinkSettlementService(
                    gate,
                    req -> CompletableFuture.completedFuture(SinkSettlementService.SinkResult.ok("core-op-1")),
                    (key, buyer, amount, reason, dep, epoch) ->
                            new SinkSettlementService.CoreEvidence(true, 0L, false),
                    null);
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.MASS_PRODUCE_COIN,
                    BlocksDbTestSupport.UUID1, null, "def-coin");
            prepareSink(c, sink, "o1", "o1");
            EffectLaunchPermit permit = grantSinkPermit(gate, "pay:o1:1:ao1", "ao1");
            // Real observed unreadable Gateway: Classification 0 head gate must
            // halt before any FAILED_PRE_SETTLEMENT / world-use closure.
            SinkSettlementService.SettlementOutcome outcome = sink.abortBeforeHandoff(c,
                    new SinkSettlementService.AbortCommand(
                            "o1", "fence-sink-o1", "pay:o1:1:ao1", "ao1", 1L,
                            "fugu-blocks:sink:o1", "block.mass_produce_coin", "dep1", 1L,
                            permit, 1060L, GatewayDiskProbeState.UNREADABLE_UNKNOWN, true));
            assertEquals(SinkSettlementService.Classification.CLASS0_UNREADABLE_HALT, outcome.classification());
            assertTrue(gate.isHalted());
            assertEquals("SINK_SUBMITTING",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-sink-o1'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE, queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-long-o1'"));
        }
    }

    @Test
    void abortBeforeHandoffClass2OnlyWithProvedReadableEvidence() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            SinkSettlementService sink = new SinkSettlementService(
                    gate,
                    req -> CompletableFuture.completedFuture(SinkSettlementService.SinkResult.ok("core-op-1")),
                    (key, buyer, amount, reason, dep, epoch) ->
                            new SinkSettlementService.CoreEvidence(true, 0L, false),
                    null);
            OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
            quoteAndConfirm(c, quotes, "q1", "o1", "sub-1", BlockOrderKind.MASS_PRODUCE_COIN,
                    BlocksDbTestSupport.UUID1, null, "def-coin");
            prepareSink(c, sink, "o1", "o1");
            EffectLaunchPermit permit = grantSinkPermit(gate, "pay:o1:1:ao1", "ao1");
            SinkSettlementService.SettlementOutcome outcome = sink.abortBeforeHandoff(c,
                    new SinkSettlementService.AbortCommand(
                            "o1", "fence-sink-o1", "pay:o1:1:ao1", "ao1", 1L,
                            "fugu-blocks:sink:o1", "block.mass_produce_coin", "dep1", 1L,
                            permit, 1060L, GatewayDiskProbeState.PRESENT_VERIFIED, true));
            assertEquals(SinkSettlementService.Classification.CLASS2_PRE_REJECT_PROVED, outcome.classification());
            assertEquals("FAILED_PRE_SETTLEMENT",
                    queryString(c, "SELECT order_status FROM block_orders WHERE order_id = 'o1'"));
            assertFalse(gate.isHalted());
        }
    }

    @Test
    void deliveryGrantRejectsBoundaryAndActionMismatch() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            insertDef(c, "def-coin", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, "PRIVATE", 20000L, 0L);
            RuntimeExecutionGate gate = new RuntimeExecutionGate();
            massCoinPaidOrder(db, gate, "o1");
            DeliveryGrantService delivery = new DeliveryGrantService(gate);
            db.inImmediateTransaction(conn -> delivery.beginAttempt(conn, grantBegin("o1", "att-1", 2_000_000L)));

            // NO_EFFECT with a foreign boundary: refused, attempt untouched.
            OrderRejectedException badBoundary = assertThrows(OrderRejectedException.class, () ->
                    db.inImmediateTransaction(conn -> delivery.closeNoEffectPrepared(conn,
                            new DeliveryGrantService.NoEffectCommand(
                                    "o1", "att-1", "asset:foreign", "fence-grant-att-1",
                                    BlocksDbTestSupport.UUID1, DeliveryGrantService.OP_GRANT,
                                    PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, true,
                                    2100L, 2_100_000L))));
            assertEquals(CustomBlockErrorCode.INVALID_ARGUMENT, badBoundary.errorCode());
            assertEquals("PREPARED", queryString(c,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = 'att-1'"));

            // UNKNOWN with the wrong action: refused.
            OrderRejectedException badAction = assertThrows(OrderRejectedException.class, () ->
                    db.inImmediateTransaction(conn -> {
                        delivery.markUnknownAttempt(conn,
                                new DeliveryGrantService.UnknownCommand(
                                        "o1", "att-1", "asset:att-1", BlocksDbTestSupport.UUID1,
                                        DeliveryGrantService.OP_DEBIT, "reason", 2100L, 2_100_000L));
                        return null;
                    }));
            assertEquals(CustomBlockErrorCode.INVALID_ARGUMENT, badAction.errorCode());
            assertEquals("PREPARED", queryString(c,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = 'att-1'"));

            // PROVE with a foreign boundary after SUBMITTED: refused, stays SUBMITTED.
            db.inImmediateTransaction(conn -> {
                delivery.submitAttempt(conn, "att-1", 2_050_000L);
                return null;
            });
            OrderRejectedException badProve = assertThrows(OrderRejectedException.class, () ->
                    db.inImmediateTransaction(conn -> {
                        delivery.proveAttempt(conn,
                                new DeliveryGrantService.ProveCommand(
                                        "att-1", "asset:foreign", "fence-grant-att-1", "o1",
                                        BlocksDbTestSupport.UUID1, DeliveryGrantService.OP_GRANT,
                                        "{}", "e".repeat(64), 2200L, 2_200_000L));
                        return null;
                    }));
            assertEquals(CustomBlockErrorCode.INVALID_ARGUMENT, badProve.errorCode());
            assertEquals("SUBMITTED", queryString(c,
                    "SELECT phase FROM asset_attempts WHERE attempt_id = 'att-1'"));
        }
    }
}
