package dev.fugu.tv.db;

import dev.fugu.tv.config.RecoveryClassifier;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * SQLite store for Fugu TV (schema v1, user_version=1).
 * General JAR: 8 core tables + tv_meta = 9 tables total (tv_furniture_ops,
 * tv_installations, tv_queue_items, tv_orders, tv_public_history,
 * tv_spatial_locks, tv_actor_sessions, and tv_playback_op_log, which records
 * finalized playback operations for later playback-finality confirmation
 * lookups). Verify JAR additionally creates tv_verify_funding_ops
 * (singleton_slot=1), for 10 tables in total.
 * All state CHECKs (SQLite 3-valued logic guarded with IS NOT NULL) and
 * BEFORE UPDATE triggers (immutable / write-once / monotone / attempt-state /
 * isolation-no-resurrect / terminal-freeze, NULL-safe IS NOT) are generated
 * from the full column lists so coverage is exhaustive by construction.
 */
public final class TvDatabase implements AutoCloseable {

    public record CheckpointResult(long busy, long log, long checkpointed, boolean skippedReadonly) {}

    public static final List<String> ORDER_COLUMNS = List.of(
            "stable_order_id", "process_boot_id", "buyer_uuid", "recipient_uuid", "quote_request_id",
            "submit_request_id", "provider_id", "trader_id", "sku_id", "quantity", "currency_id",
            "currency_scale", "unit_price_minor", "delivery_currency_id", "delivery_amount_minor",
            "catalog_generation", "terms_fingerprint", "quote_id", "quote_expires_at_ms", "charge_idem_key",
            "delivery_idem_key", "refund_idem_key", "reserved_deployment_id", "reserved_control_epoch",
            "charge_submitted_deployment_id", "charge_submitted_control_epoch", "delivery_submitted_deployment_id",
            "delivery_submitted_control_epoch", "charge_reason", "refund_reason", "delivery_payload_json",
            "issued_token", "delivery_type", "origin_channel", "row_version", "attempt_epoch",
            "cas_charge_reservations", "cas_delivery_reservations", "charge_attempt_state", "delivery_attempt_state",
            "refund_attempt_state", "state", "confirmed_terminal_state", "conflict_detail_json", "delivery_mode",
            "ledger_op_id", "delivery_op_id", "entitlement_id", "refund_op_id", "reject_reason",
            "created_at_ms", "updated_at_ms");

    public static final List<String> FURNITURE_COLUMNS = List.of(
            "op_id", "tv_id", "op_type", "origin_channel", "process_boot_id", "fence_seq", "actor_type",
            "actor_id", "actor_uuid", "owner_uuid", "placement_token", "source_place_op_id",
            "source_placement_token", "issued_token", "item_fingerprint", "consume_slot", "save_nonce",
            "protection_auth_digest", "before_marker_state", "before_marker_value", "consume_save_state",
            "consume_evidence_json", "consume_seq", "reserved_deployment_id", "reserved_control_epoch",
            "submitted_deployment_id", "submitted_control_epoch", "cas_delivery_reservations",
            "delivery_attempt_state", "size_type", "mount_type", "world", "world_uuid",
            "installation_generation", "x", "y", "z", "facing", "before_state", "after_state",
            "return_recipient_uuid", "return_item_b64", "return_payload_json", "return_currency_id",
            "return_amount_minor", "delivery_type", "delivery_idem_key", "delivery_op_id", "entitlement_id",
            "state", "confirmed_terminal_state", "conflict_detail_json", "row_version", "created_at_ms",
            "updated_at_ms");

    /** Playback-operation finality log (Wave 2A Round-2 B3-support): one row per finalized playback op. */
    public static final List<String> PLAYBACK_OP_LOG_COLUMNS = List.of(
            "op_id", "tv_id", "recorded_at_ms");

    public static final List<String> FUNDING_COLUMNS = List.of(
            "singleton_slot", "process_boot_id", "fund_key", "outer_run_id", "stage", "player_uuid", "reason",
            "currency_id", "currency_scale", "amount_minor", "before_balance_minor",
            "expected_after_balance_minor", "after_balance_minor", "idempotency_key", "reserved_deployment_id",
            "reserved_control_epoch", "submitted_deployment_id", "submitted_control_epoch",
            "cas_submit_reservations", "fund_attempt_state", "state", "confirmed_terminal_state", "row_version",
            "ledger_op_id", "conflict_detail_json", "created_at_ms", "updated_at_ms");

    private final Connection conn;
    private final boolean verifyCompiled;
    private final boolean readOnly;
    private final Path file;

    private TvDatabase(Connection conn, boolean verifyCompiled, boolean readOnly, Path file) {
        this.conn = conn;
        this.verifyCompiled = verifyCompiled;
        this.readOnly = readOnly;
        this.file = file;
    }

