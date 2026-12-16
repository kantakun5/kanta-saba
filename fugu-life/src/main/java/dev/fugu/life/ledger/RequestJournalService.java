package dev.fugu.life.ledger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;

/**
 * S3 request journal + clock-watermark acceptance support (spec 3.2.1).
 *
 * <p>Journal primary key is composite {@code (player_uuid, request_id)}; the four
 * namespaces {@code c2s:} / {@code qgen:} / {@code act:} / {@code backfill:} are disjoint by
 * construction (C2S ids are always stored prefixed). C2S and {@code qgen:} lookups run
 * before every version/day check: a fingerprint+kind match replays the original result with
 * no state change, any mismatch is audited {@code S3_REQUEST_ID_CONFLICT} and rejected
 * without touching business state. The clock regression diagnostic audit is an independent
 * transaction that never updates the watermark or business rows.
 */
public final class RequestJournalService {

    public enum JournalMatch {
        MATCH, CONFLICT, ABSENT
    }

    public record JournalRow(
            String playerUuid,
            String requestId,
            String requestKind,
            String txAttemptToken,
            String requestFingerprintSha256,
            Long prevStateVersion,
            Long postStateVersion,
            long acceptedAtMs,
            String dayKey,
            String resultStatus,
            String resultPayloadJson) {
    }

    public record JournalResolution(JournalMatch match, JournalRow row) {
        public JournalResolution {
            Objects.requireNonNull(match, "match");
        }
    }

    private final LifeSingleWriterSqliteEngine engine;

    public RequestJournalService(LifeSingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    // ---- namespace normalization (4 disjoint namespaces) ----

    public static String c2sRequestId(String flk1RequestId) {
        Objects.requireNonNull(flk1RequestId, "flk1RequestId");
        if (flk1RequestId.isEmpty()) {
            throw new IllegalArgumentException("flk1 requestId must be non-empty");
        }
        return "c2s:" + flk1RequestId;
    }

    public static String qgenRequestId(String dayKey) {
        Objects.requireNonNull(dayKey, "dayKey");
        return "qgen:" + dayKey;
    }

    public static String activityRequestId(String sourceId, String operationId) {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(operationId, "operationId");
        return "act:" + sourceId + ":" + operationId;
    }

    /** Backfill key with branch names sorted ascending (unsigned ASCII / String.compareTo). */
    public static String backfillRequestId(String sourceId, String canonicalParentId,
                                           List<String> branchNamesCsvSorted) {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(canonicalParentId, "canonicalParentId");
        List<String> sorted = new ArrayList<>(Objects.requireNonNull(branchNamesCsvSorted, "branches"));
        sorted.sort(String::compareTo);
        return "backfill:" + sourceId + ":" + canonicalParentId + ":" + String.join(",", sorted);
    }

    // ---- in-transaction journal access ----

    public static JournalRow loadInTx(Connection conn, String playerUuid, String prefixedRequestId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT player_uuid, request_id, request_kind, tx_attempt_token, "
                        + "request_fingerprint_sha256, prev_state_version, post_state_version, "
                        + "accepted_at_ms, day_key, result_status, result_payload_json "
                        + "FROM life_request_journal WHERE player_uuid=? AND request_id=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, prefixedRequestId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new JournalRow(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        LedgerSqlSupport.getNullableLong(rs, 6), LedgerSqlSupport.getNullableLong(rs, 7),
                        rs.getLong(8), rs.getString(9), rs.getString(10), rs.getString(11));
            }
        }
    }

    public static JournalMatch classify(JournalRow existingOrNull, String expectedKind,
                                        String expectedFingerprintSha256) {
        if (existingOrNull == null) {
            return JournalMatch.ABSENT;
        }
        boolean matches = existingOrNull.requestKind().equals(expectedKind)
                && existingOrNull.requestFingerprintSha256().equals(expectedFingerprintSha256);
        return matches ? JournalMatch.MATCH : JournalMatch.CONFLICT;
    }

    /** Inserts the journal row inside the caller's transaction (same accepted_at/watermark). */
    public static void insertInTx(Connection conn, JournalRow row) throws SQLException {
        Objects.requireNonNull(row, "row");
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_request_journal(player_uuid, request_id, request_kind, "
                        + "tx_attempt_token, request_fingerprint_sha256, prev_state_version, "
                        + "post_state_version, accepted_at_ms, day_key, result_status, result_payload_json) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, row.playerUuid());
            ps.setString(2, row.requestId());
            ps.setString(3, row.requestKind());
            ps.setString(4, row.txAttemptToken());
            ps.setString(5, row.requestFingerprintSha256());
            if (row.prevStateVersion() == null) {
                ps.setNull(6, java.sql.Types.INTEGER);
            } else {
                ps.setLong(6, row.prevStateVersion());
            }
            if (row.postStateVersion() == null) {
                ps.setNull(7, java.sql.Types.INTEGER);
            } else {
                ps.setLong(7, row.postStateVersion());
            }
            ps.setLong(8, row.acceptedAtMs());
            ps.setString(9, row.dayKey());
            ps.setString(10, row.resultStatus());
            ps.setString(11, row.resultPayloadJson());
            ps.executeUpdate();
        }
    }

    /**
     * Read-only-first idempotent resolution. On conflict, records the independent
     * {@code S3_REQUEST_ID_CONFLICT} audit (business rows and journal untouched) and returns
     * {@link JournalMatch#CONFLICT}; callers must reject with {@code REQUEST_ID_CONFLICT}.
     */
    public JournalResolution resolveIdempotent(String playerUuid, String prefixedRequestId,
                                               String expectedKind, String expectedFingerprintSha256,
                                               long diagNowMs) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(prefixedRequestId, "prefixedRequestId");
        try {
            JournalRow existing = engine.read(conn -> loadInTx(conn, playerUuid, prefixedRequestId)).get();
            JournalMatch match = classify(existing, expectedKind, expectedFingerprintSha256);
            if (match == JournalMatch.CONFLICT) {
                try {
                    engine.execute(conn -> {
                        LedgerSqlSupport.insertAudit(conn, "S3_REQUEST_ID_CONFLICT", prefixedRequestId,
                                playerUuid, "REQUEST_ID_CONFLICT", "{}", diagNowMs);
                        return null;
                    });
                } catch (Exception auditFailure) {
                    // Conflict verdict is already determined; audit failure changes nothing.
                }
            }
            return new JournalResolution(match, existing);
        } catch (Exception e) {
            throw new IllegalStateException("journal lookup failed", e);
        }
    }

    /**
     * Independent diagnostic audit for a detected clock regression. Uses the diagnostic wall
     * clock for {@code recorded_at_ms} only; never updates the watermark or business state,
     * and its own failure never changes the rejection outcome.
     */
    public void recordClockRegressionDiagnostic(String entityId, String playerUuidOrNull, long diagNowMs) {
        try {
            engine.execute(conn -> {
                LedgerSqlSupport.insertAudit(conn, "CLOCK_REGRESSION_DETECTED",
                        entityId == null || entityId.isEmpty() ? "clock" : entityId,
                        playerUuidOrNull, "CLOCK_REGRESSION_DETECTED", "{}", Math.max(0L, diagNowMs));
                return null;
            });
        } catch (Exception ignored) {
            // Diagnostic-only: failure must not alter the CLOCK_REGRESSION_BLOCKED verdict.
        }
    }
}
