package dev.fugu.core.reward;

import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Objects;

/** SQLite state for online connection bonus (D-025 / D-056). */
public final class OnlineBonusCore {
    public static final int BASE_CAP_15 = 8;
    public static final int BASE_CAP_60 = 4;
    public static final int MAX_UPGRADE_TIERS = 4;
    public static final long MS_PER_UPGRADE = 20L * 60L * 60L * 1000L; // 20h

    private final SingleWriterSqliteEngine engine;

    public OnlineBonusCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    public static int upgradeTier(long cumulativeOnlineMs) {
        int tier = (int) (cumulativeOnlineMs / MS_PER_UPGRADE);
        return Math.min(MAX_UPGRADE_TIERS, Math.max(0, tier));
    }

    public static int cap15(int tier) {
        return Math.min(16, BASE_CAP_15 + tier * 2);
    }

    public static int cap60(int tier) {
        return Math.min(8, BASE_CAP_60 + tier);
    }

    public PlayerState load(String playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return engine.submitAndJoin(() -> loadLocked(playerId));
    }

    public DayState loadDay(String playerId, String periodId) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(periodId, "periodId");
        return engine.submitAndJoin(() -> loadDayLocked(playerId, periodId));
    }

    public void save(PlayerState state) {
        Objects.requireNonNull(state, "state");
        engine.submitAndJoin(
                () -> {
                    saveLocked(state);
                    return null;
                });
    }

    public void saveDay(DayState day) {
        Objects.requireNonNull(day, "day");
        engine.submitAndJoin(
                () -> {
                    saveDayLocked(day);
                    return null;
                });
    }

    private PlayerState loadLocked(String playerId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT cumulative_online_ms, pending_15, pending_60
                        FROM online_bonus_state WHERE player_id = ?
                        """)) {
            ps.setString(1, playerId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return PlayerState.empty(playerId);
                }
                return new PlayerState(
                        playerId, rs.getLong(1), rs.getInt(2), rs.getInt(3));
            }
        }
    }

    private DayState loadDayLocked(String playerId, String periodId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT claimed_15, claimed_60 FROM online_bonus_day
                        WHERE player_id = ? AND period_id = ?
                        """)) {
            ps.setString(1, playerId);
            ps.setString(2, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return DayState.empty(playerId, periodId);
                }
                return new DayState(playerId, periodId, rs.getInt(1), rs.getInt(2));
            }
        }
    }

    private void saveLocked(PlayerState state) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO online_bonus_state(
                          player_id, cumulative_online_ms, pending_15, pending_60)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT(player_id) DO UPDATE SET
                          cumulative_online_ms = excluded.cumulative_online_ms,
                          pending_15 = excluded.pending_15,
                          pending_60 = excluded.pending_60
                        """)) {
            ps.setString(1, state.playerId());
            ps.setLong(2, state.cumulativeOnlineMs());
            ps.setInt(3, state.pending15());
            ps.setInt(4, state.pending60());
            ps.executeUpdate();
        }
    }

    private void saveDayLocked(DayState day) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO online_bonus_day(
                          player_id, period_id, claimed_15, claimed_60)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT(player_id, period_id) DO UPDATE SET
                          claimed_15 = excluded.claimed_15,
                          claimed_60 = excluded.claimed_60
                        """)) {
            ps.setString(1, day.playerId());
            ps.setString(2, day.periodId());
            ps.setInt(3, day.claimed15());
            ps.setInt(4, day.claimed60());
            ps.executeUpdate();
        }
    }

    public record PlayerState(
            String playerId, long cumulativeOnlineMs, int pending15, int pending60) {
        static PlayerState empty(String playerId) {
            return new PlayerState(playerId, 0L, 0, 0);
        }

        public int upgradeTier() {
            return OnlineBonusCore.upgradeTier(cumulativeOnlineMs);
        }

        public PlayerState withPending(int p15, int p60) {
            return new PlayerState(playerId, cumulativeOnlineMs, p15, p60);
        }

        public PlayerState addCumulative(long deltaMs) {
            return new PlayerState(
                    playerId, Math.addExact(cumulativeOnlineMs, Math.max(0L, deltaMs)), pending15, pending60);
        }
    }

    public record DayState(String playerId, String periodId, int claimed15, int claimed60) {
        static DayState empty(String playerId, String periodId) {
            return new DayState(playerId, periodId, 0, 0);
        }
    }
}
