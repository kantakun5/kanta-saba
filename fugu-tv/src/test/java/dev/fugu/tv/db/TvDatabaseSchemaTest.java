package dev.fugu.tv.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.config.RecoveryClassifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvDatabaseSchemaTest {

    @TempDir
    Path temp;

    private Map<String, Object> orderDefaults(String state, String id) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("charge_attempt_state", "NONE");
        v.put("cas_charge_reservations", 0);
        v.put("delivery_attempt_state", "NONE");
        v.put("cas_delivery_reservations", 0);
        v.put("refund_attempt_state", "NONE");
        v.put("ledger_op_id", null);
        v.put("delivery_op_id", null);
        v.put("entitlement_id", null);
        v.put("refund_op_id", null);
        v.put("confirmed_terminal_state", null);
        v.put("conflict_detail_json", null);
        v.put("reject_reason", null);
        switch (state) {
            case "CHARGE_SUBMITTED" -> {
                v.put("charge_attempt_state", "SUBMITTED");
                v.put("cas_charge_reservations", 1);
                v.put("charge_submitted_deployment_id", "dep-1");
                v.put("charge_submitted_control_epoch", 1);
            }
            case "CHARGED_DELIVERY_PENDING", "MAIL_NOT_SENT_ISOLATED" -> {
                v.put("charge_attempt_state", "SUBMITTED");
                v.put("cas_charge_reservations", 1);
                v.put("charge_submitted_deployment_id", "dep-1");
                v.put("charge_submitted_control_epoch", 1);
                v.put("ledger_op_id", "ledger-" + id);
            }
            case "DELIVERY_SUBMITTED", "MAIL_PENDING_ISOLATED" -> {
                v.put("charge_attempt_state", "SUBMITTED");
                v.put("cas_charge_reservations", 1);
                v.put("charge_submitted_deployment_id", "dep-1");
                v.put("charge_submitted_control_epoch", 1);
                v.put("ledger_op_id", "ledger-" + id);
                v.put("delivery_attempt_state", "SUBMITTED");
                v.put("cas_delivery_reservations", 1);
                v.put("delivery_submitted_deployment_id", "dep-1");
                v.put("delivery_submitted_control_epoch", 1);
            }
            case "DELIVERED" -> {
                v.put("charge_attempt_state", "SUBMITTED");
                v.put("cas_charge_reservations", 1);
                v.put("charge_submitted_deployment_id", "dep-1");
                v.put("charge_submitted_control_epoch", 1);
                v.put("ledger_op_id", "ledger-" + id);
                v.put("delivery_attempt_state", "SUBMITTED");
                v.put("cas_delivery_reservations", 1);
                v.put("delivery_submitted_deployment_id", "dep-1");
                v.put("delivery_submitted_control_epoch", 1);
                v.put("delivery_op_id", "delivery-" + id);
                v.put("entitlement_id", "ent-" + id);
                v.put("confirmed_terminal_state", "DELIVERED");
            }
            case "REJECTED" -> v.put("confirmed_terminal_state", "REJECTED");
            default -> {}
        }
        return v;
    }

    private void insertOrder(TvDatabase db, String id, String state, Map<String, Object> overrides) throws Exception {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("stable_order_id", id);
        v.put("process_boot_id", "boot-old");
        v.put("buyer_uuid", "buyer-1");
        v.put("recipient_uuid", "buyer-1");
        v.put("quote_request_id", "q1");
        v.put("submit_request_id", "s1");
        v.put("provider_id", "fugu_tv");
        v.put("trader_id", "blocks");
        v.put("sku_id", "fugu_tv:tv_small_1x1");
        v.put("quantity", 1);
        v.put("currency_id", "fugu_coin");
        v.put("currency_scale", 2);
        v.put("unit_price_minor", 500000L);
        v.put("delivery_currency_id", "fugu_coin");
        v.put("delivery_amount_minor", 0L);
        v.put("catalog_generation", "b234b-v1");
        v.put("terms_fingerprint", "fp1");
        v.put("quote_id", "quote-" + id);
        v.put("quote_expires_at_ms", 9999999999L);
        v.put("charge_idem_key", "charge-" + id);
        v.put("delivery_idem_key", "delivery-" + id);
        v.put("refund_idem_key", "refund-" + id);
        v.put("reserved_deployment_id", "dep-1");
        v.put("reserved_control_epoch", 1);
        v.put("charge_submitted_deployment_id", null);
        v.put("charge_submitted_control_epoch", null);
        v.put("delivery_submitted_deployment_id", null);
        v.put("delivery_submitted_control_epoch", null);
        v.put("charge_reason", "tv_purchase");
        v.put("refund_reason", "tv_refund");
        v.put("delivery_payload_json", "{\"id\":\"fugu_tv:tv_small_1x1\",\"count\":1}");
        v.put("issued_token", "token-" + id);
        v.put("delivery_type", "item");
        v.put("origin_channel", "VERIFY_ORDER");
        v.put("row_version", 1L);
        v.put("attempt_epoch", 0L);
        v.put("cas_charge_reservations", 0);
        v.put("cas_delivery_reservations", 0);
        v.put("charge_attempt_state", "NONE");
        v.put("delivery_attempt_state", "NONE");
        v.put("refund_attempt_state", "NONE");
        v.put("state", state);
        v.put("confirmed_terminal_state", null);
        v.put("conflict_detail_json", null);
        v.put("delivery_mode", "mailbox");
        v.put("ledger_op_id", null);
        v.put("delivery_op_id", null);
        v.put("entitlement_id", null);
        v.put("refund_op_id", null);
        v.put("reject_reason", null);
        v.put("created_at_ms", 1000L);
        v.put("updated_at_ms", 1000L);
        v.putAll(orderDefaults(state, id));
        if (overrides != null) {
            v.putAll(overrides);
        }
        String cols = String.join(",", TvDatabase.ORDER_COLUMNS);
        String marks = TvDatabase.placeholders(TvDatabase.ORDER_COLUMNS.size());
        Object[] params = TvDatabase.ORDER_COLUMNS.stream().map(v::get).toArray();
        db.execute("INSERT INTO tv_orders(" + cols + ") VALUES(" + marks + ")", params);
    }

    private Map<String, Object> furnitureDefaults(String opType, String state) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("placement_token", null);
        v.put("source_place_op_id", null);
        v.put("source_placement_token", null);
        v.put("issued_token", null);
        v.put("consume_slot", null);
        v.put("save_nonce", null);
        v.put("before_marker_state", null);
        v.put("before_marker_value", null);
        v.put("consume_save_state", null);
        v.put("consume_evidence_json", null);
        v.put("consume_seq", null);
        v.put("reserved_deployment_id", null);
        v.put("reserved_control_epoch", null);
        v.put("submitted_deployment_id", null);
        v.put("submitted_control_epoch", null);
        v.put("cas_delivery_reservations", 0);
        v.put("delivery_attempt_state", "NONE");
        v.put("before_state", "ACTIVE");
        v.put("after_state", null);
        v.put("return_recipient_uuid", null);
        v.put("return_item_b64", null);
        v.put("return_payload_json", null);
        v.put("return_currency_id", null);
        v.put("return_amount_minor", null);
        v.put("delivery_type", null);
        v.put("delivery_idem_key", null);
        v.put("delivery_op_id", null);
        v.put("entitlement_id", null);
        v.put("confirmed_terminal_state", null);
        v.put("conflict_detail_json", null);
        if ("PLACE".equals(opType)) {
            v.put("placement_token", "ptok-place");
            if (state.equals("CONSUME_INTENT") || state.equals("CONSUME_CONFIRMED")
                    || state.equals("ACTIVATED") || state.equals("COMPLETED")) {
                v.put("before_marker_state", "KNOWN_MATCH");
                v.put("consume_seq", 1);
                v.put("save_nonce", "nonce-1");
            }
            if (state.equals("CONSUME_CONFIRMED") || state.equals("ACTIVATED") || state.equals("COMPLETED")) {
                v.put("consume_evidence_json", "{}");
            }
            if (state.equals("COMPLETED")) {
                v.put("confirmed_terminal_state", "COMPLETED");
            }
            if (state.equals("ROLLED_BACK")) {
                v.put("confirmed_terminal_state", "ROLLED_BACK");
            }
        } else {
            v.put("reserved_deployment_id", "dep-1");
            v.put("reserved_control_epoch", 1);
            v.put("return_recipient_uuid", "owner-1");
            v.put("return_item_b64", "AA==");
            v.put("return_payload_json", "{}");
            v.put("return_currency_id", "fugu_coin");
            v.put("return_amount_minor", 0L);
            v.put("delivery_type", "item");
            v.put("issued_token", "ret-token");
            if (state.equals("DELIVERY_SUBMITTED") || state.equals("COMPLETED")) {
                v.put("cas_delivery_reservations", 1);
                v.put("delivery_attempt_state", "SUBMITTED");
                v.put("submitted_deployment_id", "dep-1");
                v.put("submitted_control_epoch", 1);
            }
            if (state.equals("COMPLETED")) {
                v.put("delivery_op_id", "dop-1");
                v.put("entitlement_id", "ent-1");
                v.put("confirmed_terminal_state", "COMPLETED");
            }
        }
        return v;
    }

    private void insertFurniture(TvDatabase db, String opId, String opType, String state,
            Map<String, Object> overrides) throws Exception {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("op_id", opId);
        v.put("tv_id", "tv-" + opId);
        v.put("op_type", opType);
        v.put("origin_channel", "VERIFY_ORDER");
        v.put("process_boot_id", "boot-old");
        v.put("fence_seq", 1L);
        v.put("actor_type", "PLAYER");
        v.put("actor_id", "Steve");
        v.put("actor_uuid", "owner-1");
        v.put("owner_uuid", "owner-1");
        v.put("item_fingerprint", "fp");
        v.put("protection_auth_digest", "digest");
        v.put("size_type", "SMALL_1X1");
        v.put("mount_type", "STAND");
        v.put("world", "world");
        v.put("world_uuid", "00000000-0000-0000-0000-000000000001");
        v.put("installation_generation", 1L);
        v.put("x", 0);
        v.put("y", 64);
        v.put("z", 0);
        v.put("facing", "SOUTH");
        v.put("state", state);
        v.put("row_version", 1L);
        v.put("created_at_ms", 1000L);
        v.put("updated_at_ms", 1000L);
        v.putAll(furnitureDefaults(opType, state));
        if ("PLACE".equals(opType) && (overrides == null || !overrides.containsKey("placement_token"))) {
            v.put("placement_token", "ptok-" + opId);
        }
        if (!"PLACE".equals(opType) && (overrides == null || !overrides.containsKey("delivery_idem_key"))) {
            v.put("delivery_idem_key", "idem-" + opId);
        }
        if (overrides != null) {
            v.putAll(overrides);
        }
        String cols = String.join(",", TvDatabase.FURNITURE_COLUMNS);
        String marks = TvDatabase.placeholders(TvDatabase.FURNITURE_COLUMNS.size());
        Object[] params = TvDatabase.FURNITURE_COLUMNS.stream().map(v::get).toArray();
        db.execute("INSERT INTO tv_furniture_ops(" + cols + ") VALUES(" + marks + ")", params);
    }

    private void insertFunding(TvDatabase db, Map<String, Object> overrides) throws Exception {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("singleton_slot", 1);
        v.put("process_boot_id", "boot-old");
        v.put("fund_key", "fund-1");
        v.put("outer_run_id", "run-1");
        v.put("stage", "verify-run1");
        v.put("player_uuid", "player-1");
        v.put("reason", "tv_verify_test_fund");
        v.put("currency_id", "fugu_coin");
        v.put("currency_scale", 2);
        v.put("amount_minor", 5500000L);
        v.put("before_balance_minor", 0L);
        v.put("expected_after_balance_minor", 5500000L);
        v.put("after_balance_minor", null);
        v.put("idempotency_key", "idem-1");
        v.put("reserved_deployment_id", "dep-1");
        v.put("reserved_control_epoch", 1);
        v.put("submitted_deployment_id", null);
        v.put("submitted_control_epoch", null);
        v.put("cas_submit_reservations", 0);
        v.put("fund_attempt_state", "NONE");
        v.put("state", "FUND_NOT_SUBMITTED");
        v.put("confirmed_terminal_state", null);
        v.put("row_version", 1L);
        v.put("ledger_op_id", null);
        v.put("conflict_detail_json", null);
        v.put("created_at_ms", 1000L);
        v.put("updated_at_ms", 1000L);
        if (overrides != null) {
            v.putAll(overrides);
        }
        String cols = String.join(",", TvDatabase.FUNDING_COLUMNS);
        String marks = TvDatabase.placeholders(TvDatabase.FUNDING_COLUMNS.size());
        Object[] params = TvDatabase.FUNDING_COLUMNS.stream().map(v::get).toArray();
        db.execute("INSERT INTO tv_verify_funding_ops(" + cols + ") VALUES(" + marks + ")", params);
    }

    @Test
    void generalSchemaTablesAndColumnCounts() throws Exception {
        Path file = temp.resolve("general.db");
        try (TvDatabase db = TvDatabase.openRw(file, false)) {
            assertEquals(TvDatabase.ORDER_COLUMNS, db.columnNames("tv_orders"));
            assertEquals(52, db.columnNames("tv_orders").size());
            assertEquals(TvDatabase.FURNITURE_COLUMNS, db.columnNames("tv_furniture_ops"));
            assertEquals(55, db.columnNames("tv_furniture_ops").size());
            assertEquals(9, db.tableNames().size());
            assertTrue(db.tableNames().contains("tv_playback_op_log"));
            assertFalse(db.tableNames().contains("tv_verify_funding_ops"));
            assertTrue(db.tableNames().contains("tv_meta"));
            assertTrue(db.tableNames().contains("tv_installations"));
            java.util.List<String> tvCols = db.columnNames("tv_installations");
            assertTrue(tvCols.contains("source_place_op_id"));
            assertEquals(1L, db.queryLong("PRAGMA user_version"));
        }
    }

    @Test
    void verifySchemaFundingSingleton() throws Exception {
        Path file = temp.resolve("verify.db");
        try (TvDatabase db = TvDatabase.openRw(file, true)) {
            assertEquals(10, db.tableNames().size());
            assertEquals(TvDatabase.PLAYBACK_OP_LOG_COLUMNS, db.columnNames("tv_playback_op_log"));
            assertEquals(3, db.columnNames("tv_playback_op_log").size());
            assertEquals(TvDatabase.FUNDING_COLUMNS, db.columnNames("tv_verify_funding_ops"));
            assertEquals(27, db.columnNames("tv_verify_funding_ops").size());
            insertFunding(db, null);
            assertThrows(SQLException.class, () -> insertFunding(db,
                    Map.of("fund_key", "fund-2", "idempotency_key", "idem-2")));
        }
    }

    @Test
    void orderChecksAndTriggersRejectViolations() throws Exception {
        Path file = temp.resolve("orders.db");
        try (TvDatabase db = TvDatabase.openRw(file, true)) {
            // Valid representative states insert cleanly.
            insertOrder(db, "o-not", "CHARGE_NOT_SUBMITTED", null);
            insertOrder(db, "o-sub", "CHARGE_SUBMITTED", null);
            insertOrder(db, "o-charged", "CHARGED_DELIVERY_PENDING", null);
            insertOrder(db, "o-deliv", "DELIVERY_SUBMITTED", null);
            insertOrder(db, "o-done", "DELIVERED", null);
            // CHECK violations.
            assertThrows(SQLException.class, () -> insertOrder(db, "bad-cas", "CHARGE_NOT_SUBMITTED",
                    Map.of("cas_charge_reservations", 1)));
            assertThrows(SQLException.class, () -> insertOrder(db, "bad-qty", "CHARGE_NOT_SUBMITTED",
                    Map.of("quantity", 2)));
            Map<String, Object> crossNull = new LinkedHashMap<>();
            crossNull.put("entitlement_id", null);
            assertThrows(SQLException.class, () -> insertOrder(db, "bad-delivered2", "DELIVERED", crossNull));
            // Trigger violations.
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_orders SET buyer_uuid='evil' WHERE stable_order_id='o-not'"));
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_orders SET ledger_op_id='ledger-2' WHERE stable_order_id='o-charged'"));
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_orders SET row_version=row_version-1 WHERE stable_order_id='o-not'"));
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_orders SET charge_attempt_state='NONE' WHERE stable_order_id='o-sub'"));
            // Isolation no-resurrect: CHARGED -> MAIL_NOT_SENT_ISOLATED ok, back is forbidden.
            db.execute("UPDATE tv_orders SET state='MAIL_NOT_SENT_ISOLATED', row_version=row_version+1, "
                    + "updated_at_ms=2000 WHERE stable_order_id='o-charged'");
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_orders SET state='CHARGED_DELIVERY_PENDING', row_version=row_version+1, "
                            + "updated_at_ms=3000 WHERE stable_order_id='o-charged'"));
            // Terminal freeze: DELIVERED rejects frozen-column change, allows terminal-reconcile marker.
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_orders SET reject_reason='x' WHERE stable_order_id='o-done'"));
            db.execute("UPDATE tv_orders SET state='CONFLICT_TERMINAL_RECONCILE_REQUIRED', "
                    + "conflict_detail_json='probe', row_version=row_version+1, updated_at_ms=4000 "
                    + "WHERE stable_order_id='o-done'");
        }
    }

    @Test
    void furnitureChecksAndTriggersRejectViolations() throws Exception {
        Path file = temp.resolve("furniture.db");
        try (TvDatabase db = TvDatabase.openRw(file, false)) {
            insertFurniture(db, "place-1", "PLACE", "RESERVED", null);
            // PLACE CHECK1: source columns must stay NULL.
            Map<String, Object> badPlace = new LinkedHashMap<>();
            badPlace.put("source_place_op_id", "place-1");
            assertThrows(SQLException.class, () -> insertFurniture(db, "place-bad", "PLACE", "RESERVED", badPlace));
            // Completed source then valid PICKUP (consume 8 columns NULL).
            insertFurniture(db, "place-done", "PLACE", "COMPLETED", null);
            Map<String, Object> pickup = new LinkedHashMap<>();
            pickup.put("source_place_op_id", "place-done");
            pickup.put("source_placement_token", "ptok-place-done");
            pickup.put("tv_id", "tv-place-done");
            pickup.put("actor_uuid", "picker-1");
            pickup.put("owner_uuid", "picker-1");
            pickup.put("return_recipient_uuid", "picker-1");
            insertFurniture(db, "pickup-1", "PICKUP", "INTENT_RECORDED", pickup);
            // PICKUP CHECK4: consume_slot must stay NULL.
            Map<String, Object> badPickup = new LinkedHashMap<>(pickup);
            badPickup.put("consume_slot", 3);
            badPickup.put("issued_token", "ret-token-2");
            badPickup.put("delivery_idem_key", "idem-pickup-2");
            badPickup.put("source_place_op_id", "place-1");
            assertThrows(SQLException.class, () -> insertFurniture(db, "pickup-bad", "PICKUP", "INTENT_RECORDED", badPickup));
            // Triggers.
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_furniture_ops SET fence_seq=99 WHERE op_id='place-1'"));
            db.execute("UPDATE tv_furniture_ops SET state='CONSUME_INTENT', before_marker_state='KNOWN_MATCH', "
                    + "consume_seq=7, save_nonce='n1', row_version=row_version+1, updated_at_ms=2000 "
                    + "WHERE op_id='place-1'");
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_furniture_ops SET consume_seq=8 WHERE op_id='place-1'"));
            db.execute("UPDATE tv_furniture_ops SET state='CONSUME_UNCONFIRMED', row_version=row_version+1, "
                    + "updated_at_ms=3000 WHERE op_id='place-1'");
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_furniture_ops SET state='RESERVED', row_version=row_version+1, "
                            + "updated_at_ms=4000 WHERE op_id='place-1'"));
        }
    }

    @Test
    void fundingTriggersAndClassification() throws Exception {
        Path file = temp.resolve("funding.db");
        try (TvDatabase db = TvDatabase.openRw(file, true)) {
            insertFunding(db, null);
            insertOrder(db, "ord-old", "CHARGE_SUBMITTED", null);
            insertFurniture(db, "place-old", "PLACE", "RESERVED", null);
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_verify_funding_ops SET player_uuid='evil' WHERE singleton_slot=1"));
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_verify_funding_ops SET row_version=row_version-1 WHERE singleton_slot=1"));
            db.execute("UPDATE tv_verify_funding_ops SET state='FUND_SUBMITTED', cas_submit_reservations=1, "
                    + "fund_attempt_state='SUBMITTED', submitted_deployment_id='dep-1', "
                    + "submitted_control_epoch=1, row_version=row_version+1, updated_at_ms=2000 "
                    + "WHERE singleton_slot=1");
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_verify_funding_ops SET submitted_deployment_id=NULL WHERE singleton_slot=1"));
            var counts = db.classifyCounts("boot-new");
            Map<String, RecoveryClassifier.TableCounts> byTable = new LinkedHashMap<>();
            for (var c : counts) {
                byTable.put(c.table(), c);
            }
            assertEquals(1, byTable.get("tv_orders").uOld());
            assertEquals(1, byTable.get("tv_furniture_ops").uOld());
            assertEquals(1, byTable.get("tv_verify_funding_ops").uOld());
            assertEquals(0, byTable.get("tv_verify_funding_ops").iClassified());
            assertTrue(db.hasLiveInFlightFence("owner-1", "boot-old", "other-op"));
        }
    }

    @Test
    void inTransactionCommitsAndRollsBackAtomically() throws Exception {
        Path file = temp.resolve("tx.db");
        try (TvDatabase db = TvDatabase.openRw(file, true)) {
            insertOrder(db, "tx-1", "CHARGE_NOT_SUBMITTED", null);
            // Committed transaction persists both writes.
            db.inTransaction(() -> {
                db.execute("INSERT INTO tv_meta(key,int_value) VALUES('tx-a',1)");
                db.execute("INSERT INTO tv_meta(key,int_value) VALUES('tx-b',2)");
                return null;
            });
            assertEquals(2L, db.queryLong("SELECT COUNT(*) FROM tv_meta WHERE key IN ('tx-a','tx-b')"));
            // Failing transaction rolls back completely (no partial writes survive).
            assertThrows(SQLException.class, () -> db.inTransaction(() -> {
                db.execute("INSERT INTO tv_meta(key,int_value) VALUES('tx-c',3)");
                db.execute("INSERT INTO tv_meta(key,int_value) VALUES('tx-a',9)");
                return null;
            }));
            assertEquals(0L, db.queryLong("SELECT COUNT(*) FROM tv_meta WHERE key='tx-c'"));
            // Nested transaction is rejected fail-closed.
            assertThrows(SQLException.class, () -> db.inTransaction(() -> {
                db.inTransaction(() -> null);
                return null;
            }));
        }
    }

    @Test
    void schemaMismatchDetectedBeforeUse() throws Exception {
        Path file = temp.resolve("drift.db");
        // Hand-built database with user_version=1 but a wrong tv_orders shape.
        try (java.sql.Connection c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file)) {
            try (java.sql.Statement st = c.createStatement()) {
                st.execute("CREATE TABLE tv_orders(stable_order_id TEXT PRIMARY KEY)");
                st.execute("PRAGMA user_version=1");
            }
        }
        assertThrows(SQLException.class, () -> TvDatabase.openRw(file, true));
    }

    @Test
    void consumeUnconfirmedKeepsWriteOnceBeforeMarker() throws Exception {
        Path file = temp.resolve("consume.db");
        try (TvDatabase db = TvDatabase.openRw(file, false)) {
            insertFurniture(db, "place-c1", "PLACE", "RESERVED", null);
            db.execute("UPDATE tv_furniture_ops SET state='CONSUME_INTENT', before_marker_state='KNOWN_MATCH', "
                    + "before_marker_value='marker-v1', consume_seq=7, save_nonce='n1', "
                    + "consume_save_state='INTENT', row_version=row_version+1, updated_at_ms=2000 "
                    + "WHERE op_id='place-c1'");
            // Manager transition: state + save-state only; write-once marker untouched.
            db.execute("UPDATE tv_furniture_ops SET state='CONSUME_UNCONFIRMED', consume_save_state='UNCONFIRMED', "
                    + "row_version=row_version+1, updated_at_ms=3000 WHERE op_id='place-c1'");
            var rows = db.query("SELECT state, before_marker_state, before_marker_value, consume_save_state "
                    + "FROM tv_furniture_ops WHERE op_id='place-c1'");
            assertEquals("CONSUME_UNCONFIRMED", String.valueOf(rows.get(0).get("state")));
            assertEquals("KNOWN_MATCH", String.valueOf(rows.get(0).get("before_marker_state")));
            assertEquals("marker-v1", String.valueOf(rows.get(0).get("before_marker_value")));
            assertEquals("UNCONFIRMED", String.valueOf(rows.get(0).get("consume_save_state")));
            // Rewriting the write-once marker column is trigger-rejected.
            assertThrows(SQLException.class, () -> db.execute(
                    "UPDATE tv_furniture_ops SET before_marker_state='UNKNOWN_OR_MISMATCH' WHERE op_id='place-c1'"));
        }
    }

    @Test
    void allStatesRepresentativeMatrix() throws Exception {
        Path file = temp.resolve("matrix.db");
        try (TvDatabase db = TvDatabase.openRw(file, true)) {
            // Orders: every state inserts with its representative column combination.
            for (String state : List.of("CHARGE_NOT_SUBMITTED", "CHARGE_SUBMITTED", "CHARGED_DELIVERY_PENDING",
                    "DELIVERY_SUBMITTED", "DELIVERED", "REJECTED")) {
                insertOrder(db, "mx-o-" + state, state, null);
            }
            Map<String, Object> refund = new LinkedHashMap<>();
            refund.put("charge_attempt_state", "SUBMITTED");
            refund.put("cas_charge_reservations", 1);
            refund.put("charge_submitted_deployment_id", "dep-1");
            refund.put("charge_submitted_control_epoch", 1);
            refund.put("ledger_op_id", "ledger-mx-r");
            refund.put("refund_attempt_state", "SUBMITTED");
            insertOrder(db, "mx-o-REFUND_SUBMITTED", "REFUND_SUBMITTED", refund);
            Map<String, Object> conflict = new LinkedHashMap<>(refund);
            conflict.put("ledger_op_id", "ledger-mx-c");
            conflict.put("conflict_detail_json", "probe");
            insertOrder(db, "mx-o-CONFLICT_ISOLATED", "CONFLICT_ISOLATED", conflict);
            List<RecoveryClassifier.TableCounts> counts = db.classifyCounts("boot-new");
            var orders = counts.stream().filter(c -> c.table().equals("tv_orders")).findFirst().orElseThrow();
            assertEquals(5, orders.uOld());
            assertEquals(1, orders.iClassified());
            assertEquals(2, orders.tClean());
        }
    }

    @Test
    void playbackOpLogRecordsFinalityOnce() throws Exception {
        Path file = temp.resolve("playback-log.db");
        try (TvDatabase db = TvDatabase.openRw(file, false)) {
            assertFalse(db.hasPlaybackOpRecord("play-op-1"));
            db.recordPlaybackOp("play-op-1", "tv-1", 1234L);
            assertTrue(db.hasPlaybackOpRecord("play-op-1"));
            // Re-recording the same op_id is a no-op (primary key), never a second row.
            db.recordPlaybackOp("play-op-1", "tv-1", 9999L);
            assertEquals(1L, db.queryLong("SELECT COUNT(*) FROM tv_playback_op_log WHERE op_id='play-op-1'"));
            assertEquals(1234L, db.queryLong(
                    "SELECT recorded_at_ms FROM tv_playback_op_log WHERE op_id='play-op-1'"));
            // Existing tables keep their exact column counts (orders 52 / furniture 55).
            assertEquals(52, db.columnNames("tv_orders").size());
            assertEquals(55, db.columnNames("tv_furniture_ops").size());
        }
    }

    @Test
    void readOnlyImmutableRejectsWrites() throws Exception {
        Path file = temp.resolve("ro.db");
        try (TvDatabase db = TvDatabase.openRw(file, true)) {
            insertOrder(db, "o-ro", "REJECTED", null);
            var cp = db.walCheckpointTruncate();
            assertEquals(0L, cp.busy());
        }
        // Ensure sidecars are gone/empty after checkpoint + close before immutable open.
        Files.deleteIfExists(Path.of(file + "-wal"));
        Files.deleteIfExists(Path.of(file + "-shm"));
        try (TvDatabase ro = TvDatabase.openReadOnlyImmutable(file, true)) {
            assertTrue(ro.isReadOnly());
            assertEquals(1L, ro.queryLong("SELECT COUNT(*) FROM tv_orders WHERE stable_order_id='o-ro'"));
            assertThrows(SQLException.class,
                    () -> ro.execute("UPDATE tv_orders SET state='DELIVERED' WHERE stable_order_id='o-ro'"));
            var cp = ro.walCheckpointTruncate();
            assertTrue(cp.skippedReadonly());
            var counts = ro.classifyCounts("boot-new");
            assertEquals(3, counts.size());
            assertEquals(1, counts.stream().mapToInt(RecoveryClassifier.TableCounts::tClean).sum());
        }
    }
}
