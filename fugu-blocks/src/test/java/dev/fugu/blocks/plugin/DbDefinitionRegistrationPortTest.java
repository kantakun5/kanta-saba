package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.blocks.order.OrderQuoteService;
import dev.fugu.blocks.order.ScriptPolicyPort;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.blocks.vm.BlockScriptPolicyValidator;
import dev.fugu.contracts.blocks.BlockOrderKind;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * DbDefinitionRegistrationPort term re-verification (Fix-3 item 5): the
 * frozen immutable quote terms are re-checked against the live draft row
 * (display name, physics/materials, script, revisions, price terms) before
 * anything is registered; any drift aborts with no definition written.
 */
class DbDefinitionRegistrationPortTest {
    @TempDir
    Path tempDir;

    private static final String PHYSICS_JSON =
            "{\"hostMaterialKey\":\"minecraft:stone\",\"baseCraftMaterialKey\":\"minecraft:cobblestone\"}";
    private static final ScriptPolicyPort SCRIPT_POLICY =
            FuguBlocksRuntime.scriptPolicyPort(new BlockScriptPolicyValidator());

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

    private static void insertReadyDraft(Connection c) throws SQLException {
        BlocksDbTestSupport.exec(c,
                "INSERT INTO block_drafts(draft_id, owner_uuid, display_name, display_rev,"
                        + " processing_gen, active_request_id, resolution_edge, physics_json,"
                        + " current_sha256, current_texture_ast_json, script_json, status,"
                        + " history_json, unique_sha_count, created_epoch_sec, expires_epoch_sec,"
                        + " updated_epoch_sec) VALUES (?, ?, 'draft-name', 0, 0, NULL, 16, ?, ?,"
                        + " '{\"faces\":[]}', NULL, 'ready', '[]', 1, 100, 999999, 100)",
                "draft-1", BlocksDbTestSupport.UUID1, PHYSICS_JSON, BlocksDbTestSupport.SHA_A);
        BlocksDbTestSupport.exec(c,
                "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                        + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                        + " VALUES ('draft-1', ?, 10, 999999, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                BlocksDbTestSupport.SHA_A);
    }

    /** Quote+confirm one REGISTER_PAID order; returns its immutable terms JSON. */
    private static String quoteAndConfirm(Connection c) throws SQLException {
        OrderQuoteService quotes = new OrderQuoteService(SCRIPT_POLICY);
        var q = quotes.createQuote(c, new OrderQuoteService.CreateQuoteCommand(
                "q1", BlocksDbTestSupport.UUID1, BlockOrderKind.REGISTER_PAID,
                "draft-1", "def-reg-1", 2000L, 1000L));
        quotes.confirmOrder(c, new OrderQuoteService.ConfirmOrderCommand(
                "o1", "q1", BlocksDbTestSupport.UUID1, "sub-1", q.termsFingerprint(),
                "block.register_paid", "dep1", 1L, 1100L));
        BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
        BlocksDbTestSupport.exec(c,
                "INSERT INTO world_asset_uses VALUES ('o1', ?, 'PUT_CONFIRMED')",
                BlocksDbTestSupport.SHA_A);
        return queryString(c, "SELECT immutable_terms_json FROM block_orders WHERE order_id = 'o1'");
    }

    private SinkSettlementService.RegistrationContext context(String termsJson) {
        return new SinkSettlementService.RegistrationContext(
                "o1", "def-reg-1", BlocksDbTestSupport.UUID1, "draft-1",
                termsJson, BlocksDbTestSupport.SHA_A);
    }

    @Test
    void registersFromFrozenTermsWhenDraftMatches() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            insertReadyDraft(c);
            String termsJson = quoteAndConfirm(c);
            var port = new DbDefinitionRegistrationPort(
                    new DraftLifecycleService(SCRIPT_POLICY), () -> 1_100_000L);
            port.registerFromPaidOrder(c, context(termsJson));
            assertEquals("PRIVATE",
                    queryString(c, "SELECT visibility FROM block_defs WHERE block_def_id = 'def-reg-1'"));
            assertEquals("20000", queryString(c,
                    "SELECT public_price_minor FROM block_defs WHERE block_def_id = 'def-reg-1'"),
                    "price comes from the frozen terms default, not a hardcoded 0");
            assertEquals("BOUND_ACTIVE", queryString(c,
                    "SELECT phase FROM world_asset_uses WHERE order_id = 'o1'"));
        }
    }

    @Test
    void rejectsDraftDisplayNameDriftAfterConfirm() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            insertReadyDraft(c);
            String termsJson = quoteAndConfirm(c);
            BlocksDbTestSupport.exec(c, "UPDATE block_drafts SET display_name = 'tampered'");
            var port = new DbDefinitionRegistrationPort(
                    new DraftLifecycleService(SCRIPT_POLICY), () -> 1_100_000L);
            assertThrows(SQLException.class, () -> port.registerFromPaidOrder(c, context(termsJson)));
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM block_defs WHERE block_def_id = 'def-reg-1'"),
                    "drifted registration writes no definition");
        }
    }

    @Test
    void rejectsPhysicsDriftAfterConfirm() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            insertReadyDraft(c);
            String termsJson = quoteAndConfirm(c);
            BlocksDbTestSupport.exec(c,
                    "UPDATE block_drafts SET physics_json = ?",
                    "{\"hostMaterialKey\":\"minecraft:dirt\",\"baseCraftMaterialKey\":\"minecraft:cobblestone\"}");
            var port = new DbDefinitionRegistrationPort(
                    new DraftLifecycleService(SCRIPT_POLICY), () -> 1_100_000L);
            assertThrows(SQLException.class, () -> port.registerFromPaidOrder(c, context(termsJson)));
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM block_defs WHERE block_def_id = 'def-reg-1'"));
        }
    }

    private void assertRegistrationRejected(String mutationSql, long nowMs) throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            insertReadyDraft(c);
            String termsJson = quoteAndConfirm(c);
            if (mutationSql != null) {
                BlocksDbTestSupport.exec(c, mutationSql);
            }
            var port = new DbDefinitionRegistrationPort(
                    new DraftLifecycleService(SCRIPT_POLICY), () -> nowMs);
            assertThrows(SQLException.class, () -> port.registerFromPaidOrder(c, context(termsJson)));
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM block_defs WHERE block_def_id = 'def-reg-1'"),
                    "drifted registration writes no definition");
        }
    }

    @Test
    void rejectsDraftExpiryDriftAfterConfirm() throws Exception {
        assertRegistrationRejected(
                "UPDATE block_drafts SET expires_epoch_sec = 999998", 1_100_000L);
    }

    @Test
    void rejectsDraftExpiredAtSettlementTime() throws Exception {
        // draftExpiresEpochSec (999999) equals the frozen term but is no
        // longer > nowSec at settlement: equality alone must not rescue it.
        assertRegistrationRejected(null, 999_999_000L);
    }

    @Test
    void rejectsDraftAssetStatusDriftAfterConfirm() throws Exception {
        assertRegistrationRejected(
                "UPDATE draft_assets SET status = 'RELEASED' WHERE draft_id = 'draft-1'",
                1_100_000L);
    }

    @Test
    void rejectsDraftAssetDeletePhaseDriftAfterConfirm() throws Exception {
        assertRegistrationRejected(
                "UPDATE draft_assets SET delete_phase = 'SUBMITTED' WHERE draft_id = 'draft-1'",
                1_100_000L);
    }

    @Test
    void rejectsTextureBytesDriftAfterConfirm() throws Exception {
        assertRegistrationRejected(
                "UPDATE draft_assets SET bytes = 11 WHERE draft_id = 'draft-1'",
                1_100_000L);
    }

    @Test
    void rejectsDraftAssetGatewayExpiryAfterConfirm() throws Exception {
        assertRegistrationRejected(
                "UPDATE draft_assets SET gateway_expires_epoch_sec = 1100"
                        + " WHERE draft_id = 'draft-1'",
                1_100_000L);
    }
}