    public static TvDatabase openRw(Path file, boolean verifyCompiled) throws SQLException, IOException {
        ensureDriver();
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
        TvDatabase db = new TvDatabase(c, verifyCompiled, false, file);
        try {
            try (Statement st = c.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=FULL");
                st.execute("PRAGMA foreign_keys=ON");
                st.execute("PRAGMA busy_timeout=5000");
            }
            db.initSchemaRw();
            db.validateSchema();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
                if (!rs.next() || !"ok".equals(rs.getString(1))) {
                    throw new SQLException("integrity_check failed");
                }
            }
            return db;
        } catch (SQLException | RuntimeException e) {
            try { c.close(); } catch (SQLException ignored) {}
            throw e;
        }
    }

    /** Read-only immutable open: RFC8089 URI mode=ro&immutable=1 + query_only=ON (no WAL/lock creation). */
    public static TvDatabase openReadOnlyImmutable(Path file, boolean verifyCompiled)
            throws SQLException, IOException {
        ensureDriver();
        // Real-path open boundary: symlinks/junctions are resolved before the immutable open so a
        // path-swapped file cannot redirect the read-only inspection to a different database.
        Path real = file.toRealPath();
        String url = "jdbc:sqlite:" + real.toUri() + "?mode=ro&immutable=1";
        Connection c = DriverManager.getConnection(url);
        TvDatabase db = new TvDatabase(c, verifyCompiled, true, real);
        try {
            try (Statement st = c.createStatement()) {
                st.execute("PRAGMA query_only=ON");
            }
            long v = db.queryLong("PRAGMA user_version");
            if (v != 1L) {
                throw new SQLException("unexpected user_version=" + v);
            }
            db.validateSchema();
            return db;
        } catch (SQLException | RuntimeException e) {
            try { c.close(); } catch (SQLException ignored) {}
            throw e;
        }
    }

    /** Writer-only transaction unit executed between BEGIN IMMEDIATE and COMMIT/ROLLBACK. */
    @FunctionalInterface
    public interface TxWork<T> {
        T run() throws SQLException;
    }

    private boolean inTransaction;

    /**
     * Runs {@code work} atomically on the single writer connection: BEGIN IMMEDIATE, then COMMIT
     * on success or ROLLBACK on any exception. Nested transactions are rejected (fail-closed);
     * callers must already run on the writer thread (or accept serialization on this monitor).
     */
    public synchronized <T> T inTransaction(TxWork<T> work) throws SQLException {
        if (readOnly) {
            throw new SQLException("read-only database");
        }
        if (work == null) {
            throw new SQLException("transaction work is null");
        }
        if (inTransaction) {
            throw new SQLException("nested transaction rejected");
        }
        inTransaction = true;
        try (Statement st = conn.createStatement()) {
            st.execute("BEGIN IMMEDIATE");
        } catch (SQLException e) {
            inTransaction = false;
            throw e;
        }
        try {
            T result = work.run();
            try (Statement st = conn.createStatement()) {
                st.execute("COMMIT");
            }
            return result;
        } catch (SQLException | RuntimeException e) {
            try (Statement st = conn.createStatement()) {
                st.execute("ROLLBACK");
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            if (e instanceof SQLException sql) {
                throw sql;
            }
            throw new SQLException("transaction failed: " + e.getMessage(), e);
        } finally {
            inTransaction = false;
        }
    }

    /** Expected column lists per table; any drift is a pre-open schema mismatch (fail-closed). */
    private static Map<String, List<String>> expectedColumns(boolean verifyCompiled) {
        Map<String, List<String>> expected = new LinkedHashMap<>();
        expected.put("tv_meta", List.of("key", "int_value"));
        expected.put("tv_furniture_ops", FURNITURE_COLUMNS);
        expected.put("tv_installations", List.of(
                "tv_id", "source_place_op_id", "placement_token", "origin_channel", "size_type", "mount_type",
                "owner_uuid", "owner_name", "world", "world_uuid", "installation_generation", "state",
                "row_version", "x", "y", "z", "facing", "permission_mode", "play_state", "current_media_json",
                "anchor_video_pos_ms", "anchor_server_epoch_ms", "playback_rate", "explicit_seek_seq",
                "timeline_generation", "state_revision", "queue_revision", "created_at_ms", "updated_at_ms"));
        expected.put("tv_queue_items", List.of(
                "tv_id", "seq", "service_candidate", "normalized_id", "live_hint", "title", "duration_sec",
                "thumbnail_url", "access_status", "seekability", "added_by_uuid", "added_at_ms"));
        expected.put("tv_orders", ORDER_COLUMNS);
        expected.put("tv_public_history", List.of(
                "id", "service_candidate", "normalized_id", "live_hint", "title", "duration_sec",
                "thumbnail_url", "access_status", "seekability", "recorded_at_ms"));
        expected.put("tv_spatial_locks", List.of(
                "world_uuid", "x", "y", "z", "lock_kind", "tv_id", "op_id"));
        expected.put("tv_actor_sessions", List.of(
                "actor_uuid", "connection_id", "subscription_generation", "control_epoch", "active_tv_id",
                "target_tv_id", "watch_along", "valid_for_control", "updated_at_ms"));
        expected.put("tv_playback_op_log", PLAYBACK_OP_LOG_COLUMNS);
        if (verifyCompiled) {
            expected.put("tv_verify_funding_ops", FUNDING_COLUMNS);
        }
        return expected;
    }

    /** Detects schema drift before any business read/write uses the database (fail-closed). */
    public synchronized void validateSchema() throws SQLException {
        Map<String, List<String>> expected = expectedColumns(verifyCompiled);
        List<String> actualTables = tableNames();
        for (String table : expected.keySet()) {
            if (!actualTables.contains(table)) {
                throw new SQLException("schema mismatch: missing table " + table);
            }
            List<String> actualCols = columnNames(table);
            if (!actualCols.equals(expected.get(table))) {
                throw new SQLException("schema mismatch: table " + table
                        + " expected columns=" + expected.get(table) + " actual=" + actualCols);
            }
        }
        if (!verifyCompiled && actualTables.contains("tv_verify_funding_ops")) {
            throw new SQLException("schema mismatch: verify funding table present in general database");
        }
    }

    private static void ensureDriver() throws SQLException {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new SQLException("sqlite driver missing", e);
        }
    }

    private void initSchemaRw() throws SQLException {
        long v = queryLong("PRAGMA user_version");
        if (v != 0L && v != 1L) {
            throw new SQLException("unsupported user_version=" + v);
        }
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS tv_meta(key TEXT NOT NULL PRIMARY KEY, int_value INTEGER NOT NULL)");
            st.execute(furnitureTableSql());
            st.execute(installationsTableSql());
            st.execute(queueItemsTableSql());
            st.execute(ordersTableSql());
            st.execute(publicHistoryTableSql());
            st.execute(spatialLocksTableSql());
            st.execute(actorSessionsTableSql());
            st.execute(playbackOpLogTableSql());
            if (verifyCompiled) {
                st.execute(fundingTableSql());
            }
            for (String idx : indexSqls(verifyCompiled)) {
                st.execute(idx);
            }
            for (String trg : triggerSqls(verifyCompiled)) {
                st.execute(trg);
            }
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO tv_meta(key,int_value) VALUES('next_fence_seq',1)")) {
            ps.executeUpdate();
        }
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA user_version=1");
        }
    }

    // ---------------- table DDL ----------------

    static String installationsTableSql() {
        return "CREATE TABLE IF NOT EXISTS tv_installations(tv_id TEXT NOT NULL PRIMARY KEY, "
                + "source_place_op_id TEXT NOT NULL UNIQUE, placement_token TEXT NOT NULL UNIQUE, "
                + "origin_channel TEXT NOT NULL CHECK(origin_channel IN ('VERIFY_ORDER','GENERAL_ORDER')), "
                + "size_type TEXT NOT NULL, mount_type TEXT NOT NULL, owner_uuid TEXT NOT NULL, "
                + "owner_name TEXT NOT NULL, world TEXT NOT NULL, world_uuid TEXT NOT NULL, "
                + "installation_generation INTEGER NOT NULL CHECK(installation_generation >= 1), "
                + "state TEXT NOT NULL CHECK(state IN ('ACTIVE','REMOVING','ISOLATED')), "
                + "row_version INTEGER NOT NULL DEFAULT 1, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, "
                + "facing TEXT NOT NULL, permission_mode TEXT NOT NULL CHECK(permission_mode IN ('OWNER_ONLY','QUEUE_ONLY','EVERYONE')), "
                + "play_state TEXT NOT NULL DEFAULT 'IDLE' CHECK(play_state IN ('IDLE','PLAYING','PAUSED','BUFFERING','ERROR')), "
                + "current_media_json TEXT, anchor_video_pos_ms INTEGER NOT NULL DEFAULT 0 CHECK(anchor_video_pos_ms >= 0), "
                + "anchor_server_epoch_ms INTEGER NOT NULL DEFAULT 0 CHECK(anchor_server_epoch_ms >= 0), "
                + "playback_rate REAL NOT NULL DEFAULT 1.0 CHECK(playback_rate > 0.0 AND playback_rate <= 10.0), "
                + "explicit_seek_seq INTEGER NOT NULL DEFAULT 0 CHECK(explicit_seek_seq >= 0), "
                + "timeline_generation INTEGER NOT NULL DEFAULT 1 CHECK(timeline_generation >= 1), "
                + "state_revision INTEGER NOT NULL DEFAULT 0 CHECK(state_revision >= 0), "
                + "queue_revision INTEGER NOT NULL DEFAULT 0 CHECK(queue_revision >= 0), "
                + "created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, "
                + "FOREIGN KEY(source_place_op_id) REFERENCES tv_furniture_ops(op_id), "
                + "CHECK((play_state='IDLE' AND current_media_json IS NULL) "
                + "OR (play_state IN ('PLAYING','PAUSED') AND current_media_json IS NOT NULL) "
                + "OR (play_state IN ('BUFFERING','ERROR'))))";
    }

    static String queueItemsTableSql() {
        return "CREATE TABLE IF NOT EXISTS tv_queue_items(tv_id TEXT NOT NULL, seq INTEGER NOT NULL, "
                + "service_candidate TEXT NOT NULL, normalized_id TEXT NOT NULL, "
                + "live_hint INTEGER NOT NULL CHECK(live_hint IN (0,1)), title TEXT NOT NULL, "
                + "duration_sec INTEGER NOT NULL CHECK(duration_sec >= 0), thumbnail_url TEXT NOT NULL, "
                + "access_status TEXT NOT NULL, seekability TEXT NOT NULL, added_by_uuid TEXT NOT NULL, "
                + "added_at_ms INTEGER NOT NULL, PRIMARY KEY(tv_id, seq), "
                + "FOREIGN KEY(tv_id) REFERENCES tv_installations(tv_id) ON DELETE CASCADE)";
    }

    static String publicHistoryTableSql() {
        return "CREATE TABLE IF NOT EXISTS tv_public_history(id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "service_candidate TEXT NOT NULL, normalized_id TEXT NOT NULL, "
                + "live_hint INTEGER NOT NULL CHECK(live_hint IN (0,1)), title TEXT NOT NULL, "
                + "duration_sec INTEGER NOT NULL, thumbnail_url TEXT NOT NULL, access_status TEXT NOT NULL, "
                + "seekability TEXT NOT NULL, recorded_at_ms INTEGER NOT NULL)";
    }

    static String spatialLocksTableSql() {
        return "CREATE TABLE IF NOT EXISTS tv_spatial_locks(world_uuid TEXT NOT NULL, x INTEGER NOT NULL, "
                + "y INTEGER NOT NULL, z INTEGER NOT NULL, "
                + "lock_kind TEXT NOT NULL CHECK(lock_kind IN ('OCCUPIED','SUPPORT')), tv_id TEXT NOT NULL, "
                + "op_id TEXT NOT NULL, PRIMARY KEY(world_uuid, x, y, z, lock_kind, tv_id))";
    }

    static String actorSessionsTableSql() {
        return "CREATE TABLE IF NOT EXISTS tv_actor_sessions(actor_uuid TEXT NOT NULL PRIMARY KEY, "
                + "connection_id TEXT NOT NULL, "
                + "subscription_generation INTEGER NOT NULL CHECK(subscription_generation >= 0), "
                + "control_epoch INTEGER NOT NULL CHECK(control_epoch >= 1), active_tv_id TEXT, target_tv_id TEXT, "
                + "watch_along INTEGER NOT NULL CHECK(watch_along IN (0,1)), "
                + "valid_for_control INTEGER NOT NULL CHECK(valid_for_control IN (0,1)), "
                + "updated_at_ms INTEGER NOT NULL)";
    }

    static String playbackOpLogTableSql() {
        return "CREATE TABLE IF NOT EXISTS tv_playback_op_log(op_id TEXT NOT NULL PRIMARY KEY, "
                + "tv_id TEXT NOT NULL, recorded_at_ms INTEGER NOT NULL)";
    }

    static String ordersTableSql() {
        String o1 = "CHECK((charge_attempt_state='NONE' AND cas_charge_reservations=0 AND charge_submitted_deployment_id IS NULL AND charge_submitted_control_epoch IS NULL) "
                + "OR (charge_attempt_state IN ('SUBMITTED','INDETERMINATE_EVER') AND cas_charge_reservations=1 AND charge_submitted_deployment_id IS NOT NULL AND charge_submitted_control_epoch IS NOT NULL AND charge_submitted_deployment_id=reserved_deployment_id AND charge_submitted_control_epoch=reserved_control_epoch))";
        String o2 = "CHECK((delivery_attempt_state='NONE' AND cas_delivery_reservations=0 AND delivery_submitted_deployment_id IS NULL AND delivery_submitted_control_epoch IS NULL) "
                + "OR (delivery_attempt_state IN ('SUBMITTED','INDETERMINATE_EVER') AND cas_delivery_reservations=1 AND delivery_submitted_deployment_id IS NOT NULL AND delivery_submitted_control_epoch IS NOT NULL AND delivery_submitted_deployment_id=reserved_deployment_id AND delivery_submitted_control_epoch=reserved_control_epoch))";
        String ocross = "CHECK((delivery_attempt_state='NONE' OR (charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL)) "
                + "AND (refund_attempt_state='NONE' OR (charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL AND delivery_attempt_state<>'INDETERMINATE_EVER' AND delivery_op_id IS NULL AND entitlement_id IS NULL)) "
                + "AND (ledger_op_id IS NULL OR (charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1)) "
                + "AND (delivery_op_id IS NULL OR (delivery_attempt_state='SUBMITTED' AND cas_delivery_reservations=1)) "
                + "AND (entitlement_id IS NULL OR (delivery_attempt_state='SUBMITTED' AND cas_delivery_reservations=1 AND delivery_op_id IS NOT NULL)) "
                + "AND (refund_op_id IS NULL OR (refund_attempt_state='SUBMITTED' AND charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL AND delivery_attempt_state<>'INDETERMINATE_EVER' AND delivery_op_id IS NULL AND entitlement_id IS NULL)))";
        String c1 = "state='CHARGE_NOT_SUBMITTED' AND charge_attempt_state='NONE' AND cas_charge_reservations=0 AND delivery_attempt_state='NONE' AND cas_delivery_reservations=0 AND refund_attempt_state='NONE' AND ledger_op_id IS NULL AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_op_id IS NULL AND confirmed_terminal_state IS NULL";
        String c2 = "state='CHARGE_SUBMITTED' AND charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND delivery_attempt_state='NONE' AND cas_delivery_reservations=0 AND refund_attempt_state='NONE' AND ledger_op_id IS NULL AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_op_id IS NULL AND confirmed_terminal_state IS NULL";
        String c3 = "charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL AND delivery_attempt_state='NONE' AND cas_delivery_reservations=0 AND refund_attempt_state='NONE' AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_op_id IS NULL AND confirmed_terminal_state IS NULL";
        String c5 = "charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL AND delivery_attempt_state='SUBMITTED' AND cas_delivery_reservations=1 AND refund_attempt_state='NONE' AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_op_id IS NULL AND confirmed_terminal_state IS NULL";
        String c6 = "charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL AND delivery_attempt_state='SUBMITTED' AND cas_delivery_reservations=1 AND delivery_op_id IS NOT NULL AND entitlement_id IS NOT NULL AND refund_attempt_state='NONE' AND refund_op_id IS NULL AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='DELIVERED'";
        String c7 = "charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL AND delivery_attempt_state IN ('SUBMITTED','INDETERMINATE_EVER') AND cas_delivery_reservations=1 AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_attempt_state='NONE' AND refund_op_id IS NULL AND confirmed_terminal_state IS NULL";
        String c8 = "state='CHARGE_INDETERMINATE_ISOLATED' AND charge_attempt_state='INDETERMINATE_EVER' AND cas_charge_reservations=1 AND delivery_attempt_state='NONE' AND cas_delivery_reservations=0 AND refund_attempt_state='NONE' AND ledger_op_id IS NULL AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_op_id IS NULL AND confirmed_terminal_state IS NULL";
        String c9 = "charge_attempt_state IN ('NONE','SUBMITTED') AND delivery_attempt_state='NONE' AND cas_delivery_reservations=0 AND refund_attempt_state='NONE' AND ledger_op_id IS NULL AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_op_id IS NULL AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='REJECTED'";
        String c10 = "charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL AND delivery_attempt_state<>'INDETERMINATE_EVER' AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_attempt_state IN ('SUBMITTED','INDETERMINATE_EVER') AND refund_op_id IS NULL AND confirmed_terminal_state IS NULL";
        String c11 = "charge_attempt_state='SUBMITTED' AND cas_charge_reservations=1 AND ledger_op_id IS NOT NULL AND delivery_attempt_state<>'INDETERMINATE_EVER' AND delivery_op_id IS NULL AND entitlement_id IS NULL AND refund_attempt_state='SUBMITTED' AND refund_op_id IS NOT NULL AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='REFUNDED'";
        String o3 = "CHECK((" + c1 + ") OR (" + c2 + ") OR (state='CHARGED_DELIVERY_PENDING' AND " + c3 + ") OR (state='MAIL_NOT_SENT_ISOLATED' AND " + c3 + ") "
                + "OR (" + "state='DELIVERY_SUBMITTED' AND " + c5 + ") OR (state='DELIVERED' AND " + c6 + ") "
                + "OR (state='MAIL_PENDING_ISOLATED' AND " + c7 + ") OR (" + c8 + ") OR (state='REJECTED' AND " + c9 + ") "
                + "OR (state='REFUND_SUBMITTED' AND " + c10 + ") OR (state='REFUNDED' AND " + c11 + ") "
                + "OR (state='CONFLICT_ISOLATED' AND confirmed_terminal_state IS NULL AND conflict_detail_json IS NOT NULL) "
                + "OR (state='CONFLICT_TERMINAL_RECONCILE_REQUIRED' AND confirmed_terminal_state IS NOT NULL AND conflict_detail_json IS NOT NULL AND "
                + "((confirmed_terminal_state='DELIVERED' AND " + c6 + ") OR (confirmed_terminal_state='REFUNDED' AND " + c11 + ") OR (confirmed_terminal_state='REJECTED' AND " + c9 + "))))";
        return "CREATE TABLE IF NOT EXISTS tv_orders(stable_order_id TEXT NOT NULL PRIMARY KEY, process_boot_id TEXT NOT NULL, "
                + "buyer_uuid TEXT NOT NULL, recipient_uuid TEXT NOT NULL, quote_request_id TEXT NOT NULL, submit_request_id TEXT NOT NULL, "
                + "provider_id TEXT NOT NULL, trader_id TEXT NOT NULL, sku_id TEXT NOT NULL, quantity INTEGER NOT NULL CHECK(quantity=1), "
                + "currency_id TEXT NOT NULL CHECK(currency_id='fugu_coin'), currency_scale INTEGER NOT NULL CHECK(currency_scale=2), "
                + "unit_price_minor INTEGER NOT NULL CHECK(unit_price_minor>0), "
                + "delivery_currency_id TEXT NOT NULL CHECK(delivery_currency_id='fugu_coin'), "
                + "delivery_amount_minor INTEGER NOT NULL CHECK(delivery_amount_minor=0), "
                + "catalog_generation TEXT NOT NULL, terms_fingerprint TEXT NOT NULL, quote_id TEXT NOT NULL UNIQUE, "
                + "quote_expires_at_ms INTEGER NOT NULL, charge_idem_key TEXT NOT NULL UNIQUE, delivery_idem_key TEXT NOT NULL UNIQUE, "
                + "refund_idem_key TEXT NOT NULL UNIQUE, reserved_deployment_id TEXT NOT NULL, "
                + "reserved_control_epoch INTEGER NOT NULL CHECK(reserved_control_epoch>=1), "
                + "charge_submitted_deployment_id TEXT, charge_submitted_control_epoch INTEGER, "
                + "delivery_submitted_deployment_id TEXT, delivery_submitted_control_epoch INTEGER, "
                + "charge_reason TEXT NOT NULL, refund_reason TEXT NOT NULL, delivery_payload_json TEXT NOT NULL, "
                + "issued_token TEXT NOT NULL UNIQUE, delivery_type TEXT NOT NULL CHECK(delivery_type='item'), "
                + "origin_channel TEXT NOT NULL CHECK(origin_channel IN ('VERIFY_ORDER','GENERAL_ORDER')), "
                + "row_version INTEGER NOT NULL DEFAULT 1, attempt_epoch INTEGER NOT NULL DEFAULT 0, "
                + "cas_charge_reservations INTEGER NOT NULL DEFAULT 0 CHECK(cas_charge_reservations IN (0,1)), "
                + "cas_delivery_reservations INTEGER NOT NULL DEFAULT 0 CHECK(cas_delivery_reservations IN (0,1)), "
                + "charge_attempt_state TEXT NOT NULL CHECK(charge_attempt_state IN ('NONE','SUBMITTED','INDETERMINATE_EVER')), "
                + "delivery_attempt_state TEXT NOT NULL CHECK(delivery_attempt_state IN ('NONE','SUBMITTED','INDETERMINATE_EVER')), "
                + "refund_attempt_state TEXT NOT NULL CHECK(refund_attempt_state IN ('NONE','SUBMITTED','INDETERMINATE_EVER')), "
                + "state TEXT NOT NULL CHECK(state IN ('CHARGE_NOT_SUBMITTED','CHARGE_SUBMITTED','CHARGED_DELIVERY_PENDING','DELIVERY_SUBMITTED','DELIVERED','REJECTED','CHARGE_INDETERMINATE_ISOLATED','MAIL_NOT_SENT_ISOLATED','MAIL_PENDING_ISOLATED','REFUND_SUBMITTED','REFUNDED','CONFLICT_ISOLATED','CONFLICT_TERMINAL_RECONCILE_REQUIRED')), "
                + "confirmed_terminal_state TEXT CHECK(confirmed_terminal_state IS NULL OR confirmed_terminal_state IN ('DELIVERED','REFUNDED','REJECTED')), "
                + "conflict_detail_json TEXT, delivery_mode TEXT NOT NULL, ledger_op_id TEXT, delivery_op_id TEXT, "
                + "entitlement_id TEXT, refund_op_id TEXT, reject_reason TEXT, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, "
                + o1 + ", " + o2 + ", " + ocross + ", " + o3 + ")";
    }

    static String furnitureTableSql() {
        String check1 = "CHECK(op_type<>'PLACE' OR (placement_token IS NOT NULL AND source_place_op_id IS NULL AND source_placement_token IS NULL "
                + "AND actor_type='PLAYER' AND actor_uuid IS NOT NULL AND actor_uuid=owner_uuid AND delivery_attempt_state='NONE' AND cas_delivery_reservations=0 "
                + "AND reserved_deployment_id IS NULL AND reserved_control_epoch IS NULL AND submitted_deployment_id IS NULL AND submitted_control_epoch IS NULL "
                + "AND delivery_op_id IS NULL AND entitlement_id IS NULL AND return_recipient_uuid IS NULL AND issued_token IS NULL AND delivery_idem_key IS NULL "
                + "AND return_item_b64 IS NULL AND return_payload_json IS NULL AND return_currency_id IS NULL AND return_amount_minor IS NULL AND delivery_type IS NULL))";
        String check2 = "CHECK(op_type<>'PICKUP' OR (actor_type='PLAYER' AND actor_uuid IS NOT NULL AND actor_uuid=owner_uuid))";
        String check3 = "CHECK(op_type<>'ADMIN_REMOVE_RETURN' OR ((actor_type='CONSOLE' AND actor_uuid IS NULL) OR (actor_type='PLAYER' AND actor_uuid IS NOT NULL)))";
        String check4 = "CHECK(op_type NOT IN ('PICKUP','ADMIN_REMOVE_RETURN') OR (source_place_op_id IS NOT NULL AND source_placement_token IS NOT NULL "
                + "AND source_place_op_id<>op_id AND return_recipient_uuid IS NOT NULL AND return_recipient_uuid=owner_uuid AND issued_token IS NOT NULL "
                + "AND source_placement_token<>issued_token AND delivery_idem_key IS NOT NULL AND return_item_b64 IS NOT NULL AND return_payload_json IS NOT NULL "
                + "AND return_currency_id IS NOT NULL AND return_currency_id='fugu_coin' AND return_amount_minor IS NOT NULL AND return_amount_minor=0 "
                + "AND delivery_type IS NOT NULL AND delivery_type='item' AND reserved_deployment_id IS NOT NULL AND reserved_control_epoch IS NOT NULL "
                + "AND reserved_control_epoch>=1 AND placement_token IS NULL AND consume_slot IS NULL AND before_marker_state IS NULL AND before_marker_value IS NULL "
                + "AND consume_save_state IS NULL AND consume_seq IS NULL AND save_nonce IS NULL AND consume_evidence_json IS NULL))";
        String check5 = "CHECK(((delivery_attempt_state='NONE' AND cas_delivery_reservations=0 AND submitted_deployment_id IS NULL AND submitted_control_epoch IS NULL AND delivery_op_id IS NULL AND entitlement_id IS NULL) "
                + "OR (delivery_attempt_state IN ('SUBMITTED','INDETERMINATE_EVER') AND cas_delivery_reservations=1 AND submitted_deployment_id IS NOT NULL AND submitted_control_epoch IS NOT NULL AND reserved_deployment_id IS NOT NULL AND submitted_deployment_id=reserved_deployment_id AND submitted_control_epoch=reserved_control_epoch)) "
                + "AND (delivery_op_id IS NULL OR (delivery_attempt_state='SUBMITTED' AND cas_delivery_reservations=1)) "
                + "AND (entitlement_id IS NULL OR (delivery_attempt_state='SUBMITTED' AND cas_delivery_reservations=1 AND delivery_op_id IS NOT NULL)))";
        String beforeOk = "(before_marker_state IS NULL OR before_marker_state IN ('INITIAL_ABSENT','KNOWN_MATCH'))";
        String beforeReq = "(before_marker_state IS NOT NULL AND before_marker_state IN ('INITIAL_ABSENT','KNOWN_MATCH') AND consume_seq IS NOT NULL AND save_nonce IS NOT NULL)";
        String placeCompleted = "op_type='PLACE' AND " + beforeReq + " AND consume_evidence_json IS NOT NULL AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='COMPLETED'";
        String pickupCompleted = "op_type IN ('PICKUP','ADMIN_REMOVE_RETURN') AND delivery_attempt_state='SUBMITTED' AND cas_delivery_reservations=1 AND delivery_op_id IS NOT NULL AND entitlement_id IS NOT NULL AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='COMPLETED'";
        String rolled = "op_type='PLACE' AND " + beforeOk + " AND consume_evidence_json IS NULL AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='ROLLED_BACK'";
        String pickupNone = "op_type IN ('PICKUP','ADMIN_REMOVE_RETURN') AND delivery_attempt_state='NONE' AND cas_delivery_reservations=0 AND delivery_op_id IS NULL AND entitlement_id IS NULL AND confirmed_terminal_state IS NULL";
        String check6 = "CHECK("
                + "(state='RESERVED' AND op_type='PLACE' AND " + beforeOk + " AND consume_seq IS NULL AND save_nonce IS NULL AND consume_evidence_json IS NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='CONSUME_UNCONFIRMED' AND op_type='PLACE' AND consume_evidence_json IS NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='CONSUME_INTENT' AND op_type='PLACE' AND " + beforeReq + " AND consume_evidence_json IS NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='CONSUME_CONFIRMED' AND op_type='PLACE' AND " + beforeReq + " AND consume_evidence_json IS NOT NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='ACTIVATED' AND op_type='PLACE' AND " + beforeReq + " AND consume_evidence_json IS NOT NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='INTENT_RECORDED' AND " + pickupNone + ") OR "
                + "(state='WORLD_UPDATED' AND " + pickupNone + ") OR "
                + "(state='DELIVERY_NOT_SENT_ISOLATED' AND " + pickupNone + ") OR "
                + "(state='DELIVERY_SUBMITTED' AND op_type IN ('PICKUP','ADMIN_REMOVE_RETURN') AND delivery_attempt_state='SUBMITTED' AND cas_delivery_reservations=1 AND delivery_op_id IS NULL AND entitlement_id IS NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='DELIVERY_PENDING_ISOLATED' AND op_type IN ('PICKUP','ADMIN_REMOVE_RETURN') AND delivery_attempt_state IN ('SUBMITTED','INDETERMINATE_EVER') AND cas_delivery_reservations=1 AND delivery_op_id IS NULL AND entitlement_id IS NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='COMPLETED' AND ((" + placeCompleted + ") OR (" + pickupCompleted + "))) OR "
                + "(state='ROLLED_BACK' AND " + rolled + ") OR "
                + "(state='CONFLICT_ISOLATED' AND confirmed_terminal_state IS NULL AND conflict_detail_json IS NOT NULL) OR "
                + "(state='CONFLICT_TERMINAL_RECONCILE_REQUIRED' AND confirmed_terminal_state IS NOT NULL AND conflict_detail_json IS NOT NULL AND ((" + placeCompleted + ") OR (" + pickupCompleted + ") OR (" + rolled + "))))";
        return "CREATE TABLE IF NOT EXISTS tv_furniture_ops(op_id TEXT NOT NULL PRIMARY KEY, tv_id TEXT NOT NULL, "
                + "op_type TEXT NOT NULL CHECK(op_type IN ('PLACE','PICKUP','ADMIN_REMOVE_RETURN')), "
                + "origin_channel TEXT NOT NULL CHECK(origin_channel IN ('VERIFY_ORDER','GENERAL_ORDER')), "
                + "process_boot_id TEXT NOT NULL, fence_seq INTEGER NOT NULL, "
                + "actor_type TEXT NOT NULL CHECK(actor_type IN ('PLAYER','CONSOLE')), actor_id TEXT NOT NULL, actor_uuid TEXT, "
                + "owner_uuid TEXT NOT NULL, placement_token TEXT, source_place_op_id TEXT, source_placement_token TEXT, "
                + "issued_token TEXT, item_fingerprint TEXT, consume_slot INTEGER, save_nonce TEXT, protection_auth_digest TEXT, "
                + "before_marker_state TEXT CHECK(before_marker_state IS NULL OR before_marker_state IN ('INITIAL_ABSENT','KNOWN_MATCH','UNKNOWN_OR_MISMATCH')), "
                + "before_marker_value TEXT, consume_save_state TEXT, consume_evidence_json TEXT, consume_seq INTEGER, "
                + "reserved_deployment_id TEXT, reserved_control_epoch INTEGER, submitted_deployment_id TEXT, submitted_control_epoch INTEGER, "
                + "cas_delivery_reservations INTEGER NOT NULL DEFAULT 0 CHECK(cas_delivery_reservations IN (0,1)), "
                + "delivery_attempt_state TEXT NOT NULL DEFAULT 'NONE' CHECK(delivery_attempt_state IN ('NONE','SUBMITTED','INDETERMINATE_EVER')), "
                + "size_type TEXT NOT NULL, mount_type TEXT NOT NULL, world TEXT NOT NULL, world_uuid TEXT NOT NULL, "
                + "installation_generation INTEGER NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, facing TEXT NOT NULL, "
                + "before_state TEXT, after_state TEXT, return_recipient_uuid TEXT, return_item_b64 TEXT, return_payload_json TEXT, "
                + "return_currency_id TEXT, return_amount_minor INTEGER, delivery_type TEXT, delivery_idem_key TEXT UNIQUE, "
                + "delivery_op_id TEXT, entitlement_id TEXT, "
                + "state TEXT NOT NULL CHECK(state IN ('RESERVED','CONSUME_INTENT','CONSUME_CONFIRMED','CONSUME_UNCONFIRMED','ACTIVATED','INTENT_RECORDED','WORLD_UPDATED','DELIVERY_SUBMITTED','DELIVERY_NOT_SENT_ISOLATED','DELIVERY_PENDING_ISOLATED','COMPLETED','ROLLED_BACK','CONFLICT_ISOLATED','CONFLICT_TERMINAL_RECONCILE_REQUIRED')), "
                + "confirmed_terminal_state TEXT CHECK(confirmed_terminal_state IS NULL OR confirmed_terminal_state IN ('COMPLETED','ROLLED_BACK')), "
                + "conflict_detail_json TEXT, row_version INTEGER NOT NULL DEFAULT 1, created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, "
                + "FOREIGN KEY(source_place_op_id) REFERENCES tv_furniture_ops(op_id), "
                + check1 + ", " + check2 + ", " + check3 + ", " + check4 + ", " + check5 + ", " + check6 + ")";
    }

    static String fundingTableSql() {
        String f1 = "CHECK(((fund_attempt_state='NONE' AND cas_submit_reservations=0 AND submitted_deployment_id IS NULL AND submitted_control_epoch IS NULL AND ledger_op_id IS NULL AND after_balance_minor IS NULL) "
                + "OR (fund_attempt_state IN ('SUBMITTED','INDETERMINATE_EVER') AND cas_submit_reservations=1 AND submitted_deployment_id IS NOT NULL AND submitted_control_epoch IS NOT NULL AND submitted_deployment_id=reserved_deployment_id AND submitted_control_epoch=reserved_control_epoch)) "
                + "AND (ledger_op_id IS NULL OR (fund_attempt_state='SUBMITTED' AND cas_submit_reservations=1)) "
                + "AND (after_balance_minor IS NULL OR (fund_attempt_state='SUBMITTED' AND cas_submit_reservations=1 AND ledger_op_id IS NOT NULL)))";
        String committed = "fund_attempt_state='SUBMITTED' AND cas_submit_reservations=1 AND ledger_op_id IS NOT NULL AND after_balance_minor IS NOT NULL AND after_balance_minor=expected_after_balance_minor AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='FUND_COMMITTED'";
        String failed = "fund_attempt_state='SUBMITTED' AND cas_submit_reservations=1 AND ledger_op_id IS NULL AND after_balance_minor IS NULL AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='FUND_FAILED'";
        String cancelled = "fund_attempt_state='NONE' AND cas_submit_reservations=0 AND ledger_op_id IS NULL AND after_balance_minor IS NULL AND confirmed_terminal_state IS NOT NULL AND confirmed_terminal_state='FUND_CANCELLED'";
        String f2 = "CHECK("
                + "(state='FUND_NOT_SUBMITTED' AND fund_attempt_state='NONE' AND cas_submit_reservations=0 AND ledger_op_id IS NULL AND after_balance_minor IS NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='FUND_SUBMITTED' AND fund_attempt_state='SUBMITTED' AND cas_submit_reservations=1 AND ledger_op_id IS NULL AND after_balance_minor IS NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='FUND_COMMITTED' AND " + committed + ") OR "
                + "(state='FUND_INDETERMINATE' AND fund_attempt_state IN ('SUBMITTED','INDETERMINATE_EVER') AND cas_submit_reservations=1 AND ledger_op_id IS NULL AND after_balance_minor IS NULL AND confirmed_terminal_state IS NULL) OR "
                + "(state='FUND_FAILED' AND " + failed + ") OR "
                + "(state='FUND_CANCELLED' AND " + cancelled + ") OR "
                + "(state='CONFLICT_TERMINAL_RECONCILE_REQUIRED' AND confirmed_terminal_state IS NOT NULL AND conflict_detail_json IS NOT NULL AND ((" + committed + ") OR (" + failed + ") OR (" + cancelled + "))))";
        return "CREATE TABLE IF NOT EXISTS tv_verify_funding_ops(singleton_slot INTEGER NOT NULL DEFAULT 1 PRIMARY KEY CHECK(singleton_slot=1), "
                + "process_boot_id TEXT NOT NULL, fund_key TEXT NOT NULL UNIQUE, outer_run_id TEXT NOT NULL, "
                + "stage TEXT NOT NULL CHECK(stage IN ('verify-run1','verify-run2')), player_uuid TEXT NOT NULL, "
                + "reason TEXT NOT NULL CHECK(reason='tv_verify_test_fund'), currency_id TEXT NOT NULL CHECK(currency_id='fugu_coin'), "
                + "currency_scale INTEGER NOT NULL CHECK(currency_scale=2), amount_minor INTEGER NOT NULL CHECK(amount_minor=5500000), "
                + "before_balance_minor INTEGER NOT NULL CHECK(before_balance_minor=0), "
                + "expected_after_balance_minor INTEGER NOT NULL CHECK(expected_after_balance_minor=5500000), "
                + "after_balance_minor INTEGER, idempotency_key TEXT NOT NULL UNIQUE, reserved_deployment_id TEXT NOT NULL, "
                + "reserved_control_epoch INTEGER NOT NULL CHECK(reserved_control_epoch>=1), submitted_deployment_id TEXT, "
                + "submitted_control_epoch INTEGER, cas_submit_reservations INTEGER NOT NULL DEFAULT 0 CHECK(cas_submit_reservations IN (0,1)), "
                + "fund_attempt_state TEXT NOT NULL CHECK(fund_attempt_state IN ('NONE','SUBMITTED','INDETERMINATE_EVER')), "
                + "state TEXT NOT NULL CHECK(state IN ('FUND_NOT_SUBMITTED','FUND_SUBMITTED','FUND_COMMITTED','FUND_INDETERMINATE','FUND_FAILED','FUND_CANCELLED','CONFLICT_TERMINAL_RECONCILE_REQUIRED')), "
                + "confirmed_terminal_state TEXT CHECK(confirmed_terminal_state IS NULL OR confirmed_terminal_state IN ('FUND_COMMITTED','FUND_FAILED','FUND_CANCELLED')), "
                + "row_version INTEGER NOT NULL DEFAULT 1, ledger_op_id TEXT, conflict_detail_json TEXT, "
                + "created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, " + f1 + ", " + f2 + ")";
    }

    static List<String> indexSqls(boolean verify) {
        List<String> idx = new ArrayList<>(List.of(
                "CREATE INDEX IF NOT EXISTS idx_tv_installations_owner ON tv_installations(owner_uuid)",
                "CREATE INDEX IF NOT EXISTS idx_tv_installations_world ON tv_installations(world_uuid)",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_orders_ledger_op ON tv_orders(ledger_op_id) WHERE ledger_op_id IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_orders_delivery_op ON tv_orders(delivery_op_id) WHERE delivery_op_id IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_orders_entitlement ON tv_orders(entitlement_id) WHERE entitlement_id IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_orders_refund_op ON tv_orders(refund_op_id) WHERE refund_op_id IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_place_token ON tv_furniture_ops(placement_token) WHERE op_type='PLACE' AND (confirmed_terminal_state IS NULL OR confirmed_terminal_state<>'ROLLED_BACK')",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_active_tv ON tv_furniture_ops(tv_id) WHERE state NOT IN ('COMPLETED','ROLLED_BACK','CONFLICT_TERMINAL_RECONCILE_REQUIRED')",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_issued_token ON tv_furniture_ops(issued_token) WHERE issued_token IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_actor_consume_seq ON tv_furniture_ops(actor_uuid, consume_seq) WHERE consume_seq IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_owner_inflight_or_isolated ON tv_furniture_ops(owner_uuid) WHERE state NOT IN ('COMPLETED','ROLLED_BACK','CONFLICT_TERMINAL_RECONCILE_REQUIRED')",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_actor_live_inflight ON tv_furniture_ops(actor_uuid) WHERE actor_uuid IS NOT NULL AND state IN ('RESERVED','CONSUME_INTENT','CONSUME_CONFIRMED','ACTIVATED','INTENT_RECORDED','WORLD_UPDATED','DELIVERY_SUBMITTED')",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_delivery_op ON tv_furniture_ops(delivery_op_id) WHERE delivery_op_id IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_entitlement ON tv_furniture_ops(entitlement_id) WHERE entitlement_id IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_ops_pickup_source_place ON tv_furniture_ops(source_place_op_id) WHERE source_place_op_id IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_spatial_occupied ON tv_spatial_locks(world_uuid, x, y, z) WHERE lock_kind='OCCUPIED'"
        ));
        if (verify) {
            idx.add("CREATE UNIQUE INDEX IF NOT EXISTS uq_tv_funding_ledger_op ON tv_verify_funding_ops(ledger_op_id) WHERE ledger_op_id IS NOT NULL");
        }
        return idx;
    }

    // ---------------- triggers (generated over full column lists) ----------------

    private static String anyChanged(List<String> cols) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cols.size(); i++) {
            if (i > 0) {
                sb.append(" OR ");
            }
            sb.append("NEW.").append(cols.get(i)).append(" IS NOT OLD.").append(cols.get(i));
        }
        return sb.toString();
    }

    private static String attemptRank(String prefix, String col) {
        return "(CASE " + prefix + "." + col + " WHEN 'NONE' THEN 0 WHEN 'SUBMITTED' THEN 1 WHEN 'INDETERMINATE_EVER' THEN 2 ELSE 3 END)";
    }

    private static List<String> triggersFor(String table, String prefix,
            List<String> immutable, List<String> writeOnce, List<String> monotoneNumeric,
            List<String> attemptCols, List<String> isolationStates, boolean isolationOnlySame) {
        List<String> out = new ArrayList<>();
        out.add("CREATE TRIGGER IF NOT EXISTS trg_" + prefix + "_immutable BEFORE UPDATE ON " + table
                + " WHEN " + anyChanged(immutable)
                + " BEGIN SELECT RAISE(ABORT,'" + prefix + " immutable column changed'); END");
        StringBuilder wo = new StringBuilder();
        for (int i = 0; i < writeOnce.size(); i++) {
            String c = writeOnce.get(i);
            if (i > 0) {
                wo.append(" OR ");
            }
            wo.append("(NEW.").append(c).append(" IS NOT OLD.").append(c)
              .append(" AND NOT (OLD.").append(c).append(" IS NULL AND NEW.").append(c).append(" IS NOT NULL))");
        }
        out.add("CREATE TRIGGER IF NOT EXISTS trg_" + prefix + "_writeonce BEFORE UPDATE ON " + table
                + " WHEN " + wo + " BEGIN SELECT RAISE(ABORT,'" + prefix + " write-once column changed'); END");
        StringBuilder mono = new StringBuilder();
        for (String c : monotoneNumeric) {
            if (mono.length() > 0) {
                mono.append(" OR ");
            }
            mono.append("NEW.").append(c).append(" < OLD.").append(c);
        }
        for (String c : attemptCols) {
            if (mono.length() > 0) {
                mono.append(" OR ");
            }
            mono.append(attemptRank("NEW", c)).append(" < ").append(attemptRank("OLD", c));
        }
        out.add("CREATE TRIGGER IF NOT EXISTS trg_" + prefix + "_monotone BEFORE UPDATE ON " + table
                + " WHEN " + mono + " BEGIN SELECT RAISE(ABORT,'" + prefix + " monotone regression'); END");
        if (isolationOnlySame) {
            out.add("CREATE TRIGGER IF NOT EXISTS trg_" + prefix + "_isolation BEFORE UPDATE ON " + table
                    + " WHEN OLD.state='FUND_INDETERMINATE' AND NEW.state IS NOT OLD.state"
                    + " BEGIN SELECT RAISE(ABORT,'" + prefix + " isolation resurrection'); END");
        } else {
            StringBuilder states = new StringBuilder();
            for (int i = 0; i < isolationStates.size(); i++) {
                if (i > 0) {
                    states.append(",");
                }
                states.append("'").append(isolationStates.get(i)).append("'");
            }
            out.add("CREATE TRIGGER IF NOT EXISTS trg_" + prefix + "_isolation BEFORE UPDATE ON " + table
                    + " WHEN OLD.state IN (" + states + ") AND NEW.state NOT IN (OLD.state,'CONFLICT_ISOLATED')"
                    + " BEGIN SELECT RAISE(ABORT,'" + prefix + " isolation resurrection'); END");
        }
        return out;
    }

    private static String terminalFreezeTrigger(String table, String prefix, List<String> allCols) {
        List<String> frozen = new ArrayList<>();
        for (String c : allCols) {
            if (!c.equals("state") && !c.equals("conflict_detail_json")
                    && !c.equals("row_version") && !c.equals("updated_at_ms")) {
                frozen.add(c);
            }
        }
        return "CREATE TRIGGER IF NOT EXISTS trg_" + prefix + "_terminal_freeze BEFORE UPDATE ON " + table
                + " WHEN OLD.confirmed_terminal_state IS NOT NULL AND (NEW.state NOT IN (OLD.state,'CONFLICT_TERMINAL_RECONCILE_REQUIRED') OR "
                + anyChanged(frozen) + ")"
                + " BEGIN SELECT RAISE(ABORT,'" + prefix + " terminal state frozen'); END";
    }

    static List<String> triggerSqls(boolean verifyCompiled) {
        List<String> out = new ArrayList<>();
        out.addAll(triggersFor("tv_orders", "tv_orders",
                List.of("stable_order_id", "process_boot_id", "buyer_uuid", "recipient_uuid", "quote_request_id",
                        "submit_request_id", "provider_id", "trader_id", "sku_id", "quantity", "currency_id",
                        "currency_scale", "unit_price_minor", "delivery_currency_id", "delivery_amount_minor",
                        "catalog_generation", "terms_fingerprint", "quote_id", "quote_expires_at_ms", "charge_idem_key",
                        "delivery_idem_key", "refund_idem_key", "reserved_deployment_id", "reserved_control_epoch",
                        "charge_reason", "refund_reason", "delivery_payload_json", "issued_token", "delivery_type",
                        "origin_channel", "delivery_mode", "created_at_ms"),
                List.of("charge_submitted_deployment_id", "charge_submitted_control_epoch",
                        "delivery_submitted_deployment_id", "delivery_submitted_control_epoch", "ledger_op_id",
                        "delivery_op_id", "entitlement_id", "refund_op_id", "confirmed_terminal_state"),
                List.of("row_version", "attempt_epoch", "cas_charge_reservations", "cas_delivery_reservations"),
                List.of("charge_attempt_state", "delivery_attempt_state", "refund_attempt_state"),
                List.of("CHARGE_INDETERMINATE_ISOLATED", "MAIL_NOT_SENT_ISOLATED", "MAIL_PENDING_ISOLATED", "CONFLICT_ISOLATED"),
                false));
        out.add(terminalFreezeTrigger("tv_orders", "tv_orders", ORDER_COLUMNS));

        out.addAll(triggersFor("tv_furniture_ops", "tv_furniture_ops",
                List.of("op_id", "tv_id", "op_type", "origin_channel", "process_boot_id", "fence_seq", "actor_type",
                        "actor_id", "actor_uuid", "owner_uuid", "placement_token", "source_place_op_id",
                        "source_placement_token", "issued_token", "item_fingerprint", "protection_auth_digest",
                        "reserved_deployment_id", "reserved_control_epoch", "size_type", "mount_type", "world",
                        "world_uuid", "installation_generation", "x", "y", "z", "facing", "before_state",
                        "return_recipient_uuid", "return_item_b64", "return_payload_json", "return_currency_id",
                        "return_amount_minor", "delivery_type", "delivery_idem_key", "created_at_ms"),
                List.of("consume_slot", "before_marker_state", "before_marker_value", "consume_seq", "save_nonce",
                        "consume_evidence_json", "submitted_deployment_id", "submitted_control_epoch", "delivery_op_id",
                        "entitlement_id", "confirmed_terminal_state"),
                List.of("row_version", "cas_delivery_reservations"),
                List.of("delivery_attempt_state"),
                List.of("CONSUME_UNCONFIRMED", "DELIVERY_NOT_SENT_ISOLATED", "DELIVERY_PENDING_ISOLATED", "CONFLICT_ISOLATED"),
                false));
        out.add(terminalFreezeTrigger("tv_furniture_ops", "tv_furniture_ops", FURNITURE_COLUMNS));

        if (!verifyCompiled) {
            return out;
        }
        out.addAll(triggersFor("tv_verify_funding_ops", "tv_verify_funding_ops",
                List.of("singleton_slot", "process_boot_id", "fund_key", "outer_run_id", "stage", "player_uuid",
                        "reason", "currency_id", "currency_scale", "amount_minor", "before_balance_minor",
                        "expected_after_balance_minor", "idempotency_key", "reserved_deployment_id",
                        "reserved_control_epoch", "created_at_ms"),
                List.of("submitted_deployment_id", "submitted_control_epoch", "ledger_op_id", "after_balance_minor",
                        "confirmed_terminal_state"),
                List.of("cas_submit_reservations", "row_version"),
                List.of("fund_attempt_state"),
                List.of("FUND_INDETERMINATE"),
                true));
        out.add(terminalFreezeTrigger("tv_verify_funding_ops", "tv_verify_funding_ops", FUNDING_COLUMNS));
        return out;
    }

    // ---------------- runtime API ----------------

    public synchronized int execute(String sql, Object... params) throws SQLException {
        if (readOnly) {
            throw new SQLException("read-only database");
        }
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            return ps.executeUpdate();
        }
    }

    public synchronized List<Map<String, Object>> query(String sql, Object... params) throws SQLException {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                int n = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= n; i++) {
                        row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
                    }
                    rows.add(row);
                }
            }
        }
        return rows;
    }

    public synchronized long queryLong(String sql, Object... params) throws SQLException {
        List<Map<String, Object>> rows = query(sql, params);
        if (rows.isEmpty()) {
            return 0L;
        }
        Object v = rows.get(0).values().stream().findFirst().orElse(null);
        return v instanceof Number num ? num.longValue() : 0L;
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            Object p = params[i];
            if (p == null) {
                ps.setObject(i + 1, null);
            } else if (p instanceof Long l) {
                ps.setLong(i + 1, l);
            } else if (p instanceof Integer n) {
                ps.setInt(i + 1, n);
            } else {
                ps.setString(i + 1, String.valueOf(p));
            }
        }
    }

    public synchronized List<String> columnNames(String table) throws SQLException {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : query("PRAGMA table_info(" + table + ")")) {
            out.add(String.valueOf(r.get("name")));
        }
        return out;
    }

    public synchronized List<String> tableNames() throws SQLException {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> r : query(
                "SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
            out.add(String.valueOf(r.get("name")));
        }
        return out;
    }

    public synchronized Map<String, Integer> countsByState(String table) throws SQLException {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map<String, Object> r : query("SELECT state, process_boot_id FROM " + table)) {
            out.merge(String.valueOf(r.get("state")), 1, Integer::sum);
        }
        return out;
    }

    /** Counts per target table split into U_old / I_classified / T_clean for the given boot id. */
    public synchronized List<RecoveryClassifier.TableCounts> classifyCounts(String currentBootId) throws SQLException {
        List<RecoveryClassifier.TableCounts> out = new ArrayList<>();
        for (String table : RecoveryClassifier.targetTables(verifyCompiled)) {
            int u = 0;
            int i = 0;
            int t = 0;
            for (Map<String, Object> r : query("SELECT state, process_boot_id FROM " + table)) {
                RecoveryClassifier.Classification classification = RecoveryClassifier.classify(table,
                        String.valueOf(r.get("state")), String.valueOf(r.get("process_boot_id")), currentBootId);
                switch (classification) {
                    case U_OLD -> u++;
                    case I_CLASSIFIED -> i++;
                    case T_CLEAN -> t++;
                    case LIVE_IN_FLIGHT -> { /* current-boot in-flight rows are not part of the three sets */ }
                    case UNKNOWN -> throw new SQLException(
                            "unclassifiable row state table=" + table + " state=" + r.get("state"));
                }
            }
            out.add(new RecoveryClassifier.TableCounts(table, u, i, t));
        }
        return out;
    }

    public synchronized boolean hasIsolatedFence(String personUuid, String currentBootId) throws SQLException {
        List<Map<String, Object>> rows = query(
                "SELECT state, process_boot_id FROM tv_furniture_ops WHERE owner_uuid=? OR actor_uuid=?",
                personUuid, personUuid);
        for (Map<String, Object> r : rows) {
            RecoveryClassifier.Classification c = RecoveryClassifier.classify(
                    RecoveryClassifier.TABLE_FURNITURE, String.valueOf(r.get("state")),
                    String.valueOf(r.get("process_boot_id")), currentBootId);
            if (c == RecoveryClassifier.Classification.I_CLASSIFIED || c == RecoveryClassifier.Classification.U_OLD) {
                return true;
            }
        }
        return false;
    }

    public synchronized boolean hasLiveInFlightFence(String personUuid, String currentBootId, String excludeOpId)
            throws SQLException {
        String sql = "SELECT op_id FROM tv_furniture_ops WHERE (owner_uuid=? OR actor_uuid=?) "
                + "AND process_boot_id=? AND state IN ('RESERVED','CONSUME_INTENT','CONSUME_CONFIRMED','ACTIVATED',"
                + "'INTENT_RECORDED','WORLD_UPDATED','DELIVERY_SUBMITTED')";
        if (excludeOpId != null) {
            sql += " AND op_id<>?";
            return !query(sql, personUuid, personUuid, currentBootId, excludeOpId).isEmpty();
        }
        return !query(sql, personUuid, personUuid, currentBootId).isEmpty();
    }

    public synchronized long nextFenceSeq() throws SQLException {
        execute("UPDATE tv_meta SET int_value=int_value+1 WHERE key='next_fence_seq'");
        return queryLong("SELECT int_value FROM tv_meta WHERE key='next_fence_seq'");
    }

    public synchronized CheckpointResult walCheckpointTruncate() throws SQLException {
        if (readOnly) {
            return new CheckpointResult(0L, 0L, 0L, true);
        }
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
            if (rs.next()) {
                return new CheckpointResult(rs.getLong(1), rs.getLong(2), rs.getLong(3), false);
            }
            return new CheckpointResult(0L, 0L, 0L, false);
        }
    }

    public synchronized void vacuumInto(Path target) throws SQLException, IOException {
        if (readOnly) {
            throw new SQLException("read-only database");
        }
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        String literal = target.toAbsolutePath().toString().replace("'", "''");
        try (Statement st = conn.createStatement()) {
            st.execute("VACUUM INTO '" + literal + "'");
        }
    }

    /** Rotating backup keeping the newest 10 generations (checked before each vacuum in plugin startup). */
    public synchronized Path rotateBackup(Path backupsDir) throws SQLException, IOException {
        Files.createDirectories(backupsDir);
        Path target = backupsDir.resolve("tv-backup-" + System.currentTimeMillis() + ".db");
        vacuumInto(target);
        try (Stream<Path> stream = Files.list(backupsDir)) {
            List<Path> generations = stream.filter(p -> p.getFileName().toString().startsWith("tv-backup-"))
                    .sorted((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString())).toList();
            for (int idx = 10; idx < generations.size(); idx++) {
                Files.deleteIfExists(generations.get(idx));
            }
        }
        return target;
    }

    public static String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    /** Finality inquiry for one playback op (design support for the playback lane). */
    public synchronized boolean hasPlaybackOpRecord(String opId) throws SQLException {
        if (opId == null) {
            return false;
        }
        return queryLong("SELECT COUNT(*) FROM tv_playback_op_log WHERE op_id=?", opId) > 0L;
    }

    /** Records one finalized playback op; the primary key makes re-recording a no-op. */
    public synchronized void recordPlaybackOp(String opId, String tvId, long recordedAtMs) throws SQLException {
        execute("INSERT OR IGNORE INTO tv_playback_op_log(op_id, tv_id, recorded_at_ms) VALUES(?,?,?)",
                opId, tvId, recordedAtMs);
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public boolean verifyCompiled() {
        return verifyCompiled;
    }

    public Path file() {
        return file;
    }

    @Override
    public synchronized void close() throws SQLException {
        conn.close();
    }
}
