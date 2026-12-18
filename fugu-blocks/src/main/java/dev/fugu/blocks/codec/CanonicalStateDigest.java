package dev.fugu.blocks.codec;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Canonical digests over the frozen 22-table positive projection plus the
 * 24-column {@code integrity_checkpoints} stored record (design 2.2.0):
 *
 * <ul>
 *   <li>{@link #CANONICAL_TABLES}: the 22 positive tables in ascending name order.
 *       {@code integrity_checkpoints} and {@code block_order_events} are excluded
 *       from the state digest input by design (chain/audit tables are verified
 *       separately, never folded into {@code canonical_state_digest}).</li>
 *   <li>Columns per table are the DDL declaration order (read back via
 *       {@code PRAGMA table_info}); rows are ordered by the table PRIMARY KEY,
 *       each key column {@code COLLATE BINARY ASC}.</li>
 *   <li>The anchor chain input is the fixed 23 columns (everything except the
 *       computed {@code event_chain_digest}); the stored/external record is all
 *       24 columns in DDL declaration order. Cross-checks (design Step 2c) always
 *       compare the full stored 24 columns.</li>
 * </ul>
 *
 * <p>Callers own snapshot discipline: writes compute the digest inside the single
 * writer transaction just before the checkpoint INSERT; startup verification
 * computes it inside a read-only deferred snapshot transaction (design 2.2.0).
 */
public final class CanonicalStateDigest {
    private CanonicalStateDigest() {}

    /** The 22 positive-projection tables, ascending by name (design 2.2.0 list ①-㉒). */
    public static final List<String> CANONICAL_TABLES = List.of(
            "active_redstone_pulses",
            "asset_attempts",
            "block_defs",
            "block_drafts",
            "block_orders",
            "block_quotes",
            "block_scripts",
            "break_script_audit",
            "cell_reservations",
            "chunk_sync_meta",
            "draft_assets",
            "drop_ledger",
            "generation_requests",
            "intent_cells",
            "operation_fences",
            "placed_block_intents",
            "placed_blocks",
            "player_asset_gen_reservations",
            "player_asset_generations",
            "schema_meta",
            "world_asset_uses",
            "world_texture_assets");

    static {
        List<String> sorted = CANONICAL_TABLES.stream().sorted().toList();
        if (!sorted.equals(CANONICAL_TABLES) || CANONICAL_TABLES.size() != 22) {
            throw new ExceptionInInitializerError("CANONICAL_TABLES must be 22 names in ascending order");
        }
    }

    // ------------------------------------------------------------- projection

    /** Reads the full 22-table projection from {@code connection} in canonical order. */
    public static List<CanonicalSqliteCodec.TableData> readCanonicalProjection(Connection connection)
            throws SQLException {
        Objects.requireNonNull(connection, "connection");
        List<CanonicalSqliteCodec.TableData> tables = new ArrayList<>(CANONICAL_TABLES.size());
        for (String table : CANONICAL_TABLES) {
            tables.add(readTable(connection, table));
        }
        return tables;
    }

    private record ColumnInfo(String name, int pkOrdinal) {}

    private static List<ColumnInfo> tableColumns(Connection connection, String table) throws SQLException {
        List<ColumnInfo> columns = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(" + quoteIdent(table) + ")")) {
            while (rs.next()) {
                // cid, name, type, notnull, dflt_value, pk (1-based PK position, 0 = not in PK)
                columns.add(new ColumnInfo(rs.getString(2), rs.getInt(6)));
            }
        }
        // PRAGMA table_info already returns rows in cid (declaration) order.
        return columns;
    }

    private static CanonicalSqliteCodec.TableData readTable(Connection connection, String table)
            throws SQLException {
        List<ColumnInfo> columns = tableColumns(connection, table);
        if (columns.isEmpty()) {
            throw new SQLException("canonical table missing: " + table);
        }
        List<ColumnInfo> pkColumns = columns.stream()
                .filter(c -> c.pkOrdinal() > 0)
                .sorted(Comparator.comparingInt(ColumnInfo::pkOrdinal))
                .toList();
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(quoteIdent(columns.get(i).name()));
        }
        sql.append(" FROM ").append(quoteIdent(table));
        if (!pkColumns.isEmpty()) {
            sql.append(" ORDER BY ");
            for (int i = 0; i < pkColumns.size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                sql.append(quoteIdent(pkColumns.get(i).name())).append(" COLLATE BINARY ASC");
            }
        }
        List<Object[]> rows = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(sql.toString())) {
            ResultSetMetaData meta = rs.getMetaData();
            int count = meta.getColumnCount();
            while (rs.next()) {
                Object[] row = new Object[count];
                for (int i = 1; i <= count; i++) {
                    row[i - 1] = rs.getObject(i);
                }
                rows.add(row);
            }
        }
        return new CanonicalSqliteCodec.TableData(table, rows);
    }

    private static String quoteIdent(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    /** {@code canonical_state_digest} of the current 22-table projection on this connection. */
    public static String computeCanonicalStateDigest(Connection connection) throws SQLException {
        return CanonicalSqliteCodec.canonicalStateDigest(readCanonicalProjection(connection));
    }

    /** {@code canonical_state_digest} of an externally supplied projection (tests / offline verify). */
    public static String computeCanonicalStateDigest(List<CanonicalSqliteCodec.TableData> projection) {
        return CanonicalSqliteCodec.canonicalStateDigest(projection);
    }

    /** {@code GENESIS_CHAIN_DIGEST} convenience delegating to {@link CanonicalSqliteCodec}. */
    public static String genesisChainDigest(String deploymentId, String restoreSetId) {
        return CanonicalSqliteCodec.genesisChainDigest(deploymentId, restoreSetId);
    }

    // ------------------------------------------------------------ anchor rows

    /**
     * One stored {@code integrity_checkpoints} record: all 24 columns in DDL
     * declaration order. The chain input (23) drops {@code eventChainDigest};
     * mutual WAL/DB comparison always uses {@link #stored24()}.
     */
    public record AnchorCheckpoint(
            long anchorSeq,
            long walLineSeq,
            String boundaryId,
            long boundaryStepSeq,
            String boundaryPhase,
            String boundaryOutcome,
            String boundaryDomain,
            String boundaryRefId,
            String deploymentId,
            long controlEpoch,
            String restoreSetId,
            String restoreManifestSha256,
            String supersedesRestoreSetId,
            Long supersedesAnchorSeq,
            Long restoredFromLocalSeq,
            long schemaVersion,
            String canonicalStateDigest,
            String eventChainDigest,
            String prevChainDigest,
            String coreIndependentDigest,
            String worldIndependentDigest,
            String playersIndependentDigest,
            String gatewayIndependentDigest,
            long createdEpochMs) {

        /** Fixed 23-column chain input order (design 2.2.0 item 3). */
        public List<Object> chainInput23() {
            List<Object> cols = new ArrayList<>(23);
            cols.add(prevChainDigest);          // 1
            cols.add(anchorSeq);                // 2
            cols.add(walLineSeq);               // 3
            cols.add(boundaryId);               // 4
            cols.add(boundaryStepSeq);          // 5
            cols.add(boundaryPhase);            // 6
            cols.add(boundaryOutcome);          // 7
            cols.add(boundaryDomain);           // 8
            cols.add(boundaryRefId);            // 9
            cols.add(deploymentId);             // 10
            cols.add(controlEpoch);             // 11
            cols.add(restoreSetId);             // 12
            cols.add(restoreManifestSha256);    // 13
            cols.add(supersedesRestoreSetId);   // 14
            cols.add(supersedesAnchorSeq);      // 15
            cols.add(restoredFromLocalSeq);     // 16
            cols.add(schemaVersion);            // 17
            cols.add(canonicalStateDigest);     // 18
            cols.add(coreIndependentDigest);    // 19
            cols.add(worldIndependentDigest);   // 20
            cols.add(playersIndependentDigest); // 21
            cols.add(gatewayIndependentDigest); // 22
            cols.add(createdEpochMs);           // 23
            return cols;
        }

        /** All 24 stored columns in DDL declaration order (Step 2c comparison unit). */
        public List<Object> stored24() {
            List<Object> cols = new ArrayList<>(24);
            cols.add(anchorSeq);
            cols.add(walLineSeq);
            cols.add(boundaryId);
            cols.add(boundaryStepSeq);
            cols.add(boundaryPhase);
            cols.add(boundaryOutcome);
            cols.add(boundaryDomain);
            cols.add(boundaryRefId);
            cols.add(deploymentId);
            cols.add(controlEpoch);
            cols.add(restoreSetId);
            cols.add(restoreManifestSha256);
            cols.add(supersedesRestoreSetId);
            cols.add(supersedesAnchorSeq);
            cols.add(restoredFromLocalSeq);
            cols.add(schemaVersion);
            cols.add(canonicalStateDigest);
            cols.add(eventChainDigest);
            cols.add(prevChainDigest);
            cols.add(coreIndependentDigest);
            cols.add(worldIndependentDigest);
            cols.add(playersIndependentDigest);
            cols.add(gatewayIndependentDigest);
            cols.add(createdEpochMs);
            return cols;
        }

        /** Recomputed {@code event_chain_digest} from the 23-column chain input. */
        public String computeEventChainDigest() {
            return CanonicalSqliteCodec.eventChainDigest(chainInput23());
        }

        /** True when the stored {@code eventChainDigest} equals the recomputed value. */
        public boolean verifyEventChainDigest() {
            return computeEventChainDigest().equals(eventChainDigest);
        }

        /** Full 24-column stored-record equality (Step 2c), integral-type tolerant. */
        public boolean storedEquals(AnchorCheckpoint other) {
            if (other == null) {
                return false;
            }
            List<Object> mine = stored24();
            List<Object> theirs = other.stored24();
            for (int i = 0; i < mine.size(); i++) {
                if (!CanonicalSqliteCodec.valuesEqual(mine.get(i), theirs.get(i))) {
                    return false;
                }
            }
            return true;
        }

        /** Reads one stored checkpoint by {@code anchor_seq} (all 24 columns). */
        public static AnchorCheckpoint readStored(Connection connection, long anchorSeq) throws SQLException {
            String sql = "SELECT anchor_seq, wal_line_seq, boundary_id, boundary_step_seq, boundary_phase,"
                    + " boundary_outcome, boundary_domain, boundary_ref_id, deployment_id, control_epoch,"
                    + " restore_set_id, restore_manifest_sha256, supersedes_restore_set_id,"
                    + " supersedes_anchor_seq, restored_from_local_seq, schema_version,"
                    + " canonical_state_digest, event_chain_digest, prev_chain_digest,"
                    + " core_independent_digest, world_independent_digest, players_independent_digest,"
                    + " gateway_independent_digest, created_epoch_ms"
                    + " FROM integrity_checkpoints WHERE anchor_seq = ?";
            try (java.sql.PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setLong(1, anchorSeq);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("integrity_checkpoints row missing: anchor_seq=" + anchorSeq);
                    }
                    return fromResultSet(rs);
                }
            }
        }

        public static AnchorCheckpoint fromResultSet(ResultSet rs) throws SQLException {
            return new AnchorCheckpoint(
                    rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                    rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getLong(10),
                    rs.getString(11), rs.getString(12), rs.getString(13), rs.getObject(14) == null ? null : rs.getLong(14),
                    rs.getObject(15) == null ? null : rs.getLong(15), rs.getLong(16), rs.getString(17),
                    rs.getString(18), rs.getString(19), rs.getString(20), rs.getString(21),
                    rs.getString(22), rs.getString(23), rs.getLong(24));
        }
    }

    /** {@code event_chain_digest} of a 23-column chain input list. */
    public static String computeEventChainDigest(List<?> chainInput23) {
        return CanonicalSqliteCodec.eventChainDigest(chainInput23);
    }
}
