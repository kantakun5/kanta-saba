package dev.fugu.life.mastery;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import dev.fugu.life.core.LifeMasteryCatalog;
import dev.fugu.life.ledger.LedgerSqlSupport;

/**
 * B-283 Wave C mastery persistence helpers: every method runs on the caller's
 * connection inside the caller's transaction (parameterised SQL only). The
 * ledger {@code source_key} UNIQUE constraint makes job-XP crediting and the
 * weekly-trial claim idempotent; replays are no-ops, never double grants.
 */
public final class LifeMasteryRepository {

    /** One row of {@code life_mastery_progress} (zero-filled when absent). */
    public record MasteryState(int jobId, long masteryXp, int rank, int proofCount) {
    }

    /** One row of {@code life_weekly_trials}. */
    public record TrialRow(String weekKey, int jobId, String choice, String status,
                           Integer deliveredKind, int progressXp, long chosenAtMs,
                           Long completedAtMs, Long claimedAtMs) {
    }

    private LifeMasteryRepository() {
    }

    // ---------- reads ----------

    /** Existing mastery rows for the player, job-id ascending. */
    public static List<MasteryState> loadMasteryRows(Connection conn, String playerUuid)
            throws SQLException {
        List<MasteryState> out = new ArrayList<>(7);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT job_id, mastery_xp, mastery_rank, proof_count "
                        + "FROM life_mastery_progress WHERE player_uuid=? ORDER BY job_id")) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new MasteryState(rs.getInt(1), rs.getLong(2), rs.getInt(3), rs.getInt(4)));
                }
            }
        }
        return List.copyOf(out);
    }

    /** The mastery row for one job, or a zero state when absent. */
    public static MasteryState masteryRowOrZero(Connection conn, String playerUuid, int jobId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT job_id, mastery_xp, mastery_rank, proof_count "
                        + "FROM life_mastery_progress WHERE player_uuid=? AND job_id=?")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new MasteryState(jobId, 0L, 0, 0);
                }
                return new MasteryState(rs.getInt(1), rs.getLong(2), rs.getInt(3), rs.getInt(4));
            }
        }
    }

    /** Trial rows for one week, job-id ascending. */
    public static List<TrialRow> loadTrialsForWeek(Connection conn, String playerUuid, String weekKey)
            throws SQLException {
        List<TrialRow> out = new ArrayList<>(2);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT week_key, job_id, choice, status, delivered_kind, progress_xp, "
                        + "chosen_at_ms, completed_at_ms, claimed_at_ms FROM life_weekly_trials "
                        + "WHERE player_uuid=? AND week_key=? ORDER BY job_id")) {
            ps.setString(1, playerUuid);
            ps.setString(2, weekKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(mapTrial(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    /** One trial row, or {@code null} when the player has none for that week/job. */
    public static TrialRow loadTrial(Connection conn, String playerUuid, String weekKey, int jobId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT week_key, job_id, choice, status, delivered_kind, progress_xp, "
                        + "chosen_at_ms, completed_at_ms, claimed_at_ms FROM life_weekly_trials "
                        + "WHERE player_uuid=? AND week_key=? AND job_id=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, weekKey);
            ps.setInt(3, jobId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapTrial(rs) : null;
            }
        }
    }

    private static TrialRow mapTrial(ResultSet rs) throws SQLException {
        return new TrialRow(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                LedgerSqlSupport.getNullableInt(rs, 5), rs.getInt(6), rs.getLong(7),
                LedgerSqlSupport.getNullableLong(rs, 8), LedgerSqlSupport.getNullableLong(rs, 9));
    }

    /** Codex slot masks per job (index = job id 0..6, bit = slot 0..4). */
    public static int[] loadCollectionMasks(Connection conn, String playerUuid) throws SQLException {
        int[] masks = new int[7];
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT job_id, slot FROM life_mastery_collection "
                        + "WHERE player_uuid=? ORDER BY job_id, slot")) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int jobId = rs.getInt(1);
                    int slot = rs.getInt(2);
                    if (jobId >= 0 && jobId < 7 && slot >= 0 && slot < 5) {
                        masks[jobId] |= 1 << slot;
                    }
                }
            }
        }
        return masks;
    }

    public static int countTrialsForWeek(Connection conn, String playerUuid, String weekKey)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COUNT(*) FROM life_weekly_trials WHERE player_uuid=? AND week_key=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, weekKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** Sum of {@code earned_job_xp} for one job in one week (0 when no ledger rows). */
    public static long weekJobXp(Connection conn, String playerUuid, int jobId, String weekKey)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(SUM(earned_job_xp),0) FROM life_mastery_ledger "
                        + "WHERE player_uuid=? AND job_id=? AND week_key=? AND entry_kind='JOB_XP'")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            ps.setString(3, weekKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    // ---------- writes (caller transaction) ----------

    /**
     * Credits overflow job XP to mastery 1:1 (clamped at the cap) and records one
     * ledger row even past the cap. Idempotent on {@code job_xp:<canonicalParentId>};
     * {@code earnedJobXp <= 0} is a no-op. Also refreshes an ACTIVE JOB_XP weekly
     * trial for the same week/job and unlocks the M8 codex slot at rank 8+.
     * Returns the post-credit mastery state.
     */
    public static MasteryState creditJobXp(Connection conn, String playerUuid, int jobId,
                                           long earnedJobXp, String weekKey,
                                           String canonicalParentId, long acceptedAtMs)
            throws SQLException {
        if (earnedJobXp <= 0L) {
            return masteryRowOrZero(conn, playerUuid, jobId);
        }
        String sourceKey = jobXpSourceKey(canonicalParentId);
        return creditWithSourceKey(conn, playerUuid, jobId, earnedJobXp, weekKey, sourceKey,
                acceptedAtMs);
    }

    /** Verification-only grant: same credit path with a fresh {@code admin_grant:} key. */
    public static MasteryState adminGrantXp(Connection conn, String playerUuid, int jobId,
                                            long amount, String weekKey, long nowMs)
            throws SQLException {
        if (amount <= 0L) {
            return masteryRowOrZero(conn, playerUuid, jobId);
        }
        String sourceKey = "admin_grant:" + playerUuid + ":" + UUID.randomUUID();
        return creditWithSourceKey(conn, playerUuid, jobId, amount, weekKey, sourceKey, nowMs);
    }

    private static MasteryState creditWithSourceKey(Connection conn, String playerUuid, int jobId,
                                                    long earnedJobXp, String weekKey,
                                                    String sourceKey, long acceptedAtMs)
            throws SQLException {
        if (ledgerExists(conn, sourceKey)) {
            return masteryRowOrZero(conn, playerUuid, jobId);
        }
        ensureProgress(conn, playerUuid, jobId, acceptedAtMs);
        MasteryState before = masteryRowOrZero(conn, playerUuid, jobId);
        long newXp = Math.min(LifeMasteryCatalog.MAX_XP, before.masteryXp() + earnedJobXp);
        long delta = newXp - before.masteryXp();
        int rank = LifeMasteryCatalog.rankForXp(newXp);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_mastery_progress SET mastery_xp=?, mastery_rank=?, updated_at_ms=? "
                        + "WHERE player_uuid=? AND job_id=?")) {
            ps.setLong(1, newXp);
            ps.setInt(2, rank);
            ps.setLong(3, acceptedAtMs);
            ps.setString(4, playerUuid);
            ps.setInt(5, jobId);
            ps.executeUpdate();
        }
        long ledgerEarned = Math.min(earnedJobXp, 1_000_000L);
        insertLedger(conn, playerUuid, jobId, "JOB_XP", sourceKey, weekKey, ledgerEarned, delta, 0,
                acceptedAtMs,
                evidenceSha256("job_xp:v1:" + playerUuid + ":" + jobId + ":" + sourceKey + ":"
                        + earnedJobXp + ":" + delta + ":" + weekKey + ":" + acceptedAtMs));
        if (rank >= 8) {
            ensureCollectionSlot(conn, playerUuid, jobId, 3, acceptedAtMs);
        }
        refreshWeeklyJobXpTrial(conn, playerUuid, jobId, weekKey, acceptedAtMs);
        return masteryRowOrZero(conn, playerUuid, jobId);
    }

    private static void refreshWeeklyJobXpTrial(Connection conn, String playerUuid, int jobId,
                                                 String weekKey, long acceptedAtMs)
            throws SQLException {
        TrialRow trial = loadTrial(conn, playerUuid, weekKey, jobId);
        if (trial == null || !"JOB_XP".equals(trial.choice()) || !"ACTIVE".equals(trial.status())) {
            return;
        }
        long sum = weekJobXp(conn, playerUuid, jobId, weekKey);
        int progress = (int) Math.min((long) LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL, sum);
        if (progress >= LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE life_weekly_trials SET progress_xp=?, status='COMPLETED', "
                            + "completed_at_ms=? WHERE player_uuid=? AND week_key=? AND job_id=? "
                            + "AND choice='JOB_XP' AND status='ACTIVE'")) {
                ps.setInt(1, LifeMasteryCatalog.WEEKLY_TRIAL_XP_GOAL);
                ps.setLong(2, acceptedAtMs);
                ps.setString(3, playerUuid);
                ps.setString(4, weekKey);
                ps.setInt(5, jobId);
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE life_weekly_trials SET progress_xp=? WHERE player_uuid=? "
                            + "AND week_key=? AND job_id=? AND choice='JOB_XP' AND status='ACTIVE'")) {
                ps.setInt(1, progress);
                ps.setString(2, playerUuid);
                ps.setString(3, weekKey);
                ps.setInt(4, jobId);
                ps.executeUpdate();
            }
        }
    }

    /** Idempotently unlocks one codex slot for a job. */
    public static void ensureCollectionSlot(Connection conn, String playerUuid, int jobId, int slot,
                                            long unlockedAtMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_mastery_collection(player_uuid, job_id, slot, "
                        + "entry_kind, unlocked_at_ms) VALUES(?,?,?,?,?)")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            ps.setInt(3, slot);
            ps.setString(4, LifeMasteryCatalog.collectionEntryKind(slot));
            ps.setLong(5, unlockedAtMs);
            ps.executeUpdate();
        }
    }

    /**
     * Applies a weekly-trial claim in the caller's transaction: mastery +5,000
     * (clamped), proof +1, one {@code WEEKLY_TRIAL} ledger row, codex slot 4
     * (and slot 3 at rank 8+) and the trial row moves to {@code CLAIMED}.
     * Returns {@code false} without writing when the trial is missing/not
     * {@code COMPLETED} or the claim ledger row already exists.
     */
    public static boolean applyWeeklyClaim(Connection conn, String playerUuid, int jobId,
                                           String weekKey, long nowMs) throws SQLException {
        String sourceKey = "weekly_claim:" + playerUuid + ":" + weekKey + ":" + jobId;
        if (ledgerExists(conn, sourceKey)) {
            return false;
        }
        TrialRow trial = loadTrial(conn, playerUuid, weekKey, jobId);
        if (trial == null || !"COMPLETED".equals(trial.status())) {
            return false;
        }
        ensureProgress(conn, playerUuid, jobId, nowMs);
        MasteryState before = masteryRowOrZero(conn, playerUuid, jobId);
        long newXp = Math.min(LifeMasteryCatalog.MAX_XP,
                before.masteryXp() + LifeMasteryCatalog.WEEKLY_TRIAL_REWARD_XP);
        long delta = newXp - before.masteryXp();
        int rank = LifeMasteryCatalog.rankForXp(newXp);
        int proof = Math.min(LifeMasteryCatalog.MAX_PROOF_COUNT, before.proofCount() + 1);
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_mastery_progress SET mastery_xp=?, mastery_rank=?, proof_count=?, "
                        + "updated_at_ms=? WHERE player_uuid=? AND job_id=?")) {
            ps.setLong(1, newXp);
            ps.setInt(2, rank);
            ps.setInt(3, proof);
            ps.setLong(4, nowMs);
            ps.setString(5, playerUuid);
            ps.setInt(6, jobId);
            ps.executeUpdate();
        }
        insertLedger(conn, playerUuid, jobId, "WEEKLY_TRIAL", sourceKey, weekKey, 0L, delta, 1,
                nowMs,
                evidenceSha256("weekly_claim:v1:" + playerUuid + ":" + jobId + ":" + sourceKey
                        + ":" + delta + ":" + nowMs));
        ensureCollectionSlot(conn, playerUuid, jobId, 4, nowMs);
        if (rank >= 8) {
            ensureCollectionSlot(conn, playerUuid, jobId, 3, nowMs);
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE life_weekly_trials SET status='CLAIMED', claimed_at_ms=? "
                        + "WHERE player_uuid=? AND week_key=? AND job_id=? AND status='COMPLETED'")) {
            ps.setLong(1, nowMs);
            ps.setString(2, playerUuid);
            ps.setString(3, weekKey);
            ps.setInt(4, jobId);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("weekly trial claim state changed unexpectedly");
            }
        }
        return true;
    }

    /** Verification-only seed: sets mastery XP (rank-consistent), no ledger row. */
    public static MasteryState adminSetMasteryXp(Connection conn, String playerUuid, int jobId,
                                                 long xp, long nowMs) throws SQLException {
        long clamped = Math.max(0L, Math.min(xp, LifeMasteryCatalog.MAX_XP));
        int rank = LifeMasteryCatalog.rankForXp(clamped);
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_mastery_progress(player_uuid, job_id, mastery_xp, mastery_rank, "
                        + "proof_count, updated_at_ms) VALUES(?,?,?, ?,0,?) "
                        + "ON CONFLICT(player_uuid, job_id) DO UPDATE SET "
                        + "mastery_xp=excluded.mastery_xp, mastery_rank=excluded.mastery_rank, "
                        + "updated_at_ms=excluded.updated_at_ms")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            ps.setLong(3, clamped);
            ps.setInt(4, rank);
            ps.setLong(5, nowMs);
            ps.executeUpdate();
        }
        if (rank >= 8) {
            ensureCollectionSlot(conn, playerUuid, jobId, 3, nowMs);
        }
        return masteryRowOrZero(conn, playerUuid, jobId);
    }

    /** Verification-only cleanup: deletes the player's rows from all four new tables. */
    public static void adminResetPlayer(Connection conn, String playerUuid) throws SQLException {
        for (String table : List.of("life_mastery_progress", "life_mastery_ledger",
                "life_weekly_trials", "life_mastery_collection")) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM " + table + " WHERE player_uuid=?")) {
                ps.setString(1, playerUuid);
                ps.executeUpdate();
            }
        }
    }

    /** Deterministic hex64 evidence digest for a ledger row seed string. */
    public static String evidenceSha256(String seed) {
        return LedgerSqlSupport.sha256Hex(seed);
    }

    // ---------- internals ----------

    static String jobXpSourceKey(String canonicalParentId) {
        String key = "job_xp:" + canonicalParentId;
        if (key.length() <= 512) {
            return key;
        }
        return "job_xp:sha256:" + LedgerSqlSupport.sha256Hex(canonicalParentId);
    }

    private static boolean ledgerExists(Connection conn, String sourceKey) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT EXISTS(SELECT 1 FROM life_mastery_ledger WHERE source_key=?)")) {
            ps.setString(1, sourceKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) != 0;
            }
        }
    }

    private static void ensureProgress(Connection conn, String playerUuid, int jobId, long nowMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO life_mastery_progress(player_uuid, job_id, mastery_xp, "
                        + "mastery_rank, proof_count, updated_at_ms) VALUES(?,?,0,0,0,?)")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            ps.setLong(3, nowMs);
            ps.executeUpdate();
        }
    }

    private static void insertLedger(Connection conn, String playerUuid, int jobId, String entryKind,
                                     String sourceKey, String weekKey, long earnedJobXp,
                                     long masteryXpDelta, int proofDelta, long recordedAtMs,
                                     String evidenceSha256) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_mastery_ledger(player_uuid, job_id, entry_kind, source_key, "
                        + "week_key, earned_job_xp, mastery_xp_delta, proof_delta, recorded_at_ms, "
                        + "evidence_sha256) VALUES(?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, jobId);
            ps.setString(3, entryKind);
            ps.setString(4, sourceKey);
            ps.setString(5, weekKey);
            ps.setLong(6, earnedJobXp);
            ps.setLong(7, masteryXpDelta);
            ps.setInt(8, proofDelta);
            ps.setLong(9, recordedAtMs);
            ps.setString(10, evidenceSha256);
            ps.executeUpdate();
        }
    }
}
