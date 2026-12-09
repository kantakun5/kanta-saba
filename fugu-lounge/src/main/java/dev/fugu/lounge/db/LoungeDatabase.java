package dev.fugu.lounge.db;

import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Single-connection SQLite persistence for FuguLounge ({@code plugins/FuguLounge/lounge.db}).
 * Enforces WAL, synchronous=FULL, busy_timeout=5000, integrity_check on open,
 * and 10-generation VACUUM INTO startup backup rotation.
 */
public final class LoungeDatabase implements AutoCloseable {
    public static final int SCHEMA_VERSION = 1;
    public static final int DEFAULT_BACKUP_GENERATIONS = 10;

    private static final DateTimeFormatter BACKUP_TS_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);
    private static final AtomicLong BACKUP_SEQ = new AtomicLong(0L);

    private static final String[] SCHEMA_V1_DDL = {
        """
        CREATE TABLE lounge_installations(
          id TEXT PRIMARY KEY,
          type TEXT NOT NULL,
          owner_uuid TEXT NOT NULL,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          facing TEXT NOT NULL,
          felt_theme TEXT NOT NULL,
          lamp_enabled INTEGER NOT NULL,
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX lounge_installations_owner ON lounge_installations(owner_uuid, type)",
        "CREATE INDEX lounge_installations_world ON lounge_installations(world)",
        """
        CREATE TABLE lounge_stats(
          player_uuid TEXT PRIMARY KEY,
          player_name TEXT NOT NULL,
          billiards_games INTEGER NOT NULL DEFAULT 0,
          billiards_wins INTEGER NOT NULL DEFAULT 0,
          billiards_8ball_wins INTEGER NOT NULL DEFAULT 0,
          billiards_9ball_wins INTEGER NOT NULL DEFAULT 0,
          billiards_runouts INTEGER NOT NULL DEFAULT 0,
          darts_games INTEGER NOT NULL DEFAULT 0,
          darts_wins INTEGER NOT NULL DEFAULT 0,
          darts_best_countup INTEGER NOT NULL DEFAULT 0,
          darts_180_count INTEGER NOT NULL DEFAULT 0,
          darts_bulls_count INTEGER NOT NULL DEFAULT 0,
          wager_net_minor INTEGER NOT NULL DEFAULT 0,
          updated_at_ms INTEGER NOT NULL,
          uno_wins INTEGER NOT NULL DEFAULT 0,
          daifugo_wins INTEGER NOT NULL DEFAULT 0,
          old_maid_wins INTEGER NOT NULL DEFAULT 0,
          sevens_wins INTEGER NOT NULL DEFAULT 0,
          speed_wins INTEGER NOT NULL DEFAULT 0,
          poker_wins INTEGER NOT NULL DEFAULT 0,
          poker_hands_won INTEGER NOT NULL DEFAULT 0,
          card_games_played INTEGER NOT NULL DEFAULT 0,
          card_wager_net_minor INTEGER NOT NULL DEFAULT 0,
          roulette_spins INTEGER NOT NULL DEFAULT 0,
          roulette_wins INTEGER NOT NULL DEFAULT 0,
          roulette_best_payout_minor INTEGER NOT NULL DEFAULT 0,
          roulette_net_minor INTEGER NOT NULL DEFAULT 0,
          blackjack_hands INTEGER NOT NULL DEFAULT 0,
          blackjack_wins INTEGER NOT NULL DEFAULT 0,
          blackjack_naturals INTEGER NOT NULL DEFAULT 0,
          blackjack_net_minor INTEGER NOT NULL DEFAULT 0,
          cointoss_games INTEGER NOT NULL DEFAULT 0,
          cointoss_wins INTEGER NOT NULL DEFAULT 0,
          cointoss_net_minor INTEGER NOT NULL DEFAULT 0,
          chinchiro_games INTEGER NOT NULL DEFAULT 0,
          chinchiro_wins INTEGER NOT NULL DEFAULT 0,
          chinchiro_net_minor INTEGER NOT NULL DEFAULT 0)
        """,
        "CREATE INDEX lounge_stats_billiards ON lounge_stats(billiards_wins DESC, billiards_games ASC)",
        "CREATE INDEX lounge_stats_darts_cu ON lounge_stats(darts_best_countup DESC, darts_wins DESC)",
        "CREATE INDEX lounge_stats_darts_wins ON lounge_stats(darts_wins DESC, darts_180_count DESC)",
        "CREATE INDEX lounge_stats_cards ON lounge_stats(uno_wins DESC, card_games_played ASC)",
        "CREATE INDEX lounge_stats_poker ON lounge_stats(poker_wins DESC, poker_hands_won DESC)",
        "CREATE INDEX lounge_stats_roulette ON lounge_stats(roulette_wins DESC, roulette_spins ASC)",
        "CREATE INDEX lounge_stats_blackjack ON lounge_stats(blackjack_wins DESC, blackjack_hands ASC)",
        """
        CREATE TABLE IF NOT EXISTS lounge_roulette_daily_wager(
          player_uuid TEXT NOT NULL,
          day_key TEXT NOT NULL,
          wagered_minor INTEGER NOT NULL DEFAULT 0,
          updated_at_ms INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, day_key))
        """,
        """
        CREATE TABLE IF NOT EXISTS lounge_blackjack_daily_wager(
          player_uuid TEXT NOT NULL,
          day_key TEXT NOT NULL,
          wagered_minor INTEGER NOT NULL DEFAULT 0,
          updated_at_ms INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, day_key))
        """,
        """
        CREATE TABLE lounge_pending_ops(
          op_id TEXT PRIMARY KEY,
          kind TEXT NOT NULL,
          player_uuid TEXT NOT NULL,
          opponent_uuid TEXT NOT NULL,
          amount_minor INTEGER NOT NULL,
          hold_op_id TEXT NOT NULL,
          payload TEXT NOT NULL,
          attempts INTEGER NOT NULL DEFAULT 0,
          next_retry_ms INTEGER NOT NULL,
          created_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX lounge_pending_retry ON lounge_pending_ops(next_retry_ms ASC)"
    };

    public record InstallationRecord(
            String id,
            LoungeType type,
            UUID owner,
            String world,
            int x,
            int y,
            int z,
            Facing facing,
            FeltTheme feltTheme,
            boolean lampEnabled,
            long createdAtMs,
            long updatedAtMs) {
        public InstallationRecord {
            id = Objects.requireNonNull(id, "id");
            type = Objects.requireNonNull(type, "type");
            owner = Objects.requireNonNull(owner, "owner");
            world = Objects.requireNonNull(world, "world");
            facing = Objects.requireNonNull(facing, "facing");
            feltTheme = feltTheme == null ? FeltTheme.GREEN : feltTheme;
        }

        public BlockPos origin() {
            return new BlockPos(x, y, z);
        }
    }

    public record StatsRecord(
            UUID playerUuid,
            String playerName,
            int billiardsGames,
            int billiardsWins,
            int billiards8BallWins,
            int billiards9BallWins,
            int billiardsRunouts,
            int dartsGames,
            int dartsWins,
            int dartsBestCountup,
            int darts180Count,
            int dartsBullsCount,
            long wagerNetMinor,
            long updatedAtMs,
            int unoWins,
            int daifugoWins,
            int oldMaidWins,
            int sevensWins,
            int speedWins,
            int pokerWins,
            int pokerHandsWon,
            int cardGamesPlayed,
            long cardWagerNetMinor,
            int rouletteSpins,
            int rouletteWins,
            long rouletteBestPayoutMinor,
            long rouletteNetMinor,
            int blackjackHands,
            int blackjackWins,
            int blackjackNaturals,
            long blackjackNetMinor) {
        public StatsRecord(
                UUID playerUuid,
                String playerName,
                int billiardsGames,
                int billiardsWins,
                int billiards8BallWins,
                int billiards9BallWins,
                int billiardsRunouts,
                int dartsGames,
                int dartsWins,
                int dartsBestCountup,
                int darts180Count,
                int dartsBullsCount,
                long wagerNetMinor,
                long updatedAtMs,
                int unoWins,
                int daifugoWins,
                int oldMaidWins,
                int sevensWins,
                int speedWins,
                int pokerWins,
                int pokerHandsWon,
                int cardGamesPlayed,
                long cardWagerNetMinor,
                int rouletteSpins,
                int rouletteWins,
                long rouletteBestPayoutMinor,
                long rouletteNetMinor) {
            this(
                    playerUuid,
                    playerName,
                    billiardsGames,
                    billiardsWins,
                    billiards8BallWins,
                    billiards9BallWins,
                    billiardsRunouts,
                    dartsGames,
                    dartsWins,
                    dartsBestCountup,
                    darts180Count,
                    dartsBullsCount,
                    wagerNetMinor,
                    updatedAtMs,
                    unoWins,
                    daifugoWins,
                    oldMaidWins,
                    sevensWins,
                    speedWins,
                    pokerWins,
                    pokerHandsWon,
                    cardGamesPlayed,
                    cardWagerNetMinor,
                    rouletteSpins,
                    rouletteWins,
                    rouletteBestPayoutMinor,
                    rouletteNetMinor,
                    0,
                    0,
                    0,
                    0L);
        }
        public StatsRecord(
                UUID playerUuid,
                String playerName,
                int billiardsGames,
                int billiardsWins,
                int billiards8BallWins,
                int billiards9BallWins,
                int billiardsRunouts,
                int dartsGames,
                int dartsWins,
                int dartsBestCountup,
                int darts180Count,
                int dartsBullsCount,
                long wagerNetMinor,
                long updatedAtMs,
                int unoWins,
                int daifugoWins,
                int oldMaidWins,
                int sevensWins,
                int speedWins,
                int pokerWins,
                int pokerHandsWon,
                int cardGamesPlayed,
                long cardWagerNetMinor) {
            this(
                    playerUuid,
                    playerName,
                    billiardsGames,
                    billiardsWins,
                    billiards8BallWins,
                    billiards9BallWins,
                    billiardsRunouts,
                    dartsGames,
                    dartsWins,
                    dartsBestCountup,
                    darts180Count,
                    dartsBullsCount,
                    wagerNetMinor,
                    updatedAtMs,
                    unoWins,
                    daifugoWins,
                    oldMaidWins,
                    sevensWins,
                    speedWins,
                    pokerWins,
                    pokerHandsWon,
                    cardGamesPlayed,
                    cardWagerNetMinor,
                    0,
                    0,
                    0L,
                    0L);
        }

        public StatsRecord(
                UUID playerUuid,
                String playerName,
                int billiardsGames,
                int billiardsWins,
                int billiards8BallWins,
                int billiards9BallWins,
                int billiardsRunouts,
                int dartsGames,
                int dartsWins,
                int dartsBestCountup,
                int darts180Count,
                int dartsBullsCount,
                long wagerNetMinor,
                long updatedAtMs) {
            this(
                    playerUuid,
                    playerName,
                    billiardsGames,
                    billiardsWins,
                    billiards8BallWins,
                    billiards9BallWins,
                    billiardsRunouts,
                    dartsGames,
                    dartsWins,
                    dartsBestCountup,
                    darts180Count,
                    dartsBullsCount,
                    wagerNetMinor,
                    updatedAtMs,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0L);
        }
    }

    public enum PendingOpKind {
        CAPTURE_HOLD,
        RELEASE_HOLD,
        SOURCE_REFUND,
        GROUP_TRANSFER,
        TREASURY_PAYOUT,
        ROULETTE_PARTIAL_SETTLE,
        BLACKJACK_PARTIAL_SETTLE
    }

    public record PendingOpRecord(
            String opId,
            PendingOpKind kind,
            UUID playerUuid,
            UUID opponentUuid,
            long amountMinor,
            String holdOpId,
            String payload,
            int attempts,
            long nextRetryMs,
            long createdAtMs) {
        public PendingOpRecord {
            opId = Objects.requireNonNull(opId, "opId");
            kind = Objects.requireNonNull(kind, "kind");
            playerUuid = Objects.requireNonNull(playerUuid, "playerUuid");
            opponentUuid = opponentUuid == null ? new UUID(0L, 0L) : opponentUuid;
            holdOpId = holdOpId == null ? "" : holdOpId;
            payload = payload == null ? "" : payload;
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection conn) throws SQLException;
    }

    private final Path dbFile;
    private final Connection connection;
    private boolean closed;

    public LoungeDatabase(Path dbFile) throws IOException {
        this(dbFile, DEFAULT_BACKUP_GENERATIONS);
    }

    public LoungeDatabase(Path dbFile, int backupGenerations) throws IOException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        boolean existedBefore = Files.exists(this.dbFile);
        if (existedBefore) {
            if (Files.isDirectory(this.dbFile)) {
                throw new IOException("lounge db path is a directory: " + this.dbFile);
            }
            if (Files.size(this.dbFile) == 0L) {
                throw new IOException("lounge db file is empty: " + this.dbFile);
            }
        } else {
            Path parent = this.dbFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        }

        Driver sqliteDriver;
        try {
            Class<?> cls = Class.forName("org.sqlite.JDBC");
            sqliteDriver = (Driver) cls.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError ex) {
            throw new IOException("sqlite JDBC driver not found", ex);
        }

        Connection conn;
        try {
            String url = "jdbc:sqlite:" + this.dbFile;
            conn = sqliteDriver.connect(url, new Properties());
            if (conn == null) {
                conn = DriverManager.getConnection(url);
            }
        } catch (SQLException ex) {
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw new IOException("failed to open lounge db: " + this.dbFile, ex);
        }

        try {
            configurePragmas(conn);
            int version = readUserVersion(conn);
            if (version == 0) {
                if (existedBefore) {
                    throw new IOException("existing lounge db has uninitialized schema (user_version=0)");
                }
                createSchemaLatest(conn);
            } else if (version != SCHEMA_VERSION) {
                throw new IOException("unsupported lounge db schema version: " + version);
            } else {
                ensureCardStatsColumns(conn);
                ensureRouletteSchema(conn);
                ensureBlackjackSchema(conn);
            }
            if (!integrityCheckConn(conn)) {
                throw new IOException("lounge db integrity check failed: " + this.dbFile);
            }
            this.connection = conn;
            if (existedBefore && backupGenerations > 0) {
                rotateStartupBackup(backupGenerations);
            }
        } catch (IOException ex) {
            closeQuietly(conn);
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw ex;
        } catch (SQLException | RuntimeException ex) {
            closeQuietly(conn);
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw new IOException("failed to initialize lounge db: " + this.dbFile, ex);
        }
    }

    public Path dbFile() {
        return dbFile;
    }

    public Path backupsDir() {
        Path parent = dbFile.getParent();
        return (parent == null ? Path.of(".") : parent).resolve("backups");
    }

    public synchronized boolean integrityCheck() {
        if (closed) {
            return false;
        }
        return integrityCheckConn(connection);
    }

    public synchronized Path rotateStartupBackup(int maxGenerations) throws IOException {
        ensureOpen();
        Path dir = backupsDir();
        Files.createDirectories(dir);
        String stamp = BACKUP_TS_FMT.format(Instant.now()) + "-" + BACKUP_SEQ.incrementAndGet();
        Path target = dir.resolve("lounge-" + stamp + ".db");
        backupTo(target);
        pruneBackups(dir, Math.max(1, maxGenerations));
        return target;
    }

    public synchronized void backupTo(Path target) throws IOException {
        ensureOpen();
        Objects.requireNonNull(target, "target");
        Path abs = target.toAbsolutePath();
        Path parent = abs.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.deleteIfExists(abs);
        String escaped = abs.toString().replace("'", "''");
        try (Statement st = connection.createStatement()) {
            st.execute("VACUUM INTO '" + escaped + "'");
        } catch (SQLException ex) {
            throw new IOException("failed to backup lounge db to " + abs, ex);
        }
    }

    private static void pruneBackups(Path dir, int maxGenerations) throws IOException {
        List<Path> backups;
        try (Stream<Path> stream = Files.list(dir)) {
            backups = stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".db"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
        int toDelete = backups.size() - maxGenerations;
        for (int i = 0; i < toDelete; i++) {
            Files.deleteIfExists(backups.get(i));
        }
    }

    // ---- Installations CRUD ----

    public void insertInstallation(InstallationRecord rec) throws IOException {
        Objects.requireNonNull(rec, "rec");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_installations(
                      id, type, owner_uuid, world, x, y, z, facing, felt_theme, lamp_enabled, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, rec.id());
                ps.setString(2, rec.type().name());
                ps.setString(3, rec.owner().toString());
                ps.setString(4, rec.world());
                ps.setInt(5, rec.x());
                ps.setInt(6, rec.y());
                ps.setInt(7, rec.z());
                ps.setString(8, rec.facing().name());
                ps.setString(9, rec.feltTheme().key());
                ps.setInt(10, rec.lampEnabled() ? 1 : 0);
                ps.setLong(11, rec.createdAtMs());
                ps.setLong(12, rec.updatedAtMs());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<InstallationRecord> findInstallation(String id) throws IOException {
        Objects.requireNonNull(id, "id");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_installations WHERE id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readInstallation(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<InstallationRecord> listInstallations() throws IOException {
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_installations ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                List<InstallationRecord> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(readInstallation(rs));
                }
                return List.copyOf(out);
            }
        });
    }

    public List<InstallationRecord> listInstallationsByWorld(String world) throws IOException {
        Objects.requireNonNull(world, "world");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_installations WHERE world = ? ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, world);
                try (ResultSet rs = ps.executeQuery()) {
                    List<InstallationRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readInstallation(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<InstallationRecord> listInstallationsByOwner(UUID owner) throws IOException {
        Objects.requireNonNull(owner, "owner");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_installations WHERE owner_uuid = ? ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, owner.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    List<InstallationRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readInstallation(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public int countInstallationsByOwnerAndType(UUID owner, LoungeType type) throws IOException {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(type, "type");
        return inRead(conn -> {
            String sql = "SELECT COUNT(*) FROM lounge_installations WHERE owner_uuid = ? AND type = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, owner.toString());
                ps.setString(2, type.name());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public boolean updateInstallationThemeAndLamp(String id, FeltTheme theme, boolean lampEnabled, long updatedAtMs)
            throws IOException {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(theme, "theme");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_installations SET felt_theme = ?, lamp_enabled = ?, updated_at_ms = ? WHERE id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, theme.key());
                ps.setInt(2, lampEnabled ? 1 : 0);
                ps.setLong(3, updatedAtMs);
                ps.setString(4, id);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean deleteInstallation(String id) throws IOException {
        Objects.requireNonNull(id, "id");
        return inWriteTransaction(conn -> {
            String sql = "DELETE FROM lounge_installations WHERE id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, id);
                return ps.executeUpdate() > 0;
            }
        });
    }

    // ---- Stats & Rankings ----

    public Optional<StatsRecord> getStats(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE player_uuid = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readStats(rs)) : Optional.empty();
                }
            }
        });
    }

    public void recordBilliardsGame(
            UUID playerUuid,
            String playerName,
            boolean win,
            boolean eightBallWin,
            boolean nineBallWin,
            boolean runout,
            long wagerDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, billiards_games, billiards_wins,
                      billiards_8ball_wins, billiards_9ball_wins, billiards_runouts,
                      wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      billiards_games = lounge_stats.billiards_games + 1,
                      billiards_wins = lounge_stats.billiards_wins + excluded.billiards_wins,
                      billiards_8ball_wins = lounge_stats.billiards_8ball_wins + excluded.billiards_8ball_wins,
                      billiards_9ball_wins = lounge_stats.billiards_9ball_wins + excluded.billiards_9ball_wins,
                      billiards_runouts = lounge_stats.billiards_runouts + excluded.billiards_runouts,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, win ? 1 : 0);
                ps.setInt(4, eightBallWin ? 1 : 0);
                ps.setInt(5, nineBallWin ? 1 : 0);
                ps.setInt(6, runout ? 1 : 0);
                ps.setLong(7, wagerDeltaMinor);
                ps.setLong(8, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordDartsGame(
            UUID playerUuid,
            String playerName,
            boolean win,
            int countUpScore,
            int oneEighties,
            int bullsCount,
            long wagerDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int cu = Math.max(0, countUpScore);
        int c180 = Math.max(0, oneEighties);
        int bulls = Math.max(0, bullsCount);
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, darts_games, darts_wins,
                      darts_best_countup, darts_180_count, darts_bulls_count,
                      wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      darts_games = lounge_stats.darts_games + 1,
                      darts_wins = lounge_stats.darts_wins + excluded.darts_wins,
                      darts_best_countup = MAX(lounge_stats.darts_best_countup, excluded.darts_best_countup),
                      darts_180_count = lounge_stats.darts_180_count + excluded.darts_180_count,
                      darts_bulls_count = lounge_stats.darts_bulls_count + excluded.darts_bulls_count,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, win ? 1 : 0);
                ps.setInt(4, cu);
                ps.setInt(5, c180);
                ps.setInt(6, bulls);
                ps.setLong(7, wagerDeltaMinor);
                ps.setLong(8, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<StatsRecord> topByBilliardsWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE billiards_games > 0 ORDER BY billiards_wins DESC, billiards_games ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<StatsRecord> topByDartsBestCountUp(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE darts_best_countup > 0 ORDER BY darts_best_countup DESC, darts_wins DESC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<StatsRecord> topByDartsWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE darts_games > 0 ORDER BY darts_wins DESC, darts_180_count DESC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public void recordCardGame(
            UUID playerId,
            String name,
            CardGameType gameType,
            boolean won,
            long wagerDeltaMinor,
            long nowMs) throws IOException {
        recordCardGame(playerId, name, gameType, won, 0, wagerDeltaMinor, nowMs);
    }

    public void recordCardGame(
            UUID playerId,
            String name,
            CardGameType gameType,
            boolean won,
            int pokerHandsWonDelta,
            long wagerDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(gameType, "gameType");
        String safeName = name == null || name.isBlank() ? playerId.toString() : name;
        int unoWin = won && gameType == CardGameType.UNO ? 1 : 0;
        int daifugoWin = won && gameType == CardGameType.DAIFUGO ? 1 : 0;
        int oldMaidWin = won && gameType == CardGameType.OLD_MAID ? 1 : 0;
        int sevensWin = won && gameType == CardGameType.SEVENS ? 1 : 0;
        int speedWin = won && gameType == CardGameType.SPEED ? 1 : 0;
        int pokerWin = won && gameType == CardGameType.TEXAS_HOLDEM ? 1 : 0;
        int safeHandsWon = Math.max(0, pokerHandsWonDelta);

        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, uno_wins, daifugo_wins, old_maid_wins,
                      sevens_wins, speed_wins, poker_wins, poker_hands_won,
                      card_games_played, card_wager_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      uno_wins = lounge_stats.uno_wins + excluded.uno_wins,
                      daifugo_wins = lounge_stats.daifugo_wins + excluded.daifugo_wins,
                      old_maid_wins = lounge_stats.old_maid_wins + excluded.old_maid_wins,
                      sevens_wins = lounge_stats.sevens_wins + excluded.sevens_wins,
                      speed_wins = lounge_stats.speed_wins + excluded.speed_wins,
                      poker_wins = lounge_stats.poker_wins + excluded.poker_wins,
                      poker_hands_won = lounge_stats.poker_hands_won + excluded.poker_hands_won,
                      card_games_played = lounge_stats.card_games_played + 1,
                      card_wager_net_minor = lounge_stats.card_wager_net_minor + excluded.card_wager_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerId.toString());
                ps.setString(2, safeName);
                ps.setInt(3, unoWin);
                ps.setInt(4, daifugoWin);
                ps.setInt(5, oldMaidWin);
                ps.setInt(6, sevensWin);
                ps.setInt(7, speedWin);
                ps.setInt(8, pokerWin);
                ps.setInt(9, safeHandsWon);
                ps.setLong(10, wagerDeltaMinor);
                ps.setLong(11, wagerDeltaMinor);
                ps.setLong(12, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<StatsRecord> topByCardWins(CardGameType gameType, int limit) throws IOException {
        Objects.requireNonNull(gameType, "gameType");
        int clamped = Math.max(1, Math.min(100, limit));
        String winCol = switch (gameType) {
            case UNO -> "uno_wins";
            case DAIFUGO -> "daifugo_wins";
            case OLD_MAID -> "old_maid_wins";
            case SEVENS -> "sevens_wins";
            case SPEED -> "speed_wins";
            case TEXAS_HOLDEM -> "poker_wins";
        };
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE " + winCol + " > 0 ORDER BY "
                    + winCol + " DESC, card_games_played ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<StatsRecord> topByPokerWins(int limit) throws IOException {
        return topByCardWins(CardGameType.TEXAS_HOLDEM, limit);
    }

    public void recordRouletteSpin(
            UUID playerUuid,
            String playerName,
            boolean won,
            long payoutMinor,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        long safePayout = Math.max(0L, payoutMinor);
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, roulette_spins, roulette_wins,
                      roulette_best_payout_minor, roulette_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      roulette_spins = lounge_stats.roulette_spins + 1,
                      roulette_wins = lounge_stats.roulette_wins + excluded.roulette_wins,
                      roulette_best_payout_minor = MAX(lounge_stats.roulette_best_payout_minor, excluded.roulette_best_payout_minor),
                      roulette_net_minor = lounge_stats.roulette_net_minor + excluded.roulette_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, won ? 1 : 0);
                ps.setLong(4, safePayout);
                ps.setLong(5, netDeltaMinor);
                ps.setLong(6, netDeltaMinor);
                ps.setLong(7, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<StatsRecord> topByRouletteWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE roulette_spins > 0 ORDER BY roulette_wins DESC, roulette_spins ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public long getRouletteDailyWagerMinor(UUID playerUuid, String dayKey) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        return inRead(conn -> {
            String sql = "SELECT wagered_minor FROM lounge_roulette_daily_wager WHERE player_uuid = ? AND day_key = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, dayKey);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Math.max(0L, rs.getLong(1)) : 0L;
                }
            }
        });
    }

    public void addRouletteDailyWagerMinor(UUID playerUuid, String dayKey, long deltaMinor, long nowMs)
            throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_roulette_daily_wager(player_uuid, day_key, wagered_minor, updated_at_ms)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                      wagered_minor = MAX(0, lounge_roulette_daily_wager.wagered_minor + ?),
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, dayKey);
                ps.setLong(3, Math.max(0L, deltaMinor));
                ps.setLong(4, nowMs);
                ps.setLong(5, deltaMinor);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordBlackjackRound(
            UUID playerUuid,
            String playerName,
            int handsPlayedDelta,
            int handsWonDelta,
            int naturalsDelta,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int safeHands = Math.max(0, handsPlayedDelta);
        int safeWins = Math.max(0, handsWonDelta);
        int safeNaturals = Math.max(0, naturalsDelta);
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, blackjack_hands, blackjack_wins,
                      blackjack_naturals, blackjack_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      blackjack_hands = lounge_stats.blackjack_hands + excluded.blackjack_hands,
                      blackjack_wins = lounge_stats.blackjack_wins + excluded.blackjack_wins,
                      blackjack_naturals = lounge_stats.blackjack_naturals + excluded.blackjack_naturals,
                      blackjack_net_minor = lounge_stats.blackjack_net_minor + excluded.blackjack_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, safeHands);
                ps.setInt(4, safeWins);
                ps.setInt(5, safeNaturals);
                ps.setLong(6, netDeltaMinor);
                ps.setLong(7, netDeltaMinor);
                ps.setLong(8, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordCoinTossResult(
            UUID playerUuid,
            String playerName,
            boolean won,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int winsDelta = won ? 1 : 0;
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, cointoss_games, cointoss_wins,
                      cointoss_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      cointoss_games = lounge_stats.cointoss_games + 1,
                      cointoss_wins = lounge_stats.cointoss_wins + excluded.cointoss_wins,
                      cointoss_net_minor = lounge_stats.cointoss_net_minor + excluded.cointoss_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, winsDelta);
                ps.setLong(4, netDeltaMinor);
                ps.setLong(5, netDeltaMinor);
                ps.setLong(6, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordChinchiroResult(
            UUID playerUuid,
            String playerName,
            boolean won,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int winsDelta = won ? 1 : 0;
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, chinchiro_games, chinchiro_wins,
                      chinchiro_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      chinchiro_games = lounge_stats.chinchiro_games + 1,
                      chinchiro_wins = lounge_stats.chinchiro_wins + excluded.chinchiro_wins,
                      chinchiro_net_minor = lounge_stats.chinchiro_net_minor + excluded.chinchiro_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, winsDelta);
                ps.setLong(4, netDeltaMinor);
                ps.setLong(5, netDeltaMinor);
                ps.setLong(6, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<StatsRecord> topByBlackjackWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE blackjack_hands > 0 ORDER BY blackjack_wins DESC, blackjack_hands ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public long getBlackjackDailyWagerMinor(UUID playerUuid, String dayKey) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        return inRead(conn -> {
            String sql = "SELECT wagered_minor FROM lounge_blackjack_daily_wager WHERE player_uuid = ? AND day_key = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, dayKey);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Math.max(0L, rs.getLong(1)) : 0L;
                }
            }
        });
    }

    public void addBlackjackDailyWagerMinor(UUID playerUuid, String dayKey, long deltaMinor, long nowMs)
            throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_blackjack_daily_wager(player_uuid, day_key, wagered_minor, updated_at_ms)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                      wagered_minor = MAX(0, lounge_blackjack_daily_wager.wagered_minor + ?),
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, dayKey);
                ps.setLong(3, Math.max(0L, deltaMinor));
                ps.setLong(4, nowMs);
                ps.setLong(5, deltaMinor);
                ps.executeUpdate();
            }
            return null;
        });
    }

    // ---- Pending Ops (Crash-safe Escrow / Refund Recovery) ----

    public void upsertPendingOp(PendingOpRecord op) throws IOException {
        Objects.requireNonNull(op, "op");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_pending_ops(
                      op_id, kind, player_uuid, opponent_uuid, amount_minor, hold_op_id, payload, attempts, next_retry_ms, created_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(op_id) DO UPDATE SET
                      attempts = excluded.attempts,
                      next_retry_ms = excluded.next_retry_ms,
                      hold_op_id = excluded.hold_op_id,
                      payload = excluded.payload
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, op.opId());
                ps.setString(2, op.kind().name());
                ps.setString(3, op.playerUuid().toString());
                ps.setString(4, op.opponentUuid().toString());
                ps.setLong(5, op.amountMinor());
                ps.setString(6, op.holdOpId());
                ps.setString(7, op.payload());
                ps.setInt(8, op.attempts());
                ps.setLong(9, op.nextRetryMs());
                ps.setLong(10, op.createdAtMs());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<PendingOpRecord> listDuePendingOps(long nowMs) throws IOException {
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_pending_ops WHERE next_retry_ms <= ? ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, nowMs);
                try (ResultSet rs = ps.executeQuery()) {
                    List<PendingOpRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readPendingOp(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<PendingOpRecord> listAllPendingOps() throws IOException {
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_pending_ops ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                List<PendingOpRecord> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(readPendingOp(rs));
                }
                return List.copyOf(out);
            }
        });
    }

    public boolean bumpPendingOpRetry(String opId, int attempts, long nextRetryMs) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_pending_ops SET attempts = ?, next_retry_ms = ? WHERE op_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, attempts);
                ps.setLong(2, nextRetryMs);
                ps.setString(3, opId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean deletePendingOp(String opId) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inWriteTransaction(conn -> {
            String sql = "DELETE FROM lounge_pending_ops WHERE op_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, opId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        try {
            connection.close();
        } catch (SQLException ex) {
            throw new IOException("failed to close lounge db", ex);
        }
    }

    private synchronized <T> T inWriteTransaction(SqlWork<T> work) throws IOException {
        ensureOpen();
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            T result = work.run(connection);
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return result;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = connection.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw new IOException("sqlite write transaction failed", ex);
        }
    }

    private synchronized <T> T inRead(SqlWork<T> work) throws IOException {
        ensureOpen();
        try {
            return work.run(connection);
        } catch (SQLException | RuntimeException ex) {
            throw new IOException("sqlite read failed", ex);
        }
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("lounge db is closed");
        }
    }

    private static InstallationRecord readInstallation(ResultSet rs) throws SQLException {
        return new InstallationRecord(
                rs.getString("id"),
                LoungeType.valueOf(rs.getString("type")),
                UUID.fromString(rs.getString("owner_uuid")),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                Facing.valueOf(rs.getString("facing")),
                FeltTheme.parse(rs.getString("felt_theme")),
                rs.getInt("lamp_enabled") != 0,
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static StatsRecord readStats(ResultSet rs) throws SQLException {
        return new StatsRecord(
                UUID.fromString(rs.getString("player_uuid")),
                rs.getString("player_name"),
                rs.getInt("billiards_games"),
                rs.getInt("billiards_wins"),
                rs.getInt("billiards_8ball_wins"),
                rs.getInt("billiards_9ball_wins"),
                rs.getInt("billiards_runouts"),
                rs.getInt("darts_games"),
                rs.getInt("darts_wins"),
                rs.getInt("darts_best_countup"),
                rs.getInt("darts_180_count"),
                rs.getInt("darts_bulls_count"),
                rs.getLong("wager_net_minor"),
                rs.getLong("updated_at_ms"),
                rs.getInt("uno_wins"),
                rs.getInt("daifugo_wins"),
                rs.getInt("old_maid_wins"),
                rs.getInt("sevens_wins"),
                rs.getInt("speed_wins"),
                rs.getInt("poker_wins"),
                rs.getInt("poker_hands_won"),
                rs.getInt("card_games_played"),
                rs.getLong("card_wager_net_minor"),
                rs.getInt("roulette_spins"),
                rs.getInt("roulette_wins"),
                rs.getLong("roulette_best_payout_minor"),
                rs.getLong("roulette_net_minor"),
                rs.getInt("blackjack_hands"),
                rs.getInt("blackjack_wins"),
                rs.getInt("blackjack_naturals"),
                rs.getLong("blackjack_net_minor"));
    }

    private static PendingOpRecord readPendingOp(ResultSet rs) throws SQLException {
        return new PendingOpRecord(
                rs.getString("op_id"),
                PendingOpKind.valueOf(rs.getString("kind")),
                UUID.fromString(rs.getString("player_uuid")),
                UUID.fromString(rs.getString("opponent_uuid")),
                rs.getLong("amount_minor"),
                rs.getString("hold_op_id"),
                rs.getString("payload"),
                rs.getInt("attempts"),
                rs.getLong("next_retry_ms"),
                rs.getLong("created_at_ms"));
    }

    private static void configurePragmas(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
    }

    private static int readUserVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            if (!rs.next()) {
                throw new SQLException("missing PRAGMA user_version result");
            }
            return rs.getInt(1);
        }
    }

    private static boolean integrityCheckConn(Connection conn) {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            int rows = 0;
            boolean ok = false;
            while (rs.next()) {
                rows++;
                String result = rs.getString(1);
                if (rows == 1 && "ok".equalsIgnoreCase(result == null ? "" : result.trim())) {
                    ok = true;
                } else {
                    ok = false;
                }
            }
            return rows == 1 && ok;
        } catch (SQLException ex) {
            return false;
        }
    }

    private static void ensureCardStatsColumns(Connection conn) throws SQLException {
        Set<String> existing = new HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(lounge_stats)")) {
            while (rs.next()) {
                String col = rs.getString("name");
                if (col != null) {
                    existing.add(col.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        String[] cardColumns = {
            "uno_wins",
            "daifugo_wins",
            "old_maid_wins",
            "sevens_wins",
            "speed_wins",
            "poker_wins",
            "poker_hands_won",
            "card_games_played",
            "card_wager_net_minor"
        };
        List<String> missing = new ArrayList<>();
        for (String col : cardColumns) {
            if (!existing.contains(col)) {
                missing.add(col);
            }
        }
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String col : missing) {
                    st.execute("ALTER TABLE lounge_stats ADD COLUMN " + col + " INTEGER NOT NULL DEFAULT 0");
                }
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_cards ON lounge_stats(uno_wins DESC, card_games_played ASC)");
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_poker ON lounge_stats(poker_wins DESC, poker_hands_won DESC)");
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void ensureRouletteSchema(Connection conn) throws SQLException {
        Set<String> existing = new HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(lounge_stats)")) {
            while (rs.next()) {
                String col = rs.getString("name");
                if (col != null) {
                    existing.add(col.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        String[] rouletteColumns = {
            "roulette_spins",
            "roulette_wins",
            "roulette_best_payout_minor",
            "roulette_net_minor"
        };
        List<String> missing = new ArrayList<>();
        for (String col : rouletteColumns) {
            if (!existing.contains(col)) {
                missing.add(col);
            }
        }
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String col : missing) {
                    st.execute("ALTER TABLE lounge_stats ADD COLUMN " + col + " INTEGER NOT NULL DEFAULT 0");
                }
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_roulette ON lounge_stats(roulette_wins DESC, roulette_spins ASC)");
                st.execute("""
                        CREATE TABLE IF NOT EXISTS lounge_roulette_daily_wager(
                          player_uuid TEXT NOT NULL,
                          day_key TEXT NOT NULL,
                          wagered_minor INTEGER NOT NULL DEFAULT 0,
                          updated_at_ms INTEGER NOT NULL,
                          PRIMARY KEY(player_uuid, day_key))
                        """);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void ensureBlackjackSchema(Connection conn) throws SQLException {
        Set<String> existing = new HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(lounge_stats)")) {
            while (rs.next()) {
                String col = rs.getString("name");
                if (col != null) {
                    existing.add(col.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        String[] blackjackColumns = {
            "blackjack_hands",
            "blackjack_wins",
            "blackjack_naturals",
            "blackjack_net_minor",
            "cointoss_games",
            "cointoss_wins",
            "cointoss_net_minor",
            "chinchiro_games",
            "chinchiro_wins",
            "chinchiro_net_minor"
        };
        List<String> missing = new ArrayList<>();
        for (String col : blackjackColumns) {
            if (!existing.contains(col)) {
                missing.add(col);
            }
        }
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String col : missing) {
                    st.execute("ALTER TABLE lounge_stats ADD COLUMN " + col + " INTEGER NOT NULL DEFAULT 0");
                }
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_blackjack ON lounge_stats(blackjack_wins DESC, blackjack_hands ASC)");
                st.execute("""
                        CREATE TABLE IF NOT EXISTS lounge_blackjack_daily_wager(
                          player_uuid TEXT NOT NULL,
                          day_key TEXT NOT NULL,
                          wagered_minor INTEGER NOT NULL DEFAULT 0,
                          updated_at_ms INTEGER NOT NULL,
                          PRIMARY KEY(player_uuid, day_key))
                        """);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void createSchemaLatest(Connection conn) throws SQLException {
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String ddl : SCHEMA_V1_DDL) {
                    st.execute(ddl);
                }
                st.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void deleteDbFiles(Path dbFile) {
        if (dbFile == null) {
            return;
        }
        Path abs = dbFile.toAbsolutePath();
        deleteQuietly(abs);
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-wal"));
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-shm"));
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-journal"));
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.close();
        } catch (SQLException ignored) {
        }
    }
}
