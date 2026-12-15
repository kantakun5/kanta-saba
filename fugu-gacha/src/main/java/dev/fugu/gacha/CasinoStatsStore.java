package dev.fugu.gacha;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * SQLite WAL store ({@code casino.db}) for per-player casino stats/streaks/FEVER and the
 * server-wide zero-inflation progressive Jackpot pool.
 *
 * <p>Zero-inflation invariant: the jackpot pool is funded strictly from a slice of captured house
 * losses (default 10%), capped at {@code jackpotCapMinor}, and claims atomically deduct from the
 * pool so concurrent wins can never exceed accumulated reserves.
 */
public final class CasinoStatsStore implements AutoCloseable {
    public static final int FEVER_STREAK_THRESHOLD = 3;
    public static final long DEFAULT_JACKPOT_CAP_MINOR = 50_000_000L; // 500,000 coins at scale 2
    public static final int DEFAULT_JACKPOT_CONTRIB_BPS = 1000; // 10% of house losses

    public record PlayerStats(
            long gamesPlayed,
            long wins,
            long losses,
            long totalWageredMinor,
            long totalPayoutMinor,
            long bestPayoutMinor,
            int currentStreak,
            int bestStreak,
            long feverHits,
            long jackpotWins) {
        public static final PlayerStats EMPTY = new PlayerStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

        public long netProfitMinor() {
            return totalPayoutMinor - totalWageredMinor;
        }

        public boolean feverActive() {
            return currentStreak >= FEVER_STREAK_THRESHOLD;
        }
    }

    public record OutcomeUpdate(PlayerStats stats, long jackpotPoolMinor, boolean enteredFever) {}

    private final Connection conn;
    private final Logger logger;
    private final long jackpotCapMinor;
    private final int contribBps;

    private CasinoStatsStore(Connection conn, Logger logger, long jackpotCapMinor, int contribBps) {
        this.conn = conn;
        this.logger = logger;
        this.jackpotCapMinor = Math.max(0L, jackpotCapMinor);
        this.contribBps = Math.max(0, Math.min(5000, contribBps));
    }

