package dev.fugu.core.reward;

import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** SQLite ledger for login-reward eligibility and claims (D-032 / D-050). */
public final class LoginRewardClaimCore {
    private final SingleWriterSqliteEngine engine;

    public LoginRewardClaimCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    /** Marks a period opened (join during period). Idempotent. */
    public boolean openPeriod(String playerId, String periodId, Instant openedAt) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(openedAt, "openedAt");
        return engine.submitAndJoin(() -> openPeriodLocked(playerId, periodId, openedAt.toString()));
    }

    public boolean isClaimed(String playerId, String periodId) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(periodId, "periodId");
        return engine.submitAndJoin(() -> isClaimedLocked(playerId, periodId));
    }

    public Set<String> claimedPeriodIds(String playerId, List<String> periodIds) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(periodIds, "periodIds");
        if (periodIds.isEmpty()) {
            return Set.of();
        }
        return engine.submitAndJoin(() -> claimedPeriodIdsLocked(playerId, periodIds));
    }

    public Set<String> eligiblePeriodIds(String playerId, List<String> periodIds) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(periodIds, "periodIds");
        if (periodIds.isEmpty()) {
            return Set.of();
        }
        return engine.submitAndJoin(() -> eligiblePeriodIdsLocked(playerId, periodIds));
    }

    public List<LocalDate> claimedDatesNewestFirst(String playerId, int limit) {
        Objects.requireNonNull(playerId, "playerId");
        if (limit < 1) {
            return List.of();
        }
        return engine.submitAndJoin(() -> claimedDatesNewestFirstLocked(playerId, limit));
    }

    public long cumulativeClaimCount(String playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return engine.submitAndJoin(() -> cumulativeClaimCountLocked(playerId));
    }

    /**
     * Records a successful claim. Returns false if the period was already claimed (unique PK).
     */
    public boolean recordClaim(ClaimRow row) {
        Objects.requireNonNull(row, "row");
        return engine.submitAndJoin(() -> recordClaimLocked(row));
    }

    public Optional<ClaimRow> findClaim(String playerId, String periodId) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(periodId, "periodId");
        return engine.submitAndJoin(() -> findClaimLocked(playerId, periodId));
    }

    public boolean hasMilestone(String playerId, int milestoneDays) {
        Objects.requireNonNull(playerId, "playerId");
        return engine.submitAndJoin(() -> hasMilestoneLocked(playerId, milestoneDays));
    }

    /** Records milestone grant. Returns false if already recorded. */
    public boolean recordMilestone(String playerId, int milestoneDays, String periodId, String idempotencyKey, Instant at) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(periodId, "periodId");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(at, "at");
        return engine.submitAndJoin(
                () -> recordMilestoneLocked(playerId, milestoneDays, periodId, idempotencyKey, at.toString()));
    }

    private boolean hasMilestoneLocked(String playerId, int milestoneDays) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT 1 FROM login_reward_milestones WHERE player_id = ? AND milestone_days = ?")) {
            ps.setString(1, playerId);
            ps.setInt(2, milestoneDays);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean recordMilestoneLocked(
            String playerId, int milestoneDays, String periodId, String idempotencyKey, String atUtc)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT OR IGNORE INTO login_reward_milestones(
                          player_id, milestone_days, period_id, idempotency_key, claimed_at_utc)
                        VALUES (?, ?, ?, ?, ?)
                        """)) {
            ps.setString(1, playerId);
            ps.setInt(2, milestoneDays);
            ps.setString(3, periodId);
            ps.setString(4, idempotencyKey);
            ps.setString(5, atUtc);
            return ps.executeUpdate() == 1;
        }
    }

    private boolean openPeriodLocked(String playerId, String periodId, String openedAtUtc)
            throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT OR IGNORE INTO login_reward_eligible(player_id, period_id, opened_at_utc)
                        VALUES (?, ?, ?)
                        """)) {
            ps.setString(1, playerId);
            ps.setString(2, periodId);
            ps.setString(3, openedAtUtc);
            return ps.executeUpdate() == 1;
        }
    }

    private boolean isClaimedLocked(String playerId, String periodId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT 1 FROM login_reward_claims WHERE player_id = ? AND period_id = ?")) {
            ps.setString(1, playerId);
            ps.setString(2, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private Set<String> claimedPeriodIdsLocked(String playerId, List<String> periodIds)
            throws Exception {
        return selectPeriodIdsLocked(
                "SELECT period_id FROM login_reward_claims WHERE player_id = ? AND period_id IN (",
                playerId,
                periodIds);
    }

    private Set<String> eligiblePeriodIdsLocked(String playerId, List<String> periodIds)
            throws Exception {
        return selectPeriodIdsLocked(
                "SELECT period_id FROM login_reward_eligible WHERE player_id = ? AND period_id IN (",
                playerId,
                periodIds);
    }

    private Set<String> selectPeriodIdsLocked(String sqlPrefix, String playerId, List<String> periodIds)
            throws Exception {
        Connection c = engine.connection();
        Set<String> out = new HashSet<>();
        StringBuilder sql = new StringBuilder(sqlPrefix);
        for (int i = 0; i < periodIds.size(); i++) {
            if (i > 0) {
                sql.append(',');
            }
            sql.append('?');
        }
        sql.append(')');
        try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
            ps.setString(1, playerId);
            for (int i = 0; i < periodIds.size(); i++) {
                ps.setString(i + 2, periodIds.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(rs.getString(1));
                }
            }
        }
        return Set.copyOf(out);
    }

    private List<LocalDate> claimedDatesNewestFirstLocked(String playerId, int limit) throws Exception {
        Connection c = engine.connection();
        List<LocalDate> out = new ArrayList<>();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT period_id FROM login_reward_claims
                        WHERE player_id = ?
                        ORDER BY period_id DESC
                        LIMIT ?
                        """)) {
            ps.setString(1, playerId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(LocalDate.parse(rs.getString(1)));
                }
            }
        }
        return List.copyOf(out);
    }

    private long cumulativeClaimCountLocked(String playerId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT COUNT(*) FROM login_reward_claims WHERE player_id = ?")) {
            ps.setString(1, playerId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private boolean recordClaimLocked(ClaimRow row) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT OR IGNORE INTO login_reward_claims(
                          player_id, period_id, idempotency_key, amount_minor,
                          definition_id, definition_version, claimed_at_utc)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """)) {
            ps.setString(1, row.playerId());
            ps.setString(2, row.periodId());
            ps.setString(3, row.idempotencyKey());
            ps.setLong(4, row.amountMinor());
            ps.setString(5, row.definitionId());
            ps.setInt(6, row.definitionVersion());
            ps.setString(7, row.claimedAtUtc());
            return ps.executeUpdate() == 1;
        }
    }

    private Optional<ClaimRow> findClaimLocked(String playerId, String periodId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT player_id, period_id, idempotency_key, amount_minor,
                               definition_id, definition_version, claimed_at_utc
                        FROM login_reward_claims
                        WHERE player_id = ? AND period_id = ?
                        """)) {
            ps.setString(1, playerId);
            ps.setString(2, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(
                        new ClaimRow(
                                rs.getString(1),
                                rs.getString(2),
                                rs.getString(3),
                                rs.getLong(4),
                                rs.getString(5),
                                rs.getInt(6),
                                rs.getString(7)));
            }
        }
    }

    public record ClaimRow(
            String playerId,
            String periodId,
            String idempotencyKey,
            long amountMinor,
            String definitionId,
            int definitionVersion,
            String claimedAtUtc) {
        public static ClaimRow of(
                String playerId,
                String periodId,
                String idempotencyKey,
                long amountMinor,
                String definitionId,
                int definitionVersion,
                Instant claimedAt) {
            return new ClaimRow(
                    playerId,
                    periodId,
                    idempotencyKey,
                    amountMinor,
                    definitionId,
                    definitionVersion,
                    claimedAt.toString());
        }
    }
}
