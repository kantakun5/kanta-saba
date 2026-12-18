package dev.fugu.blocks.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Frozen DDL inventory + CHECK NULL-trap / trigger negative tests (design 2.2). */
class BlocksSchemaDdlTest {
    @TempDir
    Path tempDir;

    private static void assertSqlFails(Connection c, String sql, Object... params) {
        SQLException ex = assertThrows(SQLException.class,
                () -> BlocksDbTestSupport.exec(c, sql, params), sql);
        assertNotNull(ex.getMessage());
    }

    @Test
    void applies24Tables32Indexes2TriggersAndPragmas() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            BlocksSchemaDdl.SchemaInfo info = BlocksSchemaDdl.verifySchema(db.connection(), true);
            assertEquals(24, info.tableCount());
            assertEquals(32, info.indexCount());
            assertEquals(10, info.uniqueIndexCount());
            assertEquals(22, info.normalIndexCount());
            assertEquals(2, info.triggerCount());
            assertEquals("wal", info.journalMode());
            assertEquals(1L, info.foreignKeys());
            assertEquals(2L, info.synchronous());
            assertEquals(5000L, info.busyTimeout());
            // DDL text is the frozen contract: 24 CREATE TABLE / 32 named indexes.
            assertEquals(24, BlocksSchemaDdl.DDL.split("CREATE TABLE").length - 1);
        }
    }

    @Test
    void expectedSchemaSha256MatchesFrozenDdl() {
        // The constant is derived from the frozen DDL text; any drift between
        // the two must be a deliberate, reviewed change (P1-2).
        assertEquals(BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256,
                BlocksSchemaDdl.computeExpectedSchemaSha256());
        assertEquals(64, BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256.length());
        assertEquals(58, BlocksSchemaDdl.expectedSchemaObjects().size(),
                "24 tables + 32 indexes + 2 triggers");
    }

    @Test
    void verifySchemaRejectsTamperedSchemaBodyWithSameCounts() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksSchemaDdl.verifySchema(c, true);
            // Same object counts, different index body -> must still fail.
            try (Statement st = c.createStatement()) {
                st.execute("DROP INDEX idx_block_defs_creator");
                st.execute("CREATE INDEX idx_block_defs_creator ON block_defs(creator_uuid)");
                st.execute("DROP TRIGGER trg_world_texture_no_rewind_confirmed");
                st.execute("CREATE TRIGGER trg_world_texture_no_rewind_confirmed"
                        + " BEFORE UPDATE ON world_texture_assets"
                        + " WHEN OLD.asset_status IN ('UPLOADED_REFERENCED')"
                        + " BEGIN SELECT RAISE(ABORT, 'tampered'); END");
            }
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> BlocksSchemaDdl.verifySchema(c, true));
            assertTrue(ex.getMessage().contains("body-mismatch:idx_block_defs_creator"),
                    ex.getMessage());
            assertTrue(ex.getMessage().contains("body-mismatch:trg_world_texture_no_rewind_confirmed"),
                    ex.getMessage());
            // An extra named object is likewise a body-inventory mismatch.
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE unexpected_extra (id INTEGER NOT NULL)");
            }
            IllegalStateException ex2 = assertThrows(IllegalStateException.class,
                    () -> BlocksSchemaDdl.verifySchema(c, true));
            assertTrue(ex2.getMessage().contains("unexpected-object:unexpected_extra"),
                    ex2.getMessage());
        }
    }

    @Test
    void generationTableNullTraps() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            // gen0 with a non-null last_* must fail (second CHECK, explicit IS NULL branches).
            assertSqlFails(c, "INSERT INTO player_asset_generations VALUES (?, 2, 0, 'r', NULL, NULL, NULL, 100)",
                    BlocksDbTestSupport.UUID1);
            // gen>=1 with NULL last_* must fail.
            assertSqlFails(c, "INSERT INTO player_asset_generations VALUES (?, 2, 1, NULL, NULL, NULL, NULL, 100)",
                    BlocksDbTestSupport.UUID1);
            // last_op_kind outside enum must fail even when other columns are NULL-shaped.
            assertSqlFails(c, "INSERT INTO player_asset_generations VALUES (?, 2, 1, 'r', ?, 'BOGUS', ?, 100)",
                    BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, BlocksDbTestSupport.SHA_B);
            // fingerprint length CHECK (non-null short value).
            assertSqlFails(c, "INSERT INTO player_asset_generations VALUES (?, 2, 1, 'r', 'short', 'PLACE', ?, 100)",
                    BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_B);
            // next_alloc_gen must exceed min_committed_gen.
            assertSqlFails(c, "INSERT INTO player_asset_generations VALUES (?, 1, 1, 'r', ?, 'PLACE', ?, 100)",
                    BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A, BlocksDbTestSupport.SHA_B);
            // Valid gen0 row passes.
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO player_asset_generations VALUES (?, 1, 0, NULL, NULL, NULL, NULL, 100)",
                    BlocksDbTestSupport.UUID1);
            assertEquals(1L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM player_asset_generations"));
        }
    }

    @Test
    void reservationChecksRejectBadRows() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO player_asset_generations VALUES (?, 5, 0, NULL, NULL, NULL, NULL, 100)",
                    BlocksDbTestSupport.UUID1);
            String base = "INSERT INTO player_asset_gen_reservations(actor_uuid, reserved_gen, op_kind,"
                    + " attempt_ref_id, save_nonce, prev_committed_gen, prev_lineage_fingerprint,"
                    + " lineage_fingerprint, reservation_state, created_epoch_ms, updated_epoch_ms)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 100, 100)";
            // reserved_gen <= prev_committed_gen
            assertSqlFails(c, base, BlocksDbTestSupport.UUID1, 1L, "DEBIT", "a1", "n1", 1L,
                    BlocksDbTestSupport.SHA_A, BlocksDbTestSupport.SHA_B, "RESERVED");
            // bad op_kind / bad state / bad fingerprint length
            assertSqlFails(c, base, BlocksDbTestSupport.UUID1, 1L, "BOGUS", "a1", "n1", 0L,
                    BlocksDbTestSupport.SHA_A, BlocksDbTestSupport.SHA_B, "RESERVED");
            assertSqlFails(c, base, BlocksDbTestSupport.UUID1, 1L, "DEBIT", "a1", "n1", 0L,
                    BlocksDbTestSupport.SHA_A, BlocksDbTestSupport.SHA_B, "BOGUS");
            assertSqlFails(c, base, BlocksDbTestSupport.UUID1, 1L, "DEBIT", "a1", "n1", 0L,
                    "short", BlocksDbTestSupport.SHA_B, "RESERVED");
            // NULL reserved_gen (NOT NULL + CHECK must not be bypassed by NULL semantics)
            assertSqlFails(c, base, BlocksDbTestSupport.UUID1, null, "DEBIT", "a1", "n1", 0L,
                    BlocksDbTestSupport.SHA_A, BlocksDbTestSupport.SHA_B, "RESERVED");
        }
    }

    @Test
    void worldTextureEverPutIrreversibleAndNoRewindTriggers() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            // CHECK: RELEASED_UNSENT requires ever=0/ref=0; PUT_* requires ever=1.
            assertSqlFails(c, "INSERT INTO world_texture_assets VALUES (?, 10, 'RELEASED_UNSENT', 1, 0, 0, 100)",
                    BlocksDbTestSupport.SHA_A);
            assertSqlFails(c, "INSERT INTO world_texture_assets VALUES (?, 10, 'PUT_SUBMITTED', 0, 0, 1, 100)",
                    BlocksDbTestSupport.SHA_A);
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "PUT_SUBMITTED", 1L, 1L);
            // Trigger 1: ever_put_submitted 1 -> 0 forbidden.
            SQLException ex1 = assertThrows(SQLException.class, () -> {
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("UPDATE world_texture_assets SET ever_put_submitted = 0 WHERE sha256 = '"
                            + BlocksDbTestSupport.SHA_A + "'");
                }
            });
            assertTrue(ex1.getMessage().contains("irreversible"), ex1.getMessage());
            // Advance to confirmed, then trigger 2: confirmed statuses cannot rewind.
            BlocksDbTestSupport.exec(c,
                    "UPDATE world_texture_assets SET asset_status = 'UPLOADED_REFERENCED' WHERE sha256 = ?",
                    BlocksDbTestSupport.SHA_A);
            for (String target : new String[] {"RESERVED_UNSENT", "PUT_SUBMITTED", "PUT_UNKNOWN", "RELEASED_UNSENT"}) {
                SQLException ex = assertThrows(SQLException.class, () -> {
                    try (Statement st = c.createStatement()) {
                        st.executeUpdate("UPDATE world_texture_assets SET asset_status = '" + target
                                + "' WHERE sha256 = '" + BlocksDbTestSupport.SHA_A + "'");
                    }
                }, target);
                assertTrue(ex.getMessage().contains("cannot rewind"), target + ": " + ex.getMessage());
            }
            // Forward confirmed move (UPLOADED -> ORPHAN) stays legal.
            BlocksDbTestSupport.exec(c,
                    "UPDATE world_texture_assets SET asset_status = 'ORPHAN_UNRECLAIMED' WHERE sha256 = ?",
                    BlocksDbTestSupport.SHA_A);
        }
    }

    @Test
    void blockDefDeletedColumnsArePaired() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            String sql = "INSERT INTO block_defs(block_def_id, creator_uuid, display_name, resolution_edge,"
                    + " texture_sha256, host_material_key, base_craft_material_key, physics_json, visibility,"
                    + " lifecycle_state, deleted_actor_kind, deleted_boundary_id, public_price_minor,"
                    + " has_script, revision, content_rev, created_epoch_sec, updated_epoch_sec)"
                    + " VALUES ('def1', ?, 'n', 16, ?, 'h', 'b', '{}', 'PRIVATE', ?, ?, ?, 0, 0, 0, 1, 100, 100)";
            // ACTIVE with deleted_* set -> fail; TOMBSTONE with either NULL -> fail (NULL trap);
            // bad actor kind -> fail.
            assertSqlFails(c, sql, BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A,
                    "ACTIVE", "CREATOR", "del:1");
            assertSqlFails(c, sql, BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A,
                    "DELETED_TOMBSTONE", null, "del:1");
            assertSqlFails(c, sql, BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A,
                    "DELETED_TOMBSTONE", "CREATOR", null);
            assertSqlFails(c, sql, BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A,
                    "DELETED_TOMBSTONE", "BOGUS", "del:1");
            BlocksDbTestSupport.exec(c, sql, BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A,
                    "DELETED_TOMBSTONE", "ADMIN", "del:def1:0:a1");
            assertEquals(1L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM block_defs"));
        }
    }

    @Test
    void blockScriptPeriodicPairing() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            String sql = "INSERT INTO block_scripts(block_def_id, script_version, script_json,"
                    + " estimated_steps, max_chain_depth, has_periodic, min_periodic_ticks, content_rev)"
                    + " VALUES ('def1', 1, '{}', 0, 0, ?, ?, 1)";
            assertSqlFails(c, sql, 1L, null);      // periodic without ticks (NULL trap)
            assertSqlFails(c, sql, 0L, 10L);       // non-periodic with ticks
            assertSqlFails(c, sql, 1L, 5L);        // below minimum interval
            BlocksDbTestSupport.exec(c, sql, 1L, 10L);
        }
    }

    @Test
    void intentNonEventConstraintsAndEvidence() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            String ins = "INSERT INTO placed_block_intents(intent_id, boundary_id, world_uuid, chunk_x, chunk_z,"
                    + " actor_uuid, expected_asset_gen, lineage_fingerprint, live_state_ver, piston_exec_gen,"
                    + " piston_origin_json, op_kind, payload_json, evidence_json, intent_state, created_epoch_sec)"
                    + " VALUES (?, ?, ?, 0, 0, ?, ?, ?, ?, ?, ?, ?, '{}', ?, ?, 100)";
            // PLACE missing lineage/live columns (all NULL) -> fail.
            assertSqlFails(c, ins, "i-place", "b-place", BlocksDbTestSupport.WORLD1,
                    null, null, null, null, null, null, "PLACE", null, "RESERVED");
            // PISTON_MOVE with actor set -> fail.
            assertSqlFails(c, ins, "i-pist", "b-pist", BlocksDbTestSupport.WORLD1,
                    BlocksDbTestSupport.UUID1, null, null, null, 1L, "{}", "PISTON_MOVE", null, "RESERVED");
            // Non-event TOMBSTONE_STONE with actor set -> fail (non-event constraint).
            assertSqlFails(c, ins, "i-tomb", "b-tomb", BlocksDbTestSupport.WORLD1,
                    BlocksDbTestSupport.UUID1, null, null, null, null, null, "TOMBSTONE_STONE", null, "RESERVED");
            // PULSE_START fully null actor/piston -> pass.
            BlocksDbTestSupport.exec(c, ins, "i-pulse", "b-pulse", BlocksDbTestSupport.WORLD1,
                    null, null, null, null, null, null, "PULSE_START", null, "RESERVED");
            // Terminal COMMITTED/ABORTED requires evidence_json length > 2 (NULL trap).
            assertSqlFails(c, ins, "i-break1", "b-break1", BlocksDbTestSupport.WORLD1,
                    null, null, null, null, null, null, "BREAK", null, "COMMITTED");
            assertSqlFails(c, ins, "i-break2", "b-break2", BlocksDbTestSupport.WORLD1,
                    null, null, null, null, null, null, "BREAK", "{}", "COMMITTED");
            BlocksDbTestSupport.exec(c, ins, "i-break3", "b-break3", BlocksDbTestSupport.WORLD1,
                    null, null, null, null, null, null, "BREAK", "{\"x\":1}", "COMMITTED");
            BlocksDbTestSupport.exec(c, ins, "i-break4", "b-break4", BlocksDbTestSupport.WORLD1,
                    null, null, null, null, null, null, "BREAK", "{\"x\":1}", "ABORTED");
            assertEquals(3L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM placed_block_intents"));
        }
    }

    @Test
    void breakScriptAuditChecks() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertIntent(c, "i1", "b1", "BREAK");
            BlocksDbTestSupport.exec(c, "INSERT INTO drop_ledger VALUES ('i1', NULL, 'p1', 1, 'def1', '{}', 'SKIP')");
            String ins = "INSERT INTO break_script_audit(intent_id, script_boundary_id, placement_id,"
                    + " placement_gen, block_def_id, prev_def_revision, prev_cell_state, old_world_uuid,"
                    + " old_x, old_y, old_z, actor_uuid, break_token_json, drop_status_snapshot, fire_status,"
                    + " reason_code, updated_epoch_ms)"
                    + " VALUES ('i1', ?, 'p1', 1, 'def1', 1, 'ACTIVE', ?, 0, 0, 0, ?, ?, ?, ?, 'r', 100)";
            // SKIP drop requires NOT_ELIGIBLE_PRE_BOUNDARY.
            assertSqlFails(c, ins, null, BlocksDbTestSupport.WORLD1, null, null, "SKIP", "PENDING");
            // NOT_ELIGIBLE with a script boundary id -> fail.
            BlocksDbTestSupport.exec(c, "INSERT INTO drop_ledger VALUES ('i1', NULL, 'p2', 1, 'def1', '{}', 'PENDING')");
            String ins2 = ins.replace("'p1'", "'p2'");
            assertSqlFails(c, ins2, "brk:1", BlocksDbTestSupport.WORLD1, null, null, "PENDING", "NOT_ELIGIBLE_PRE_BOUNDARY");
            // BOUNDARY_RESERVED requires boundary id + actor/token + OBSERVED snapshot (NULL trap x3).
            assertSqlFails(c, ins2, null, BlocksDbTestSupport.WORLD1, BlocksDbTestSupport.UUID1, "tok", "PENDING", "BOUNDARY_RESERVED");
            assertSqlFails(c, ins2, "brk:1", BlocksDbTestSupport.WORLD1, null, "tok", "OBSERVED", "BOUNDARY_RESERVED");
            assertSqlFails(c, ins2, "brk:1", BlocksDbTestSupport.WORLD1, BlocksDbTestSupport.UUID1, null, "OBSERVED", "BOUNDARY_RESERVED");
            assertSqlFails(c, ins2, "brk:1", BlocksDbTestSupport.WORLD1, BlocksDbTestSupport.UUID1, "tok", "PENDING", "BOUNDARY_RESERVED");
            // Valid SKIP/NOT_ELIGIBLE row passes.
            BlocksDbTestSupport.exec(c, ins, null, BlocksDbTestSupport.WORLD1, null, null, "SKIP", "NOT_ELIGIBLE_PRE_BOUNDARY");
        }
    }

    @Test
    void redstonePulseExtendingPendingPairing() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            String ins = "INSERT INTO active_redstone_pulses(world_uuid, x, y, z, placement_id, placement_gen,"
                    + " block_def_id, host_material_key, original_block_data, expected_after_block_data,"
                    + " pulse_id, pulse_gen, active_boundary_id, last_committed_boundary_id, origin_json,"
                    + " pulse_state, expires_tick, epoch_id, expire_epoch_ms, pending_expires_tick,"
                    + " pending_expire_epoch_ms) VALUES (?, 0, 0, 0, 'p1', 1, 'def1', 'h', 'o', 'e',"
                    + " 'pulse1', 1, 'b1', 'b0', '{}', ?, 100, 'ep1', 1000, ?, ?)";
            // EXTENDING without pending pair (NULL trap) -> fail.
            assertSqlFails(c, ins, BlocksDbTestSupport.WORLD1, "EXTENDING", null, null);
            assertSqlFails(c, ins, BlocksDbTestSupport.WORLD1, "EXTENDING", 120L, null);
            // POWERED with pending pair -> fail.
            assertSqlFails(c, ins, BlocksDbTestSupport.WORLD1, "POWERED", 120L, 2000L);
            // Valid EXTENDING with both pending values, then (fresh cell) POWERED without pending pair.
            BlocksDbTestSupport.exec(c, ins, BlocksDbTestSupport.WORLD1, "EXTENDING", 120L, 2000L);
            BlocksDbTestSupport.exec(c, "DELETE FROM active_redstone_pulses");
            BlocksDbTestSupport.exec(c, ins, BlocksDbTestSupport.WORLD1, "POWERED", null, null);
        }
    }

    @Test
    void orderExpectedCorePayloadHashTrapAndWorldAssetUses() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");
            // sink key without expected_core_payload_hash -> fail (NULL trap).
            assertSqlFails(c, "UPDATE block_orders SET sink_idempotency_key = 'sk1' WHERE order_id = 'o1'");
            // short (non-64) hash -> fail both via length CHECK and sink pairing.
            assertSqlFails(c, "UPDATE block_orders SET sink_idempotency_key = 'sk1',"
                    + " expected_core_payload_hash = 'short' WHERE order_id = 'o1'");
            // SINK_SUBMITTING without sink/hash -> fail.
            assertSqlFails(c, "UPDATE block_orders SET order_status = 'SINK_SUBMITTING' WHERE order_id = 'o1'");
            // Complete sink submission passes.
            BlocksDbTestSupport.exec(c, "UPDATE block_orders SET order_status = 'SINK_SUBMITTING',"
                    + " sink_idempotency_key = 'sk1', expected_core_payload_hash = ? WHERE order_id = 'o1'",
                    BlocksDbTestSupport.SHA_C);
            // Table 23: RELEASED_POST_PUT_SHARED is a legal terminal phase.
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO world_asset_uses(order_id, sha256, phase) VALUES ('o1', ?, 'RELEASED_POST_PUT_SHARED')",
                    BlocksDbTestSupport.SHA_A);
            assertSqlFails(c, "INSERT INTO world_asset_uses(order_id, sha256, phase) VALUES ('o1', ?, 'BOGUS')",
                    BlocksDbTestSupport.SHA_A);
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM world_asset_uses WHERE phase = 'RELEASED_POST_PUT_SHARED'"));
        }
    }

    @Test
    void dropLedgerBoundaryNullTraps() throws Exception {
        // Table 15 (P2-22): SKIP/PENDING require drop_boundary_id IS NULL;
        // SUBMITTED/OBSERVED require it NOT NULL; UNKNOWN allows either.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertIntent(c, "i1", "b1", "BREAK");
            String ins = "INSERT INTO drop_ledger VALUES ('i1', ?, ?, 1, 'def1', '{}', ?)";
            assertSqlFails(c, ins, "db-skip", "p-skip", "SKIP");
            assertSqlFails(c, ins, "db-pend", "p-pend", "PENDING");
            assertSqlFails(c, ins, null, "p-sub", "SUBMITTED");
            assertSqlFails(c, ins, null, "p-obs", "OBSERVED");
            BlocksDbTestSupport.exec(c, ins, null, "p-unk-null", "UNKNOWN");
            BlocksDbTestSupport.exec(c, ins, "db-unk", "p-unk", "UNKNOWN");
            BlocksDbTestSupport.exec(c, ins, "db-sub", "p-sub-ok", "SUBMITTED");
            BlocksDbTestSupport.exec(c, ins, "db-obs", "p-obs-ok", "OBSERVED");
            assertEquals(4L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM drop_ledger"));
        }
    }

    @Test
    void blockQuoteBaseMaterialNullTraps() throws Exception {
        // Table 18 (P2-22): MASS_PRODUCE_MATERIAL requires base_material_key
        // NOT NULL + count 64; every other kind requires key NULL + count 0.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertBlockDef(c, "def2");
            String ins = "INSERT INTO block_quotes(quote_id, buyer_uuid, order_kind, target_block_def_id,"
                    + " base_material_key, base_material_count, terms_json, terms_fingerprint,"
                    + " expires_epoch_sec, consumed_order_id, created_epoch_sec)"
                    + " VALUES (?, ?, ?, ?, ?, ?, '{}', ?, 9999, NULL, 100)";
            // MATERIAL with NULL key (NULL trap) / wrong count.
            assertSqlFails(c, ins, "q-m1", BlocksDbTestSupport.UUID1, "MASS_PRODUCE_MATERIAL",
                    "def1", null, 64L, BlocksDbTestSupport.SHA_B);
            assertSqlFails(c, ins, "q-m2", BlocksDbTestSupport.UUID1, "MASS_PRODUCE_MATERIAL",
                    "def1", "minecraft:oak_planks", 0L, BlocksDbTestSupport.SHA_B);
            BlocksDbTestSupport.exec(c, ins, "q-m-ok", BlocksDbTestSupport.UUID1, "MASS_PRODUCE_MATERIAL",
                    "def1", "minecraft:oak_planks", 64L, BlocksDbTestSupport.SHA_B);
            // Non-material kinds must carry NULL key + 0 count.
            assertSqlFails(c, ins, "q-r1", BlocksDbTestSupport.UUID1, "REGISTER_PAID",
                    "def2", "minecraft:oak_planks", 0L, BlocksDbTestSupport.SHA_B);
            assertSqlFails(c, ins, "q-r2", BlocksDbTestSupport.UUID1, "REGISTER_PAID",
                    "def2", null, 64L, BlocksDbTestSupport.SHA_B);
            assertSqlFails(c, ins, "q-f1", BlocksDbTestSupport.UUID1, "CATALOG_BUY_FREE",
                    "def2", "minecraft:oak_planks", 0L, BlocksDbTestSupport.SHA_B);
            BlocksDbTestSupport.exec(c, ins, "q-r-ok", BlocksDbTestSupport.UUID1, "REGISTER_PAID",
                    "def2", null, 0L, BlocksDbTestSupport.SHA_B);
            // uq_quote_register_def: a second live REGISTER_PAID quote for the
            // same target def is rejected by the partial unique index.
            assertSqlFails(c, ins, "q-r-dup", BlocksDbTestSupport.UUID1, "REGISTER_PAID",
                    "def2", null, 0L, BlocksDbTestSupport.SHA_C);
            assertEquals(2L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM block_quotes"));
        }
    }

    @Test
    void operationFencesNullTraps() throws Exception {
        // Table 21 (P2-22): owner/order pairing and long-term state pairing,
        // including the NULL traps behind the OR-ed CHECK clauses.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertBlockDef(c, "def2");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q2", "o2", "def2");
            String ins = "INSERT INTO operation_fences(fence_id, resource_key, owner_kind, owner_id,"
                    + " order_id, fence_kind, bound_boundary_id, fence_state, step_gen)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)";
            // RIGHT_LONG_TERM may never be COMMITTED_AWAITING_ANCHOR.
            assertSqlFails(c, ins, "f-long-wait", "res-lw", "ORDER", "o1", "o1",
                    "RIGHT_LONG_TERM", "b-lw", "COMMITTED_AWAITING_ANCHOR");
            // ORDER owner: order_id NULL (NULL trap) and order_id != owner_id.
            assertSqlFails(c, ins, "f-ord-null", "res-on", "ORDER", "o1", null,
                    "OP_SHORT_TERM", "b-on", "ACTIVE");
            assertSqlFails(c, ins, "f-ord-mismatch", "res-om", "ORDER", "o1", "o2",
                    "OP_SHORT_TERM", "b-om", "ACTIVE");
            // Non-ORDER owner must carry order_id IS NULL.
            assertSqlFails(c, ins, "f-nonord", "res-no", "DROP", "p1", "o1",
                    "OP_SHORT_TERM", "b-no", "ACTIVE");
            // Valid shapes pass.
            BlocksDbTestSupport.exec(c, ins, "f-ord-ok", "res-ok1", "ORDER", "o1", "o1",
                    "OP_SHORT_TERM", "b-ok1", "ACTIVE");
            BlocksDbTestSupport.exec(c, ins, "f-long-ok", "res-ok2", "ORDER", "o1", "o1",
                    "RIGHT_LONG_TERM", "b-ok2", "ACTIVE");
            BlocksDbTestSupport.exec(c, ins, "f-wait-ok", "res-ok3", "DROP", "p1", null,
                    "OP_SHORT_TERM", "b-ok3", "COMMITTED_AWAITING_ANCHOR");
            BlocksDbTestSupport.exec(c, ins, "f-long-rel", "res-ok4", "ORDER", "o2", "o2",
                    "RIGHT_LONG_TERM", "b-ok4", "RELEASED");
            assertEquals(4L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM operation_fences"));
        }
    }

    @Test
    void checkpointPhaseCombinations() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            String ins = "INSERT INTO integrity_checkpoints(anchor_seq, wal_line_seq, boundary_id,"
                    + " boundary_step_seq, boundary_phase, boundary_outcome, boundary_domain, boundary_ref_id,"
                    + " deployment_id, control_epoch, restore_set_id, restore_manifest_sha256,"
                    + " supersedes_restore_set_id, supersedes_anchor_seq, restored_from_local_seq,"
                    + " schema_version, canonical_state_digest, event_chain_digest, prev_chain_digest,"
                    + " core_independent_digest, world_independent_digest, players_independent_digest,"
                    + " gateway_independent_digest, created_epoch_ms)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'dep1', 1, 'rset1', ?, ?, ?, ?, 1,"
                    + " ?, ?, ?, ?, ?, ?, ?, 1000)";
            Object[] digests = {BlocksDbTestSupport.SHA_A, BlocksDbTestSupport.SHA_B, BlocksDbTestSupport.SHA_C,
                    BlocksDbTestSupport.SHA_D, BlocksDbTestSupport.SHA_A, BlocksDbTestSupport.SHA_B,
                    BlocksDbTestSupport.SHA_C};
            // Valid INIT_EMPTY seq=1.
            BlocksDbTestSupport.exec(c, ins, 1L, 1L, "init:rset1", 1L, "INIT_EMPTY", null, "INIT", "rset1",
                    null, null, null, null, digests[0], digests[1], digests[2], digests[3], digests[4], digests[5], digests[6]);
            // INIT_EMPTY at seq 2 -> fail; PRE_BOUNDARY at seq 1 -> fail; LOCAL_COMMIT wrong domain -> fail.
            assertSqlFails(c, ins, 2L, 2L, "init:x", 1L, "INIT_EMPTY", null, "INIT", "x",
                    null, null, null, null, digests[0], digests[1], digests[2], digests[3], digests[4], digests[5], digests[6]);
            assertSqlFails(c, ins, 2L, 2L, "b1", 1L, "PRE_BOUNDARY", null, "INIT", "r1",
                    null, null, null, null, digests[0], digests[1], digests[2], digests[3], digests[4], digests[5], digests[6]);
            assertSqlFails(c, ins, 2L, 2L, "b2", 1L, "LOCAL_COMMIT", "OK", "WORLD_PHYSICAL", "r1",
                    null, null, null, null, digests[0], digests[1], digests[2], digests[3], digests[4], digests[5], digests[6]);
            // Valid LOCAL_COMMIT (DRAFT_LIFECYCLE, step1, outcome set).
            BlocksDbTestSupport.exec(c, ins, 2L, 2L, "draft-new:d1:a1", 1L, "LOCAL_COMMIT", "CREATED",
                    "DRAFT_LIFECYCLE", "d1", null, null, null, null,
                    digests[0], digests[1], digests[2], digests[3], digests[4], digests[5], digests[6]);
            // RESTORE_SEAL requires anchor == supersedes+1: seq5 supersedes3 -> fail; supersedes4 -> pass.
            assertSqlFails(c, ins, 5L, 5L, "restore:r2", 1L, "RESTORE_SEAL", "RESTORED_NEW_GENERATION",
                    "RESTORE", "r2", BlocksDbTestSupport.SHA_D, "rset1", 3L, 2L,
                    digests[0], digests[1], digests[2], digests[3], digests[4], digests[5], digests[6]);
            BlocksDbTestSupport.exec(c, ins, 5L, 5L, "restore:r2", 1L, "RESTORE_SEAL", "RESTORED_NEW_GENERATION",
                    "RESTORE", "r2", BlocksDbTestSupport.SHA_D, "rset1", 4L, 2L,
                    digests[0], digests[1], digests[2], digests[3], digests[4], digests[5], digests[6]);
            assertEquals(3L, BlocksDbTestSupport.count(c, "SELECT COUNT(*) FROM integrity_checkpoints"));
        }
    }
}
