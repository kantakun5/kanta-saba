package dev.fugu.blocks.harness.p2.contract;

import dev.fugu.blocks.db.BlocksDatabase;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Shared row fixtures for the isolated contract DBs (blind copy of test-support shapes). */
final class DbFixtures {
    private DbFixtures() {}

    static final String UUID1 = "123e4567-e89b-42d3-a456-426614174000";
    static final String UUID2 = "123e4567-e89b-42d3-a456-426614174001";
    static final String WORLD1 = "223e4567-e89b-42d3-a456-426614174000";
    static final String SHA_A = "a".repeat(64);
    static final String SHA_B = "b".repeat(64);
    static final String SHA_C = "c".repeat(64);
    static final String SHA_D = "d".repeat(64);
    static final String WORLD_KEY = "minecraft:overworld";

    static BlocksDatabase openFresh(Path dbPath) throws SQLException {
        BlocksDatabase db = BlocksDatabase.open(dbPath);
        db.initializeFreshSchema(System.currentTimeMillis());
        return db;
    }

    static void exec(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    static long count(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    static String queryString(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    static Long queryLong(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    static void insertTexture(Connection c, String sha, String status, long ever, long refCount)
            throws SQLException {
        exec(c, "INSERT INTO world_texture_assets(sha256, bytes, asset_status, ever_put_submitted,"
                + " observed_storage_gen, ref_count, created_epoch_sec) VALUES (?, 10, ?, ?, 0, ?, 100)",
                sha, status, ever, refCount);
    }

    static void insertBlockDef(Connection c, String defId) throws SQLException {
        insertBlockDef(c, defId, UUID1, SHA_A);
    }

    static void insertBlockDef(Connection c, String defId, String creator, String textureSha)
            throws SQLException {
        exec(c, "INSERT INTO block_defs(block_def_id, creator_uuid, display_name, resolution_edge,"
                + " texture_sha256, host_material_key, base_craft_material_key, physics_json, visibility,"
                + " lifecycle_state, deleted_actor_kind, deleted_boundary_id, public_price_minor,"
                + " has_script, revision, content_rev, created_epoch_sec, updated_epoch_sec)"
                + " VALUES (?, ?, 'name', 16, ?, 'minecraft:stone', 'minecraft:stone', '{}', 'PRIVATE',"
                + " 'ACTIVE', NULL, NULL, 0, 0, 0, 1, 100, 100)",
                defId, creator, textureSha);
    }

    static void insertDraft(Connection c, String draftId, String owner) throws SQLException {
        exec(c, "INSERT INTO block_drafts(draft_id, owner_uuid, display_name, display_rev, processing_gen,"
                + " active_request_id, resolution_edge, physics_json, current_sha256,"
                + " current_texture_ast_json, script_json, status, history_json, unique_sha_count,"
                + " created_epoch_sec, expires_epoch_sec, updated_epoch_sec)"
                + " VALUES (?, ?, 'draft', 0, 0, NULL, 16, '{}', NULL, NULL, NULL, 'created', '[]', 0, 100, 200, 100)",
                draftId, owner);
    }

    static void insertQuoteAndOrder(Connection c, String quoteId, String orderId, String targetDef)
            throws SQLException {
        insertQuoteAndOrder(c, quoteId, orderId, targetDef, UUID1, "CREATED");
    }

    static void insertQuoteAndOrder(
            Connection c, String quoteId, String orderId, String targetDef, String buyer, String orderStatus)
            throws SQLException {
        exec(c, "INSERT INTO block_quotes(quote_id, buyer_uuid, order_kind, target_block_def_id,"
                + " base_material_key, base_material_count, terms_json, terms_fingerprint,"
                + " expires_epoch_sec, consumed_order_id, created_epoch_sec)"
                + " VALUES (?, ?, 'REGISTER_PAID', ?, NULL, 0, '{}', ?, 9999, NULL, 100)",
                quoteId, buyer, targetDef, SHA_B);
        exec(c, "INSERT INTO block_orders(order_id, order_kind, order_status, buyer_uuid, seller_uuid,"
                + " block_def_id, draft_id, quote_id, submit_request_id, immutable_terms_json,"
                + " currency_id, currency_scale, reason_code, deployment_id, control_epoch, step_gen,"
                + " expected_revision, amount_minor, quantity, base_material_key, base_material_count,"
                + " terms_fingerprint, quote_expires_epoch_sec, sink_idempotency_key,"
                + " expected_core_payload_hash, hold_idempotency_key, capture_idempotency_key,"
                + " release_idempotency_key, core_operation_id, material_attempt_id, delivery_attempt_id,"
                + " terminal_reason, created_epoch_sec, updated_epoch_sec)"
                + " VALUES (?, 'REGISTER_PAID', ?, ?, NULL, ?, 'draft-1', ?, ?, '{}', 'fugu_coin', 2,"
                + " 'ok', 'dep1', 1, 0, 0, 150000, 16, NULL, 0, ?, 9999, NULL, NULL, NULL, NULL, NULL,"
                + " NULL, NULL, NULL, NULL, 100, 100)",
                orderId, orderStatus, buyer, targetDef, quoteId, "sub-" + orderId, SHA_B);
        exec(c, "UPDATE block_quotes SET consumed_order_id = ? WHERE quote_id = ?", orderId, quoteId);
    }

    static void insertIntent(Connection c, String intentId, String boundaryId, String opKind)
            throws SQLException {
        exec(c, "INSERT INTO placed_block_intents(intent_id, boundary_id, world_uuid, chunk_x, chunk_z,"
                + " actor_uuid, expected_asset_gen, lineage_fingerprint, live_state_ver, piston_exec_gen,"
                + " piston_origin_json, op_kind, payload_json, evidence_json, intent_state, created_epoch_sec)"
                + " VALUES (?, ?, ?, 0, 0, NULL, NULL, NULL, NULL, NULL, NULL, ?, '{}', NULL, 'RESERVED', 100)",
                intentId, boundaryId, WORLD1, opKind);
    }
}
