package dev.fugu.core.difficulty;

import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Objects;

/**
 * Persistent operating-day ledger (I-063 / D-043).
 *
 * <p>Day advances from cumulative Paper uptime only (not MC day / calendar / {@code /time set}).
 * Difficulty is {@code +8%} per day after Day 1 with <strong>no cap</strong> (D-071).
 */
public final class ServerDayCore {
    public static final long MS_PER_DAY = 24L * 60L * 60L * 1000L;
    /** Percent points added per operating day after Day 1 (D-071 bump: was 2). */
    public static final int PCT_PER_DAY = 8;

    private final SingleWriterSqliteEngine engine;

    public ServerDayCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    /** Day 1 → 0%; Day N → (N-1)*{@link #PCT_PER_DAY} (no upper bound). */
    public static int difficultyPercent(int day) {
        int d = Math.max(1, day);
        return Math.multiplyExact(d - 1, PCT_PER_DAY);
    }

    /** Multiplier as 1.0 + percent/100 (e.g. Day 6 → 1.10). */
    public static double difficultyMultiplier(int day) {
        return 1.0 + (difficultyPercent(day) / 100.0);
    }

    public static int dayFromUptime(long cumulativeUptimeMs) {
        long ms = Math.max(0L, cumulativeUptimeMs);
        long daysElapsed = ms / MS_PER_DAY;
        long day = 1L + daysElapsed;
        if (day > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) day;
    }

    public State load() {
        return engine.submitAndJoin(this::loadLocked);
    }

    public State addUptime(long deltaMs) {
        long add = Math.max(0L, deltaMs);
        return engine.submitAndJoin(
                () -> {
                    State cur = loadLocked();
                    long nextMs = Math.addExact(cur.cumulativeUptimeMs(), add);
                    int nextDay = dayFromUptime(nextMs);
                    State next = new State(nextMs, nextDay, Instant.now().toString());
                    saveLocked(next);
                    return next;
                });
    }

    /** OP smoke helper: set absolute day (clamps to ≥1) and sync uptime floor. */
    public State setDay(int day) {
        int d = Math.max(1, day);
        return engine.submitAndJoin(
                () -> {
                    long ms = Math.multiplyExact((long) d - 1L, MS_PER_DAY);
                    State next = new State(ms, d, Instant.now().toString());
                    saveLocked(next);
                    return next;
                });
    }

    private State loadLocked() throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT cumulative_uptime_ms, current_day, updated_at_utc
                        FROM server_day_state WHERE id = 1
                        """)) {
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return State.initial();
                }
                return new State(rs.getLong(1), rs.getInt(2), rs.getString(3));
            }
        }
    }

    private void saveLocked(State state) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO server_day_state(
                          id, cumulative_uptime_ms, current_day, updated_at_utc)
                        VALUES (1, ?, ?, ?)
                        ON CONFLICT(id) DO UPDATE SET
                          cumulative_uptime_ms = excluded.cumulative_uptime_ms,
                          current_day = excluded.current_day,
                          updated_at_utc = excluded.updated_at_utc
                        """)) {
            ps.setLong(1, state.cumulativeUptimeMs());
            ps.setInt(2, state.currentDay());
            ps.setString(3, state.updatedAtUtc());
            ps.executeUpdate();
        }
    }

    public record State(long cumulativeUptimeMs, int currentDay, String updatedAtUtc) {
        static State initial() {
            return new State(0L, 1, Instant.EPOCH.toString());
        }

        public int difficultyPercent() {
            return ServerDayCore.difficultyPercent(currentDay);
        }

        public double difficultyMultiplier() {
            return ServerDayCore.difficultyMultiplier(currentDay);
        }
    }
}