    public static CasinoStatsStore open(
            File dbFile, Logger logger, long jackpotCapMinor, int contribBps) {
        try {
            File parent = dbFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            Class.forName("org.sqlite.JDBC");
            Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
            try {
                try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=FULL");
                st.execute("PRAGMA busy_timeout=5000");
                try (ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
                    if (rs.next() && !"ok".equalsIgnoreCase(rs.getString(1))) {
                        throw new SQLException("casino.db integrity_check failed: " + rs.getString(1));
                    }
                }
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS casino_player_stats (
                            player_uuid TEXT PRIMARY KEY,
                            games_played INTEGER NOT NULL DEFAULT 0,
                            wins INTEGER NOT NULL DEFAULT 0,
                            losses INTEGER NOT NULL DEFAULT 0,
                            total_wagered_minor INTEGER NOT NULL DEFAULT 0,
                            total_payout_minor INTEGER NOT NULL DEFAULT 0,
                            best_payout_minor INTEGER NOT NULL DEFAULT 0,
                            current_streak INTEGER NOT NULL DEFAULT 0,
                            best_streak INTEGER NOT NULL DEFAULT 0,
                            fever_hits INTEGER NOT NULL DEFAULT 0,
                            jackpot_wins INTEGER NOT NULL DEFAULT 0,
                            updated_ms INTEGER NOT NULL DEFAULT 0
                        )
                        """);
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS casino_meta (
                            meta_key TEXT PRIMARY KEY,
                            meta_value INTEGER NOT NULL DEFAULT 0
                        )
                        """);
                st.execute(
                        "INSERT OR IGNORE INTO casino_meta (meta_key, meta_value) VALUES ('jackpot_pool_minor', 0)");
                // B-248 leg 4b/5 idempotency tables (design contract 5.4): spin_id PK rows must
                // match the frozen ledger snapshot field-for-field on redrive.
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS round_records (
                            spin_id TEXT PRIMARY KEY,
                            player_uuid TEXT NOT NULL,
                            wager_minor INTEGER NOT NULL,
                            payout_minor INTEGER NOT NULL,
                            push INTEGER NOT NULL DEFAULT 0,
                            pool_contrib_minor INTEGER NOT NULL DEFAULT 0,
                            stats_applied INTEGER NOT NULL DEFAULT 0,
                            created_ms INTEGER NOT NULL DEFAULT 0
                        )
                        """);
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS jackpot_claims (
                            spin_id TEXT PRIMARY KEY,
                            player_uuid TEXT NOT NULL,
                            claim_minor INTEGER NOT NULL DEFAULT 0,
                            slice_bps INTEGER NOT NULL DEFAULT 0,
                            min_claim_minor INTEGER NOT NULL DEFAULT 0,
                            state TEXT NOT NULL,
                            op_id TEXT,
                            created_ms INTEGER NOT NULL DEFAULT 0,
                            updated_ms INTEGER NOT NULL DEFAULT 0
                        )
                        """);
                // Tolerate tables created by an earlier partial build without stats_applied.
                try {
                    st.execute("ALTER TABLE round_records ADD COLUMN stats_applied INTEGER NOT NULL DEFAULT 0");
                } catch (SQLException ignored) {
                    // column already present
                }
                }
                return new CasinoStatsStore(conn, logger, jackpotCapMinor, contribBps);
            } catch (Exception initEx) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // best effort
                }
                throw initEx;
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to open casino.db: " + dbFile, ex);
        }
    }

    public synchronized PlayerStats getStats(UUID playerId) {
        if (playerId == null) {
            return PlayerStats.EMPTY;
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT games_played, wins, losses, total_wagered_minor, total_payout_minor, "
                                + "best_payout_minor, current_streak, best_streak, fever_hits, jackpot_wins "
                                + "FROM casino_player_stats WHERE player_uuid = ?")) {
            ps.setString(1, playerId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return PlayerStats.EMPTY;
                }
                return new PlayerStats(
                        rs.getLong(1),
                        rs.getLong(2),
                        rs.getLong(3),
                        rs.getLong(4),
                        rs.getLong(5),
                        rs.getLong(6),
                        rs.getInt(7),
                        rs.getInt(8),
                        rs.getLong(9),
                        rs.getLong(10));
            }
        } catch (SQLException ex) {
            logWarn("getStats failed", ex);
            return PlayerStats.EMPTY;
        }
    }

    public synchronized long getJackpotPoolMinor() {
        try (PreparedStatement ps =
                conn.prepareStatement("SELECT meta_value FROM casino_meta WHERE meta_key = 'jackpot_pool_minor'");
                ResultSet rs = ps.executeQuery()) {
            return rs.next() ? Math.max(0L, rs.getLong(1)) : 0L;
        } catch (SQLException ex) {
            logWarn("getJackpotPoolMinor failed", ex);
            return 0L;
        }
    }

    /**
     * Records a completed house game round atomically. On loss (payoutMinor == 0), contributes
     * {@code contribBps} of {@code wagerMinor} into the zero-inflation jackpot pool up to cap.
     */
    public synchronized OutcomeUpdate recordRound(
            UUID playerId, long wagerMinor, long payoutMinor, boolean push) {
        if (playerId == null || wagerMinor < 0L || payoutMinor < 0L) {
            return new OutcomeUpdate(PlayerStats.EMPTY, getJackpotPoolMinor(), false);
        }
        PlayerStats prev = getStats(playerId);
        boolean win = !push && payoutMinor > wagerMinor;
        boolean loss = !push && payoutMinor < wagerMinor;
        long games = prev.gamesPlayed() + 1L;
        long wins = prev.wins() + (win ? 1L : 0L);
        long losses = prev.losses() + (loss ? 1L : 0L);
        long totalWager = safeAdd(prev.totalWageredMinor(), wagerMinor);
        long totalPayout = safeAdd(prev.totalPayoutMinor(), payoutMinor);
        long bestPayout = Math.max(prev.bestPayoutMinor(), payoutMinor);
        int nextStreak = win ? prev.currentStreak() + 1 : (push ? prev.currentStreak() : 0);
        int bestStreak = Math.max(prev.bestStreak(), nextStreak);
        boolean enteredFever = win && nextStreak >= FEVER_STREAK_THRESHOLD && prev.currentStreak() < FEVER_STREAK_THRESHOLD;
        long feverHits = prev.feverHits() + (enteredFever ? 1L : 0L);

        long netLossMinor = loss ? (wagerMinor - payoutMinor) : 0L;
        long contrib = netLossMinor > 0L ? Math.floorDiv(netLossMinor * contribBps, 10_000L) : 0L;
        long poolBefore = getJackpotPoolMinor();
        long poolAfter = contrib > 0L ? Math.min(jackpotCapMinor, safeAdd(poolBefore, contrib)) : poolBefore;

        boolean prevAuto = true;
        try {
            prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            """
                            INSERT INTO casino_player_stats (
                                player_uuid, games_played, wins, losses, total_wagered_minor,
                                total_payout_minor, best_payout_minor, current_streak, best_streak,
                                fever_hits, jackpot_wins, updated_ms
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(player_uuid) DO UPDATE SET
                                games_played = excluded.games_played,
                                wins = excluded.wins,
                                losses = excluded.losses,
                                total_wagered_minor = excluded.total_wagered_minor,
                                total_payout_minor = excluded.total_payout_minor,
                                best_payout_minor = excluded.best_payout_minor,
                                current_streak = excluded.current_streak,
                                best_streak = excluded.best_streak,
                                fever_hits = excluded.fever_hits,
                                updated_ms = excluded.updated_ms
                            """)) {
                ps.setString(1, playerId.toString());
                ps.setLong(2, games);
                ps.setLong(3, wins);
                ps.setLong(4, losses);
                ps.setLong(5, totalWager);
                ps.setLong(6, totalPayout);
                ps.setLong(7, bestPayout);
                ps.setInt(8, nextStreak);
                ps.setInt(9, bestStreak);
                ps.setLong(10, feverHits);
                ps.setLong(11, prev.jackpotWins());
                ps.setLong(12, System.currentTimeMillis());
                ps.executeUpdate();
            }
            if (poolAfter != poolBefore) {
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "UPDATE casino_meta SET meta_value = ? WHERE meta_key = 'jackpot_pool_minor'")) {
                    ps.setLong(1, poolAfter);
                    ps.executeUpdate();
                }
            }
            conn.commit();
            PlayerStats updated =
                    new PlayerStats(
                            games,
                            wins,
                            losses,
                            totalWager,
                            totalPayout,
                            bestPayout,
                            nextStreak,
                            bestStreak,
                            feverHits,
                            prev.jackpotWins());
            return new OutcomeUpdate(updated, poolAfter, enteredFever);
        } catch (SQLException ex) {
            rollbackQuiet();
            logWarn("recordRound failed", ex);
            return new OutcomeUpdate(prev, poolBefore, false);
        } finally {
            restoreAutoCommit(prevAuto);
        }
    }

    public enum RoundRecordResult {
        RECORDED,
        ALREADY_RECORDED,
        CONFLICT_FROZEN
    }

    public record JackpotClaimRecord(
            String spinId, String playerUuid, long claimMinor, int sliceBps,
            long minClaimMinor, String state, String opId) {}

    public record JackpotClaimResult(String state, long claimMinor) {
        public static final String CLAIMED = "CLAIMED";
        public static final String SKIPPED_BELOW_MIN = "SKIPPED_BELOW_MIN";
        public static final String REFUNDED = "REFUNDED";
        public static final String CONFLICT = "CONFLICT";
    }

    /** Pool contribution leg 4a freezes into the snapshot (same formula/cap as {@link #recordRound}). */
    public synchronized long expectedPoolContribMinor(long wagerMinor, long payoutMinor, boolean push) {
        if (push || payoutMinor >= wagerMinor) {
            return 0L;
        }
        long loss = wagerMinor - payoutMinor;
        long contrib = Math.floorDiv(loss * contribBps, 10_000L);
        long headroom = Math.max(0L, jackpotCapMinor - getJackpotPoolMinor());
        return Math.min(contrib, headroom);
    }

    /**
     * Leg 4b: idempotently records one frozen round snapshot. An existing {@code spin_id} row
     * only passes when every frozen field matches; any mismatch/missing data freezes (no
     * re-aggregation, no {@code stats_recorded=1} upstream).
     */
    public synchronized RoundRecordResult recordRoundBySpinId(String spinId, RoundStatsSnapshot snapshot) {
        if (spinId == null || spinId.isBlank() || snapshot == null) {
            return RoundRecordResult.CONFLICT_FROZEN;
        }
        boolean prevAuto = true;
        try {
            prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            RoundStatsSnapshot existing = readRoundRecordLocked(spinId);
            if (existing != null) {
                if (!existing.matches(snapshot)) {
                    conn.rollback();
                    return RoundRecordResult.CONFLICT_FROZEN;
                }
                if (readRoundStatsAppliedLocked(spinId)) {
                    conn.commit();
                    return RoundRecordResult.ALREADY_RECORDED;
                }
            } else {
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "INSERT INTO round_records(spin_id, player_uuid, wager_minor, payout_minor,"
                                        + " push, pool_contrib_minor, stats_applied, created_ms)"
                                        + " VALUES(?,?,?,?,?,?,0,?)")) {
                    ps.setString(1, spinId);
                    ps.setString(2, snapshot.playerUuid());
                    ps.setLong(3, snapshot.wagerMinor());
                    ps.setLong(4, snapshot.payoutMinor());
                    ps.setInt(5, snapshot.push() ? 1 : 0);
                    ps.setLong(6, snapshot.poolContribMinor());
                    ps.setLong(7, System.currentTimeMillis());
                    ps.executeUpdate();
                }
            }
            // Aggregate exactly once in the SAME transaction, using the frozen pool
            // contribution from the leg-4a snapshot (never recomputed here).
            UUID playerId = UUID.fromString(snapshot.playerUuid());
            PlayerStats prev = getStats(playerId);
            boolean win = !snapshot.push() && snapshot.payoutMinor() > snapshot.wagerMinor();
            boolean loss = !snapshot.push() && snapshot.payoutMinor() < snapshot.wagerMinor();
            long games = prev.gamesPlayed() + 1L;
            long wins = prev.wins() + (win ? 1L : 0L);
            long losses = prev.losses() + (loss ? 1L : 0L);
            long totalWager = safeAdd(prev.totalWageredMinor(), snapshot.wagerMinor());
            long totalPayout = safeAdd(prev.totalPayoutMinor(), snapshot.payoutMinor());
            long bestPayout = Math.max(prev.bestPayoutMinor(), snapshot.payoutMinor());
            int nextStreak = win ? prev.currentStreak() + 1 : (snapshot.push() ? prev.currentStreak() : 0);
            int bestStreak = Math.max(prev.bestStreak(), nextStreak);
            boolean enteredFever =
                    win && nextStreak >= FEVER_STREAK_THRESHOLD && prev.currentStreak() < FEVER_STREAK_THRESHOLD;
            long feverHits = prev.feverHits() + (enteredFever ? 1L : 0L);
            long poolBefore = getJackpotPoolMinor();
            long poolAfter =
                    Math.min(jackpotCapMinor, safeAdd(poolBefore, Math.max(0L, snapshot.poolContribMinor())));
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            """
                            INSERT INTO casino_player_stats (
                                player_uuid, games_played, wins, losses, total_wagered_minor,
                                total_payout_minor, best_payout_minor, current_streak, best_streak,
                                fever_hits, jackpot_wins, updated_ms
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT(player_uuid) DO UPDATE SET
                                games_played = excluded.games_played,
                                wins = excluded.wins,
                                losses = excluded.losses,
                                total_wagered_minor = excluded.total_wagered_minor,
                                total_payout_minor = excluded.total_payout_minor,
                                best_payout_minor = excluded.best_payout_minor,
                                current_streak = excluded.current_streak,
                                best_streak = excluded.best_streak,
                                fever_hits = excluded.fever_hits,
                                updated_ms = excluded.updated_ms
                            """)) {
                ps.setString(1, playerId.toString());
                ps.setLong(2, games);
                ps.setLong(3, wins);
                ps.setLong(4, losses);
                ps.setLong(5, totalWager);
                ps.setLong(6, totalPayout);
                ps.setLong(7, bestPayout);
                ps.setInt(8, nextStreak);
                ps.setInt(9, bestStreak);
                ps.setLong(10, feverHits);
                ps.setLong(11, prev.jackpotWins());
                ps.setLong(12, System.currentTimeMillis());
                ps.executeUpdate();
            }
            if (poolAfter != poolBefore) {
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "UPDATE casino_meta SET meta_value = ? WHERE meta_key = 'jackpot_pool_minor'")) {
                    ps.setLong(1, poolAfter);
                    ps.executeUpdate();
                }
            }
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE round_records SET stats_applied=1 WHERE spin_id=?")) {
                ps.setString(1, spinId);
                ps.executeUpdate();
            }
            conn.commit();
            RoundStatsSnapshot readback = readRoundRecordLocked(spinId);
            return readback != null && readback.matches(snapshot)
                    ? RoundRecordResult.RECORDED
                    : RoundRecordResult.CONFLICT_FROZEN;
        } catch (SQLException ex) {
            rollbackQuiet();
            logWarn("recordRoundBySpinId failed spin=" + spinId, ex);
            return RoundRecordResult.CONFLICT_FROZEN;
        } finally {
            restoreAutoCommit(prevAuto);
        }
    }

    public synchronized java.util.Optional<RoundStatsSnapshot> getRoundRecord(String spinId) {
        if (spinId == null || spinId.isBlank()) {
            return java.util.Optional.empty();
        }
        try {
            return java.util.Optional.ofNullable(readRoundRecordLocked(spinId));
        } catch (SQLException ex) {
            logWarn("getRoundRecord failed", ex);
            return java.util.Optional.empty();
        }
    }

    private RoundStatsSnapshot readRoundRecordLocked(String spinId) throws SQLException {
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT player_uuid, wager_minor, payout_minor, push, pool_contrib_minor"
                                + " FROM round_records WHERE spin_id=?")) {
            ps.setString(1, spinId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new RoundStatsSnapshot(
                        rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getInt(4) != 0, rs.getLong(5));
            }
        }
    }

    private boolean readRoundStatsAppliedLocked(String spinId) throws SQLException {
        try (PreparedStatement ps =
                conn.prepareStatement("SELECT stats_applied FROM round_records WHERE spin_id=?")) {
            ps.setString(1, spinId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) != 0;
            }
        }
    }

    /**
     * Leg 5 cross-DB claim: {@code claim < minClaim} (including 0) freezes as {@code
     * SKIPPED_BELOW_MIN} without touching the pool; otherwise the slice is deducted exactly once
     * per {@code spin_id}. A pre-existing row only passes when player/slice/min/amount all match.
     */
    public synchronized JackpotClaimResult claimJackpotBySpinId(
            String spinId, UUID playerId, int sliceBps, long minClaimMinor) {
        if (spinId == null || spinId.isBlank() || playerId == null || sliceBps <= 0) {
            return new JackpotClaimResult(JackpotClaimResult.CONFLICT, 0L);
        }
        boolean prevAuto = true;
        try {
            JackpotClaimRecord existing = readJackpotClaimLocked(spinId);
            if (existing != null) {
                boolean sameIdentity =
                        existing.playerUuid().equalsIgnoreCase(playerId.toString())
                                && existing.sliceBps() == Math.min(10_000, sliceBps)
                                && existing.minClaimMinor() == minClaimMinor;
                if (!sameIdentity) {
                    return new JackpotClaimResult(JackpotClaimResult.CONFLICT, existing.claimMinor());
                }
                return new JackpotClaimResult(existing.state(), existing.claimMinor());
            }
            prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            long pool = getJackpotPoolMinor();
            int bps = Math.min(10_000, sliceBps);
            long claim = Math.floorDiv(pool * bps, 10_000L);
            long now = System.currentTimeMillis();
            if (claim < Math.max(1L, minClaimMinor)) {
                // Below-minimum: record amount 0, pool untouched, no transfer follows.
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "INSERT INTO jackpot_claims(spin_id, player_uuid, claim_minor, slice_bps,"
                                        + " min_claim_minor, state, op_id, created_ms, updated_ms)"
                                        + " VALUES(?,?,?,?,?,?,NULL,?,?)")) {
                    ps.setString(1, spinId);
                    ps.setString(2, playerId.toString());
                    ps.setLong(3, 0L);
                    ps.setInt(4, bps);
                    ps.setLong(5, minClaimMinor);
                    ps.setString(6, JackpotClaimResult.SKIPPED_BELOW_MIN);
                    ps.setLong(7, now);
                    ps.setLong(8, now);
                    ps.executeUpdate();
                }
                conn.commit();
                return new JackpotClaimResult(JackpotClaimResult.SKIPPED_BELOW_MIN, 0L);
            }
            long remaining = Math.max(0L, pool - claim);
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE casino_meta SET meta_value = ? WHERE meta_key = 'jackpot_pool_minor'")) {
                ps.setLong(1, remaining);
                ps.executeUpdate();
            }
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            """
                            INSERT INTO casino_player_stats (
                                player_uuid, total_payout_minor, best_payout_minor, jackpot_wins, updated_ms
                            ) VALUES (?, ?, ?, 1, ?)
                            ON CONFLICT(player_uuid) DO UPDATE SET
                                total_payout_minor = total_payout_minor + excluded.total_payout_minor,
                                best_payout_minor = MAX(best_payout_minor, excluded.best_payout_minor),
                                jackpot_wins = jackpot_wins + 1,
                                updated_ms = excluded.updated_ms
                            """)) {
                ps.setString(1, playerId.toString());
                ps.setLong(2, claim);
                ps.setLong(3, claim);
                ps.setLong(4, now);
                ps.executeUpdate();
            }
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "INSERT INTO jackpot_claims(spin_id, player_uuid, claim_minor, slice_bps,"
                                    + " min_claim_minor, state, op_id, created_ms, updated_ms)"
                                    + " VALUES(?,?,?,?,?,?,NULL,?,?)")) {
                ps.setString(1, spinId);
                ps.setString(2, playerId.toString());
                ps.setLong(3, claim);
                ps.setInt(4, bps);
                ps.setLong(5, minClaimMinor);
                ps.setString(6, JackpotClaimResult.CLAIMED);
                ps.setLong(7, now);
                ps.setLong(8, now);
                ps.executeUpdate();
            }
            conn.commit();
            return new JackpotClaimResult(JackpotClaimResult.CLAIMED, claim);
        } catch (SQLException ex) {
            rollbackQuiet();
            logWarn("claimJackpotBySpinId failed spin=" + spinId, ex);
            return new JackpotClaimResult(JackpotClaimResult.CONFLICT, 0L);
        } finally {
            restoreAutoCommit(prevAuto);
        }
    }

    public synchronized java.util.Optional<JackpotClaimRecord> getJackpotClaim(String spinId) {
        if (spinId == null || spinId.isBlank()) {
            return java.util.Optional.empty();
        }
        try {
            return java.util.Optional.ofNullable(readJackpotClaimLocked(spinId));
        } catch (SQLException ex) {
            logWarn("getJackpotClaim failed", ex);
            return java.util.Optional.empty();
        }
    }

    /** Idempotent leg-5 refund: only a {@code CLAIMED} row refunds, exactly once. */
    public synchronized boolean refundJackpotClaimBySpinId(String spinId) {
        if (spinId == null || spinId.isBlank()) {
            return false;
        }
        boolean prevAuto = true;
        try {
            JackpotClaimRecord existing = readJackpotClaimLocked(spinId);
            if (existing == null || !JackpotClaimResult.CLAIMED.equals(existing.state())) {
                return false;
            }
            prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            int updated;
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE jackpot_claims SET state=?, updated_ms=? WHERE spin_id=? AND state=?")) {
                ps.setString(1, JackpotClaimResult.REFUNDED);
                ps.setLong(2, System.currentTimeMillis());
                ps.setString(3, spinId);
                ps.setString(4, JackpotClaimResult.CLAIMED);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                conn.rollback();
                return false;
            }
            long amount = existing.claimMinor();
            if (amount > 0L) {
                long next = Math.min(jackpotCapMinor, safeAdd(getJackpotPoolMinor(), amount));
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "UPDATE casino_meta SET meta_value = ? WHERE meta_key = 'jackpot_pool_minor'")) {
                    ps.setLong(1, next);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "UPDATE casino_player_stats "
                                        + "SET jackpot_wins = MAX(0, jackpot_wins - 1), "
                                        + "total_payout_minor = MAX(0, total_payout_minor - ?), "
                                        + "updated_ms = ? WHERE player_uuid = ?")) {
                    ps.setLong(1, amount);
                    ps.setLong(2, System.currentTimeMillis());
                    ps.setString(3, existing.playerUuid());
                    ps.executeUpdate();
                }
            }
            conn.commit();
            return true;
        } catch (SQLException ex) {
            rollbackQuiet();
            logWarn("refundJackpotClaimBySpinId failed spin=" + spinId, ex);
            return false;
        } finally {
            restoreAutoCommit(prevAuto);
        }
    }

    /** Marks a confirmed jackpot transfer: state CLAIMED -> TRANSFERRED with the Core op id. */
    public synchronized boolean markJackpotClaimTransferred(String spinId, String opId) {
        if (spinId == null || opId == null || opId.isBlank()) {
            return false;
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "UPDATE jackpot_claims SET state='TRANSFERRED', op_id=?, updated_ms=? "
                                + "WHERE spin_id=? AND state IN ('CLAIMED','TRANSFERRED')")) {
            ps.setString(1, opId);
            ps.setLong(2, System.currentTimeMillis());
            ps.setString(3, spinId);
            return ps.executeUpdate() == 1;
        } catch (SQLException ex) {
            logWarn("markJackpotClaimTransferred failed", ex);
            return false;
        }
    }

    public synchronized boolean markJackpotClaimOpId(String spinId, String opId) {
        return markJackpotClaimTransferred(spinId, opId);
    }

    private JackpotClaimRecord readJackpotClaimLocked(String spinId) throws SQLException {
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT spin_id, player_uuid, claim_minor, slice_bps, min_claim_minor, state, op_id"
                                + " FROM jackpot_claims WHERE spin_id=?")) {
            ps.setString(1, spinId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new JackpotClaimRecord(
                        rs.getString(1), rs.getString(2), rs.getLong(3), rs.getInt(4),
                        rs.getLong(5), rs.getString(6), rs.getString(7));
            }
        }
    }

    /**
     * Atomically claims {@code sliceBps / 10000} of the current jackpot pool (e.g. 10000 = 100%,
     * 2500 = 25% mini-jackpot). Returns the claimed minor amount (0 if pool is below minimum).
     */
    public synchronized long claimJackpotSlice(UUID playerId, int sliceBps, long minClaimMinor) {
        if (playerId == null || sliceBps <= 0) {
            return 0L;
        }
        int clampedBps = Math.min(10_000, sliceBps);
        long pool = getJackpotPoolMinor();
        long claim = Math.floorDiv(pool * clampedBps, 10_000L);
        if (claim < Math.max(1L, minClaimMinor)) {
            return 0L;
        }
        long remaining = Math.max(0L, pool - claim);
        boolean prevAuto = true;
        try {
            prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE casino_meta SET meta_value = ? WHERE meta_key = 'jackpot_pool_minor'")) {
                ps.setLong(1, remaining);
                ps.executeUpdate();
            }
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            """
                            INSERT INTO casino_player_stats (
                                player_uuid, total_payout_minor, best_payout_minor, jackpot_wins, updated_ms
                            ) VALUES (?, ?, ?, 1, ?)
                            ON CONFLICT(player_uuid) DO UPDATE SET
                                total_payout_minor = total_payout_minor + excluded.total_payout_minor,
                                best_payout_minor = MAX(best_payout_minor, excluded.best_payout_minor),
                                jackpot_wins = jackpot_wins + 1,
                                updated_ms = excluded.updated_ms
                            """)) {
                ps.setString(1, playerId.toString());
                ps.setLong(2, claim);
                ps.setLong(3, claim);
                ps.setLong(4, System.currentTimeMillis());
                ps.executeUpdate();
            }
            conn.commit();
            return claim;
        } catch (SQLException ex) {
            rollbackQuiet();
            logWarn("claimJackpotSlice failed", ex);
            return 0L;
        } finally {
            restoreAutoCommit(prevAuto);
        }
    }

    /** Restores a claimed jackpot slice if treasury transfer fails (pool only). */
    public synchronized void refundJackpotClaim(long amountMinor) {
        refundJackpotClaim(null, amountMinor);
    }

    /** Atomically restores pool and rolls back player jackpot_wins/total_payout_minor on transfer failure. */
    public synchronized void refundJackpotClaim(UUID playerId, long amountMinor) {
        if (amountMinor <= 0L) {
            return;
        }
        long next = Math.min(jackpotCapMinor, safeAdd(getJackpotPoolMinor(), amountMinor));
        boolean prevAuto = true;
        try {
            prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE casino_meta SET meta_value = ? WHERE meta_key = 'jackpot_pool_minor'")) {
                ps.setLong(1, next);
                ps.executeUpdate();
            }
            if (playerId != null) {
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "UPDATE casino_player_stats "
                                        + "SET jackpot_wins = MAX(0, jackpot_wins - 1), "
                                        + "total_payout_minor = MAX(0, total_payout_minor - ?), "
                                        + "updated_ms = ? WHERE player_uuid = ?")) {
                    ps.setLong(1, amountMinor);
                    ps.setLong(2, System.currentTimeMillis());
                    ps.setString(3, playerId.toString());
                    ps.executeUpdate();
                }
            }
            conn.commit();
        } catch (SQLException ex) {
            rollbackQuiet();
            logWarn("refundJackpotClaim failed", ex);
        } finally {
            restoreAutoCommit(prevAuto);
        }
    }

    /** Updates best_payout_minor to reflect combined base + jackpot payout. */
    public synchronized void recordBestPayout(UUID playerId, long combinedPayoutMinor) {
        if (playerId == null || combinedPayoutMinor <= 0L) {
            return;
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "UPDATE casino_player_stats SET best_payout_minor = MAX(best_payout_minor, ?) "
                                + "WHERE player_uuid = ?")) {
            ps.setLong(1, combinedPayoutMinor);
            ps.setString(2, playerId.toString());
            ps.executeUpdate();
        } catch (SQLException ex) {
            logWarn("recordBestPayout failed", ex);
        }
    }

    @Override
    public synchronized void close() {
        try {
            if (conn != null && !conn.isClosed()) {
                try (var st = conn.createStatement();
                        var rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                    if (rs.next()) {
                        long busy = rs.getLong(1);
                        long log = rs.getLong(2);
                        long checkpointed = rs.getLong(3);
                        logWarn(
                                "casino.db wal_checkpoint(TRUNCATE): busy=" + busy + " log=" + log
                                        + " checkpointed=" + checkpointed,
                                null);
                        if (!(busy == 0L && checkpointed == log)) {
                            logWarn("casino.db wal_checkpoint(TRUNCATE) not clean on close", null);
                        }
                    }
                } catch (SQLException ex) {
                    logWarn("casino.db checkpoint on close failed", ex);
                }
                conn.close();
            }
        } catch (SQLException ex) {
            logWarn("casino.db close failed", ex);
        }
    }

    private static long safeAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE / 4L;
        }
    }

    private void rollbackQuiet() {
        try {
            conn.rollback();
        } catch (SQLException ignored) {
            // best effort
        }
    }

    private void restoreAutoCommit(boolean prev) {
        try {
            conn.setAutoCommit(prev);
        } catch (SQLException ignored) {
            // best effort
        }
    }

    private void logWarn(String msg, Exception ex) {
        if (logger != null) {
            logger.log(Level.WARNING, "casino-stats: " + msg, ex);
        }
    }
}
