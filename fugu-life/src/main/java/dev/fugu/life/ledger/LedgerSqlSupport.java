package dev.fugu.life.ledger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * Shared in-transaction SQL helpers for the sandbox ledger/activity/quest services:
 * unified-row loading, audit-log insertion, append-only phase-evidence insertion,
 * life-row status transitions and the N1 quest-bonus void on quarantine. Every helper runs
 * on the caller's (writer-thread) connection inside the caller's single transaction.
 */
public final class LedgerSqlSupport {

    public static final String SANDBOX_DEPLOYMENT_ID = "sandbox-deployment";
    public static final long SANDBOX_CONTROL_EPOCH = 1L;

    private LedgerSqlSupport() {
    }

    public static String sha256Hex(String input) {
        Objects.requireNonNull(input, "input");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Fresh UUID v4 attempt token (36 lowercase hex-with-hyphens, version/variant checked by DB). */
    public static String newTxAttemptToken() {
        return UUID.randomUUID().toString();
    }

    /** Loads the unified row for a switch (preferred) or payout business id; null when absent. */
    public static UnifiedRow loadUnifiedRow(Connection conn, String businessId) throws SQLException {
        UnifiedRow switchRow = loadPendingSwitch(conn, businessId);
        return switchRow != null ? switchRow : loadPayout(conn, businessId);
    }

    public static UnifiedRow loadPendingSwitch(Connection conn, String businessId) throws SQLException {
        String sql = "SELECT business_id, player_uuid, idempotency_key, quote_day_key, expires_at_ms, "
                + "expected_main_jobs_version, quoted_minor, tax_policy_version, deployment_id, control_epoch, "
                + "origin_state_version, amount_set_hash, fingerprint_sha256, status, attempt_no, attempt_count, "
                + "fence_epoch, in_flight_recorded_at_ms, dispatched_at_ms, quote_boot_epoch "
                + "FROM life_pending_switches WHERE business_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new UnifiedRow(
                        "PAID_SWITCH_SINK",
                        rs.getString(1), rs.getString(3), rs.getString(2),
                        rs.getString(4), getNullableLong(rs, 5), getNullableInt(rs, 6),
                        getNullableLong(rs, 7), 0L, 0L, 0L, 0L, 0L,
                        rs.getString(8), rs.getString(9), rs.getLong(10), rs.getLong(11),
                        rs.getString(12), rs.getString(13), rs.getString(14),
                        rs.getInt(15), rs.getInt(16), rs.getInt(17),
                        getNullableLong(rs, 18), getNullableLong(rs, 19), getNullableInt(rs, 20));
            }
        }
    }

    public static UnifiedRow loadPayout(Connection conn, String businessId) throws SQLException {
        String sql = "SELECT business_id, player_uuid, idempotency_key, day_key, tax_policy_version, "
                + "deployment_id, control_epoch, origin_state_version, gross_minor, net_minor, tax_delta_minor, "
                + "treasury_minor, burn_minor, amount_set_hash, fingerprint_sha256, status, attempt_no, "
                + "attempt_count, fence_epoch, in_flight_recorded_at_ms, dispatched_at_ms, payout_kind "
                + "FROM life_payout_outbox WHERE business_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new UnifiedRow(
                        "PAYOUT",
                        rs.getString(1), rs.getString(3), rs.getString(2),
                        rs.getString(4), null, null, null,
                        rs.getLong(9), rs.getLong(10), rs.getLong(11), rs.getLong(12), rs.getLong(13),
                        rs.getString(5), rs.getString(6), rs.getLong(7), rs.getLong(8),
                        rs.getString(14), rs.getString(15), rs.getString(16),
                        rs.getInt(17), rs.getInt(18), rs.getInt(19),
                        getNullableLong(rs, 20), getNullableLong(rs, 21), null);
            }
        }
    }

    public static FenceRecord loadFence(Connection conn, String businessId) throws SQLException {
        String sql = "SELECT business_id, entry_kind, idempotency_key, beneficiary_uuid, active_fence_epoch, "
                + "active_attempt_no, day_key, expires_at_ms, expired_observed_at_ms, tax_policy_version, "
                + "deployment_id, control_epoch, origin_state_version, expected_main_jobs_version, "
                + "amount_set_hash, fingerprint_sha256, state FROM mock_fence_registry WHERE business_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new FenceRecord(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getInt(6), rs.getString(7),
                        getNullableLong(rs, 8), getNullableLong(rs, 9),
                        rs.getString(10), rs.getString(11), rs.getLong(12), rs.getLong(13),
                        getNullableInt(rs, 14), rs.getString(15), rs.getString(16), rs.getString(17));
            }
        }
    }

    public static LedgerEntryRecord loadLedgerEntry(Connection conn, String businessId) throws SQLException {
        String sql = "SELECT business_id, entry_kind, business_confirm_id, player_operation_id, zero_net_confirm, "
                + "committed_attempt_no, committed_fence_epoch, idempotency_key, beneficiary_uuid, day_key, "
                + "tax_policy_version, deployment_id, control_epoch, origin_state_version, "
                + "expected_main_jobs_version, gross_minor, net_minor, tax_delta_minor, treasury_minor, "
                + "burn_minor, quoted_minor, amount_set_hash, fingerprint_sha256, operation_status "
                + "FROM mock_ledger_entries WHERE business_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, businessId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new LedgerEntryRecord(
                        rs.getString(1), rs.getString(2), rs.getString(3), getNullableString(rs, 4),
                        rs.getInt(5) != 0, rs.getInt(6), rs.getInt(7), rs.getString(8), rs.getString(9),
                        rs.getString(10), rs.getString(11), rs.getString(12), rs.getLong(13), rs.getLong(14),
                        getNullableInt(rs, 15), rs.getLong(16), rs.getLong(17), rs.getLong(18), rs.getLong(19),
                        rs.getLong(20), getNullableLong(rs, 21), rs.getString(22), rs.getString(23),
                        rs.getString(24));
            }
        }
    }

    public static AbsentProofRecord loadAbsentProof(Connection conn, String businessId,
                                                    int fencedEpoch) throws SQLException {
        String sql = "SELECT proof_id, issuer, business_id, entry_kind, idempotency_key, beneficiary_uuid, "
                + "terminated_attempt_no, fenced_epoch, next_fence_epoch, day_key, tax_policy_version, "
                + "deployment_id, control_epoch, origin_state_version, expected_main_jobs_version, "
                + "amount_set_hash, fingerprint_sha256, proof_state, consumed "
                + "FROM mock_absent_proofs WHERE business_id=? AND fenced_epoch=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, businessId);
            ps.setInt(2, fencedEpoch);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new AbsentProofRecord(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getInt(7), rs.getInt(8), rs.getInt(9), rs.getString(10),
                        rs.getString(11), rs.getString(12), rs.getLong(13), rs.getLong(14),
                        getNullableInt(rs, 15), rs.getString(16), rs.getString(17), rs.getString(18),
                        rs.getInt(19) != 0);
            }
        }
    }

    /** Inserts one audit row (separate evidence category per spec; never in a failed commit). */
    public static void insertAudit(Connection conn, String category, String businessOrEntityId,
                                   String playerUuidOrNull, String reasonCode, String detailJson,
                                   long recordedAtMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_audit_log(recorded_at_ms, category, business_or_entity_id, player_uuid, "
                        + "reason_code, detail_json) VALUES(?,?,?,?,?,?)")) {
            ps.setLong(1, recordedAtMs);
            ps.setString(2, category);
            ps.setString(3, businessOrEntityId);
            ps.setString(4, playerUuidOrNull);
            ps.setString(5, reasonCode);
            ps.setString(6, detailJson);
            ps.executeUpdate();
        }
    }

    /**
     * Records one append-only {@code life_tx_phase_evidence} row in the same transaction as the
     * phase write it describes (B2/B3/B4/B5). {@code prev/postStateVersion} are both null or a
     * non-decreasing pair; attempt-0 phases are only the two unsent phases.
     */
    public static void recordPhase(Connection conn, String businessId, String phase, int attemptNo,
                                   int fenceEpoch, String prevStatus, String postStatus,
                                   Long prevStateVersion, Long postStateVersion,
                                   long recordedAtDiagMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_tx_phase_evidence(business_id, tx_attempt_token, phase, attempt_no, "
                        + "fence_epoch, prev_status, post_status, prev_state_version, post_state_version, "
                        + "recorded_at_diag_ms) VALUES(?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, businessId);
            ps.setString(2, newTxAttemptToken());
            ps.setString(3, phase);
            ps.setInt(4, attemptNo);
            ps.setInt(5, fenceEpoch);
            ps.setString(6, prevStatus);
            ps.setString(7, postStatus);
            if (prevStateVersion == null) {
                ps.setNull(8, java.sql.Types.INTEGER);
            } else {
                ps.setLong(8, prevStateVersion);
            }
            if (postStateVersion == null) {
                ps.setNull(9, java.sql.Types.INTEGER);
            } else {
                ps.setLong(9, postStateVersion);
            }
            ps.setLong(10, recordedAtDiagMs);
            ps.executeUpdate();
        }
    }

    /** Transitions the life-side row (switch or payout) to a new status with its attempt counters. */
    public static void updateLifeStatus(Connection conn, UnifiedRow row, String newStatus,
                                        int attemptNo, int fenceEpoch, Long inFlightRecordedAtMs,
                                        Long dispatchedAtMs) throws SQLException {
        String table = row.isPaidSwitchSink() ? "life_pending_switches" : "life_payout_outbox";
        String sql = "UPDATE " + table + " SET status=?, attempt_no=?, attempt_count=?, fence_epoch=?, "
                + "in_flight_recorded_at_ms=?, dispatched_at_ms=? WHERE business_id=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, newStatus);
            ps.setInt(2, attemptNo);
            ps.setInt(3, attemptNo);
            ps.setInt(4, fenceEpoch);
            if (inFlightRecordedAtMs == null) {
                ps.setNull(5, java.sql.Types.INTEGER);
            } else {
                ps.setLong(5, inFlightRecordedAtMs);
            }
            if (dispatchedAtMs == null) {
                ps.setNull(6, java.sql.Types.INTEGER);
            } else {
                ps.setLong(6, dispatchedAtMs);
            }
            ps.setString(7, row.businessId());
            ps.executeUpdate();
        }
    }

    /**
     * N1 hook: when a {@code LIFE_QUEST} payout row is quarantined, its WAITING bonus reservation
     * for the same player/day is voided in the same transaction (never back to WAITING).
     * No-op for other rows or when {@code row} is not a quest payout.
     */
    public static void voidQuestBonusIfQuestPayout(Connection conn, UnifiedRow row) throws SQLException {
        if (row.isPaidSwitchSink()) {
            return;
        }
        String kind;
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT payout_kind FROM life_payout_outbox WHERE business_id=?")) {
            ps.setString(1, row.businessId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
                kind = rs.getString(1);
            }
        }
        if (!"LIFE_QUEST".equals(kind)) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_quest_bonus_reservations SET status='VOIDED' "
                        + "WHERE player_uuid=? AND day_key=? AND status='WAITING_SLOT_SETTLEMENT'")) {
            ps.setString(1, row.playerUuid());
            ps.setString(2, row.dayKey());
            ps.executeUpdate();
        }
    }

    public static Long getNullableLong(ResultSet rs, int index) throws SQLException {
        long value = rs.getLong(index);
        return rs.wasNull() ? null : value;
    }

    public static Integer getNullableInt(ResultSet rs, int index) throws SQLException {
        int value = rs.getInt(index);
        return rs.wasNull() ? null : value;
    }

    public static String getNullableString(ResultSet rs, int index) throws SQLException {
        String value = rs.getString(index);
        return rs.wasNull() ? null : value;
    }
}
