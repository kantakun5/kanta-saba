package dev.fugu.fishing;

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
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * Single-connection SQLite WAL persistence store for {@code plugins/FuguFishing/fishing.db}.
 */
public final class FishingDatabase implements AutoCloseable {
    public static final int SCHEMA_VERSION = 2;
    public static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    public static final LocalTime DAY_ROLLOVER = LocalTime.of(2, 0);

    private static final String SELL_AUDIT_DDL =
            """
            CREATE TABLE IF NOT EXISTS fish_sell_audit (
              sale_id TEXT PRIMARY KEY,
              player_uuid TEXT NOT NULL,
              player_name TEXT NOT NULL,
              day_key TEXT NOT NULL,
              mode TEXT NOT NULL CHECK(mode IN ('SINGLE','BULK')),
              status TEXT NOT NULL CHECK(status IN ('PREPARED','SOLD','RESTORED','ROLLBACK_FAILED','COMMIT_UNKNOWN','FAILED')),
              total_base_coins INTEGER NOT NULL,
              bonus_bps INTEGER NOT NULL,
              total_bonus_coins INTEGER NOT NULL,
              total_coins INTEGER NOT NULL,
              reserved_minor INTEGER NOT NULL,
              operation_id TEXT,
              error_code TEXT,
              items_json TEXT NOT NULL,
              created_at_ms INTEGER NOT NULL,
              updated_at_ms INTEGER NOT NULL
            )
            """;

    private static final String SELL_AUDIT_INDEX_DDL =
            "CREATE INDEX IF NOT EXISTS fish_sell_audit_player_day ON fish_sell_audit(player_uuid, day_key)";

    private static final String[] SCHEMA_DDL = {
        "CREATE TABLE IF NOT EXISTS schema_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
        """
        CREATE TABLE IF NOT EXISTS fish_dex (
          player_uuid TEXT NOT NULL,
          fish_id TEXT NOT NULL,
          caught_count INTEGER NOT NULL,
          best_size_cm REAL NOT NULL,
          best_weight_kg REAL NOT NULL,
          first_caught_at INTEGER NOT NULL,
          last_caught_at INTEGER NOT NULL,
          PRIMARY KEY (player_uuid, fish_id)
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS world_records (
          fish_id TEXT PRIMARY KEY,
          holder_uuid TEXT NOT NULL,
          holder_name TEXT NOT NULL,
          size_cm REAL NOT NULL,
          weight_kg REAL NOT NULL,
          caught_at INTEGER NOT NULL
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS fish_displays (
          id TEXT PRIMARY KEY,
          owner_uuid TEXT NOT NULL,
          owner_name TEXT NOT NULL,
          kind TEXT NOT NULL,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          facing TEXT NOT NULL,
          fish_json TEXT NOT NULL,
          created_at INTEGER NOT NULL
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS tourney_history (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          started_at INTEGER NOT NULL,
          ended_at INTEGER NOT NULL,
          mode TEXT NOT NULL,
          target_fish_id TEXT,
          winner_uuid TEXT,
          winner_name TEXT,
          winner_score REAL NOT NULL,
          participants_count INTEGER NOT NULL
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS player_daily_sell (
          player_uuid TEXT NOT NULL,
          day_key TEXT NOT NULL,
          sold_minor INTEGER NOT NULL,
          PRIMARY KEY (player_uuid, day_key)
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS player_prefs (
          player_uuid TEXT PRIMARY KEY,
          minigame_enabled INTEGER NOT NULL,
          classic_ui INTEGER NOT NULL,
          title_unlocked INTEGER NOT NULL,
          active_title TEXT
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS dex_milestones (
          player_uuid TEXT NOT NULL,
          milestone_count INTEGER NOT NULL,
          claimed_at INTEGER NOT NULL,
          PRIMARY KEY (player_uuid, milestone_count)
        )
        """,
        SELL_AUDIT_DDL,
        "CREATE INDEX IF NOT EXISTS fish_displays_owner ON fish_displays(owner_uuid)",
        "CREATE INDEX IF NOT EXISTS fish_displays_world ON fish_displays(world)",
        "CREATE INDEX IF NOT EXISTS tourney_history_recent ON tourney_history(ended_at DESC, id DESC)",
        SELL_AUDIT_INDEX_DDL
    };

    public record DexEntry(
            String fishId,
            int caughtCount,
            double bestSizeCm,
            double bestWeightKg,
            long firstCaughtAtMs,
            long lastCaughtAtMs) {}

    public record WorldRecord(
            String fishId,
            UUID holderUuid,
            String holderName,
            double sizeCm,
            double weightKg,
            long caughtAtMs) {}

    public record CatchRecordResult(
            boolean firstDiscovery,
            boolean personalBest,
            boolean worldRecord,
            Double previousWorldRecordSizeCm) {}

    public record DisplayRecord(
            String id,
            UUID ownerUuid,
            String ownerName,
            DisplayKitKind kind,
            String world,
            int x,
            int y,
            int z,
            String facing,
            List<StoredFish> fishList,
            long createdAtMs) {}

    public record SellReservationResult(
            boolean allowed, long soldBeforeMinor, long soldAfterMinor, long remainingMinor) {}

    public record PlayerPrefs(
            UUID playerUuid,
            boolean minigameEnabled,
            boolean classicUi,
            boolean titleUnlocked,
            String activeTitle) {}

    public record TourneyRecord(
            long id,
            long startedAtMs,
            long endedAtMs,
            String mode,
            String targetFishId,
            UUID winnerUuid,
            String winnerName,
            double winnerScore,
            int participantsCount) {}

    public record SellAuditItem(
            String fishId,
            String jaName,
            UUID catcherUuid,
            int amount,
            double sizeCm,
            boolean minigameBonus,
            long baseUnitCoins,
            long bonusUnitCoins,
            long unitSellCoins,
            boolean selfCaught) {}

    public record SellAuditRecord(
            String saleId,
            UUID playerUuid,
            String playerName,
            String dayKey,
            String mode,
            String status,
            long totalBaseCoins,
            int bonusBps,
            long totalBonusCoins,
            long totalCoins,
            long reservedMinor,
            String operationId,
            String errorCode,
            String itemsJson,
            long createdAtMs,
            long updatedAtMs) {}

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection conn) throws SQLException;
    }

    private final Path dbFile;
    private final Connection connection;
    private boolean closed;

    public FishingDatabase(Path dbFile) throws IOException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        boolean existedBefore = Files.exists(this.dbFile);
        if (existedBefore) {
            if (Files.isDirectory(this.dbFile)) {
                throw new IOException("fishing db path is a directory: " + this.dbFile);
            }
            if (Files.size(this.dbFile) == 0L) {
                throw new IOException("fishing db file is empty: " + this.dbFile);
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
            throw new IOException("failed to open fishing db: " + this.dbFile, ex);
        }

        try {
            configurePragmas(conn);
            if (!integrityCheckConn(conn)) {
                throw new IOException("fishing db integrity_check failed: " + this.dbFile);
            }
            int version = readUserVersion(conn);
            if (version == 0) {
                if (existedBefore) {
                    throw new IOException("existing fishing db has uninitialized schema (user_version=0)");
                }
                createSchema(conn);
            } else if (version == 1) {
                migrateV1ToV2(conn);
            } else if (version == SCHEMA_VERSION) {
                ensureSellAuditTable(conn);
            } else {
                throw new IOException("unsupported fishing db schema version: " + version);
            }
            this.connection = conn;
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
            throw new IOException("failed to initialize fishing db: " + this.dbFile, ex);
        }
    }

    public static String dayKey(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        ZonedDateTime zoned = instant.atZone(JST);
        LocalDate date = zoned.toLocalDate();
        if (zoned.toLocalTime().isBefore(DAY_ROLLOVER)) {
            date = date.minusDays(1);
        }
        return date.toString();
    }

    public static String dayKey(long epochMs) {
        return dayKey(Instant.ofEpochMilli(epochMs));
    }

    public Path dbFile() {
        return dbFile;
    }

    public synchronized boolean integrityCheck() {
        if (closed) {
            return false;
        }
        return integrityCheckConn(connection);
    }

    public synchronized String readSchemaMeta(String key) throws IOException {
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement("SELECT value FROM schema_meta WHERE key = ?")) {
                        ps.setString(1, key);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? rs.getString(1) : null;
                        }
                    }
                });
    }

    public synchronized CatchRecordResult recordCatchAndCompareRecord(
            UUID playerUuid,
            String playerName,
            String fishId,
            double sizeCm,
            double weightKg,
            long caughtAtMs)
            throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(fishId, "fishId");
        String safeName = playerName == null ? "" : playerName;
        String pStr = playerUuid.toString();

        return inWriteTransaction(
                conn -> {
                    boolean firstDiscovery = false;
                    boolean personalBest = false;
                    try (PreparedStatement sel =
                            conn.prepareStatement(
                                    "SELECT caught_count, best_size_cm FROM fish_dex WHERE player_uuid = ? AND fish_id = ?")) {
                        sel.setString(1, pStr);
                        sel.setString(2, fishId);
                        try (ResultSet rs = sel.executeQuery()) {
                            if (!rs.next()) {
                                firstDiscovery = true;
                                personalBest = true;
                                try (PreparedStatement ins =
                                        conn.prepareStatement(
                                                "INSERT INTO fish_dex(player_uuid, fish_id, caught_count, best_size_cm, best_weight_kg, first_caught_at, last_caught_at) VALUES (?, ?, 1, ?, ?, ?, ?)")) {
                                    ins.setString(1, pStr);
                                    ins.setString(2, fishId);
                                    ins.setDouble(3, sizeCm);
                                    ins.setDouble(4, weightKg);
                                    ins.setLong(5, caughtAtMs);
                                    ins.setLong(6, caughtAtMs);
                                    ins.executeUpdate();
                                }
                            } else {
                                double oldBest = rs.getDouble(2);
                                personalBest = sizeCm > oldBest;
                                try (PreparedStatement upd =
                                        conn.prepareStatement(
                                                "UPDATE fish_dex SET caught_count = caught_count + 1, best_size_cm = ?, best_weight_kg = ?, last_caught_at = ? WHERE player_uuid = ? AND fish_id = ?")) {
                                    if (personalBest) {
                                        upd.setDouble(1, sizeCm);
                                        upd.setDouble(2, weightKg);
                                    } else {
                                        upd.setDouble(1, oldBest);
                                        try (PreparedStatement selW =
                                                conn.prepareStatement(
                                                        "SELECT best_weight_kg FROM fish_dex WHERE player_uuid = ? AND fish_id = ?")) {
                                            selW.setString(1, pStr);
                                            selW.setString(2, fishId);
                                            try (ResultSet rsw = selW.executeQuery()) {
                                                upd.setDouble(2, rsw.next() ? rsw.getDouble(1) : weightKg);
                                            }
                                        }
                                    }
                                    upd.setLong(3, caughtAtMs);
                                    upd.setString(4, pStr);
                                    upd.setString(5, fishId);
                                    upd.executeUpdate();
                                }
                            }
                        }
                    }

                    boolean worldRecord = false;
                    Double previousRecord = null;
                    try (PreparedStatement selWr =
                            conn.prepareStatement("SELECT size_cm FROM world_records WHERE fish_id = ?")) {
                        selWr.setString(1, fishId);
                        try (ResultSet rs = selWr.executeQuery()) {
                            if (!rs.next()) {
                                worldRecord = true;
                                try (PreparedStatement insWr =
                                        conn.prepareStatement(
                                                "INSERT INTO world_records(fish_id, holder_uuid, holder_name, size_cm, weight_kg, caught_at) VALUES (?, ?, ?, ?, ?, ?)")) {
                                    insWr.setString(1, fishId);
                                    insWr.setString(2, pStr);
                                    insWr.setString(3, safeName);
                                    insWr.setDouble(4, sizeCm);
                                    insWr.setDouble(5, weightKg);
                                    insWr.setLong(6, caughtAtMs);
                                    insWr.executeUpdate();
                                }
                            } else {
                                double prev = rs.getDouble(1);
                                previousRecord = prev;
                                if (sizeCm > prev) {
                                    worldRecord = true;
                                    try (PreparedStatement updWr =
                                            conn.prepareStatement(
                                                    "UPDATE world_records SET holder_uuid = ?, holder_name = ?, size_cm = ?, weight_kg = ?, caught_at = ? WHERE fish_id = ?")) {
                                        updWr.setString(1, pStr);
                                        updWr.setString(2, safeName);
                                        updWr.setDouble(3, sizeCm);
                                        updWr.setDouble(4, weightKg);
                                        updWr.setLong(5, caughtAtMs);
                                        updWr.setString(6, fishId);
                                        updWr.executeUpdate();
                                    }
                                }
                            }
                        }
                    }

                    return new CatchRecordResult(firstDiscovery, personalBest, worldRecord, previousRecord);
                });
    }

    public synchronized Map<String, DexEntry> getPlayerDex(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(
                conn -> {
                    Map<String, DexEntry> map = new LinkedHashMap<>();
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT fish_id, caught_count, best_size_cm, best_weight_kg, first_caught_at, last_caught_at FROM fish_dex WHERE player_uuid = ?")) {
                        ps.setString(1, playerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                String fishId = rs.getString(1);
                                map.put(
                                        fishId,
                                        new DexEntry(
                                                fishId,
                                                rs.getInt(2),
                                                rs.getDouble(3),
                                                rs.getDouble(4),
                                                rs.getLong(5),
                                                rs.getLong(6)));
                            }
                        }
                    }
                    return map;
                });
    }

    public synchronized int countDiscoveredSpecies(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT COUNT(*) FROM fish_dex WHERE player_uuid = ?")) {
                        ps.setString(1, playerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? rs.getInt(1) : 0;
                        }
                    }
                });
    }

    public synchronized int countTotalCaught(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT COALESCE(SUM(caught_count), 0) FROM fish_dex WHERE player_uuid = ?")) {
                        ps.setString(1, playerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? rs.getInt(1) : 0;
                        }
                    }
                });
    }

    public synchronized Optional<WorldRecord> getWorldRecord(String fishId) throws IOException {
        Objects.requireNonNull(fishId, "fishId");
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT fish_id, holder_uuid, holder_name, size_cm, weight_kg, caught_at FROM world_records WHERE fish_id = ?")) {
                        ps.setString(1, fishId);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? Optional.of(readWorldRecord(rs)) : Optional.empty();
                        }
                    }
                });
    }

    public synchronized Map<String, WorldRecord> getAllWorldRecords() throws IOException {
        return inRead(
                conn -> {
                    Map<String, WorldRecord> map = new LinkedHashMap<>();
                    try (Statement st = conn.createStatement();
                            ResultSet rs =
                                    st.executeQuery(
                                            "SELECT fish_id, holder_uuid, holder_name, size_cm, weight_kg, caught_at FROM world_records")) {
                        while (rs.next()) {
                            WorldRecord rec = readWorldRecord(rs);
                            map.put(rec.fishId(), rec);
                        }
                    }
                    return map;
                });
    }

    public synchronized void insertDisplay(DisplayRecord display) throws IOException {
        Objects.requireNonNull(display, "display");
        inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT INTO fish_displays(id, owner_uuid, owner_name, kind, world, x, y, z, facing, fish_json, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                        ps.setString(1, display.id());
                        ps.setString(2, display.ownerUuid().toString());
                        ps.setString(3, display.ownerName());
                        ps.setString(4, display.kind().name());
                        ps.setString(5, display.world());
                        ps.setInt(6, display.x());
                        ps.setInt(7, display.y());
                        ps.setInt(8, display.z());
                        ps.setString(9, display.facing());
                        ps.setString(10, StoredFish.encodeList(display.fishList()));
                        ps.setLong(11, display.createdAtMs());
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    public synchronized boolean updateDisplayFishList(String displayId, List<StoredFish> fishList)
            throws IOException {
        Objects.requireNonNull(displayId, "displayId");
        return inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement("UPDATE fish_displays SET fish_json = ? WHERE id = ?")) {
                        ps.setString(1, StoredFish.encodeList(fishList));
                        ps.setString(2, displayId);
                        return ps.executeUpdate() > 0;
                    }
                });
    }

    public synchronized boolean deleteDisplay(String displayId) throws IOException {
        Objects.requireNonNull(displayId, "displayId");
        return inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement("DELETE FROM fish_displays WHERE id = ?")) {
                        ps.setString(1, displayId);
                        return ps.executeUpdate() > 0;
                    }
                });
    }

    public synchronized Optional<DisplayRecord> getDisplay(String displayId) throws IOException {
        Objects.requireNonNull(displayId, "displayId");
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT id, owner_uuid, owner_name, kind, world, x, y, z, facing, fish_json, created_at FROM fish_displays WHERE id = ?")) {
                        ps.setString(1, displayId);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? Optional.of(readDisplay(rs)) : Optional.empty();
                        }
                    }
                });
    }

    public synchronized List<DisplayRecord> getDisplaysByOwner(UUID ownerUuid) throws IOException {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return inRead(
                conn -> {
                    List<DisplayRecord> out = new ArrayList<>();
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT id, owner_uuid, owner_name, kind, world, x, y, z, facing, fish_json, created_at FROM fish_displays WHERE owner_uuid = ? ORDER BY created_at ASC")) {
                        ps.setString(1, ownerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                out.add(readDisplay(rs));
                            }
                        }
                    }
                    return out;
                });
    }

    public synchronized int countDisplaysByOwner(UUID ownerUuid) throws IOException {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT COUNT(*) FROM fish_displays WHERE owner_uuid = ?")) {
                        ps.setString(1, ownerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? rs.getInt(1) : 0;
                        }
                    }
                });
    }

    public synchronized List<DisplayRecord> getDisplaysInWorld(String world) throws IOException {
        Objects.requireNonNull(world, "world");
        return inRead(
                conn -> {
                    List<DisplayRecord> out = new ArrayList<>();
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT id, owner_uuid, owner_name, kind, world, x, y, z, facing, fish_json, created_at FROM fish_displays WHERE world = ? ORDER BY created_at ASC")) {
                        ps.setString(1, world);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                out.add(readDisplay(rs));
                            }
                        }
                    }
                    return out;
                });
    }

    public synchronized List<DisplayRecord> getAllDisplays() throws IOException {
        return inRead(
                conn -> {
                    List<DisplayRecord> out = new ArrayList<>();
                    try (Statement st = conn.createStatement();
                            ResultSet rs =
                                    st.executeQuery(
                                            "SELECT id, owner_uuid, owner_name, kind, world, x, y, z, facing, fish_json, created_at FROM fish_displays ORDER BY created_at ASC")) {
                        while (rs.next()) {
                            out.add(readDisplay(rs));
                        }
                    }
                    return out;
                });
    }

    public synchronized long getDailySoldMinor(UUID playerUuid, String dayKey) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT sold_minor FROM player_daily_sell WHERE player_uuid = ? AND day_key = ?")) {
                        ps.setString(1, playerUuid.toString());
                        ps.setString(2, dayKey);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? rs.getLong(1) : 0L;
                        }
                    }
                });
    }

    public synchronized SellReservationResult reserveDailySell(
            UUID playerUuid, String dayKey, long amountMinor, long dailyLimitMinor) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        if (amountMinor <= 0L) {
            throw new IllegalArgumentException("amountMinor must be > 0");
        }
        String pStr = playerUuid.toString();
        return inWriteTransaction(
                conn -> {
                    long before = 0L;
                    try (PreparedStatement sel =
                            conn.prepareStatement(
                                    "SELECT sold_minor FROM player_daily_sell WHERE player_uuid = ? AND day_key = ?")) {
                        sel.setString(1, pStr);
                        sel.setString(2, dayKey);
                        try (ResultSet rs = sel.executeQuery()) {
                            if (rs.next()) {
                                before = rs.getLong(1);
                            }
                        }
                    }
                    long after;
                    try {
                        after = Math.addExact(before, amountMinor);
                    } catch (ArithmeticException ex) {
                        return new SellReservationResult(
                                false, before, before, Math.max(0L, dailyLimitMinor - before));
                    }
                    if (after > dailyLimitMinor) {
                        return new SellReservationResult(
                                false, before, before, Math.max(0L, dailyLimitMinor - before));
                    }
                    try (PreparedStatement up =
                            conn.prepareStatement(
                                    "INSERT INTO player_daily_sell(player_uuid, day_key, sold_minor) VALUES (?, ?, ?) "
                                            + "ON CONFLICT(player_uuid, day_key) DO UPDATE SET sold_minor = sold_minor + excluded.sold_minor")) {
                        up.setString(1, pStr);
                        up.setString(2, dayKey);
                        up.setLong(3, amountMinor);
                        up.executeUpdate();
                    }
                    return new SellReservationResult(
                            true, before, after, Math.max(0L, dailyLimitMinor - after));
                });
    }

    public synchronized void rollbackDailySell(UUID playerUuid, String dayKey, long amountMinor)
            throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        if (amountMinor <= 0L) {
            return;
        }
        inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "UPDATE player_daily_sell SET sold_minor = MAX(0, sold_minor - ?) WHERE player_uuid = ? AND day_key = ?")) {
                        ps.setLong(1, amountMinor);
                        ps.setString(2, playerUuid.toString());
                        ps.setString(3, dayKey);
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    public synchronized void resetDailySell(UUID playerUuid, String dayKey) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "DELETE FROM player_daily_sell WHERE player_uuid = ? AND day_key = ?")) {
                        ps.setString(1, playerUuid.toString());
                        ps.setString(2, dayKey);
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    public synchronized PlayerPrefs getPlayerPrefs(UUID playerUuid, boolean defaultMinigameEnabled)
            throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT minigame_enabled, classic_ui, title_unlocked, active_title FROM player_prefs WHERE player_uuid = ?")) {
                        ps.setString(1, playerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                return new PlayerPrefs(
                                        playerUuid, defaultMinigameEnabled, false, false, null);
                            }
                            return new PlayerPrefs(
                                    playerUuid,
                                    rs.getInt(1) != 0,
                                    rs.getInt(2) != 0,
                                    rs.getInt(3) != 0,
                                    rs.getString(4));
                        }
                    }
                });
    }

    public synchronized void upsertPlayerPrefs(PlayerPrefs prefs) throws IOException {
        Objects.requireNonNull(prefs, "prefs");
        inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT INTO player_prefs(player_uuid, minigame_enabled, classic_ui, title_unlocked, active_title) VALUES (?, ?, ?, ?, ?) "
                                            + "ON CONFLICT(player_uuid) DO UPDATE SET minigame_enabled = excluded.minigame_enabled, "
                                            + "classic_ui = excluded.classic_ui, title_unlocked = excluded.title_unlocked, active_title = excluded.active_title")) {
                        ps.setString(1, prefs.playerUuid().toString());
                        ps.setInt(2, prefs.minigameEnabled() ? 1 : 0);
                        ps.setInt(3, prefs.classicUi() ? 1 : 0);
                        ps.setInt(4, prefs.titleUnlocked() ? 1 : 0);
                        ps.setString(5, prefs.activeTitle());
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    public synchronized boolean claimMilestone(UUID playerUuid, int milestoneCount, long claimedAtMs)
            throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT OR IGNORE INTO dex_milestones(player_uuid, milestone_count, claimed_at) VALUES (?, ?, ?)")) {
                        ps.setString(1, playerUuid.toString());
                        ps.setInt(2, milestoneCount);
                        ps.setLong(3, claimedAtMs);
                        return ps.executeUpdate() == 1;
                    }
                });
    }

    public synchronized void unclaimMilestone(UUID playerUuid, int milestoneCount) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "DELETE FROM dex_milestones WHERE player_uuid = ? AND milestone_count = ?")) {
                        ps.setString(1, playerUuid.toString());
                        ps.setInt(2, milestoneCount);
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    public synchronized Set<Integer> getClaimedMilestones(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(
                conn -> {
                    Set<Integer> out = new LinkedHashSet<>();
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT milestone_count FROM dex_milestones WHERE player_uuid = ? ORDER BY milestone_count ASC")) {
                        ps.setString(1, playerUuid.toString());
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                out.add(rs.getInt(1));
                            }
                        }
                    }
                    return out;
                });
    }

    public synchronized long insertTourneyHistory(
            long startedAtMs,
            long endedAtMs,
            String mode,
            String targetFishId,
            UUID winnerUuid,
            String winnerName,
            double winnerScore,
            int participantsCount)
            throws IOException {
        Objects.requireNonNull(mode, "mode");
        return inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT INTO tourney_history(started_at, ended_at, mode, target_fish_id, winner_uuid, winner_name, winner_score, participants_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                                    Statement.RETURN_GENERATED_KEYS)) {
                        ps.setLong(1, startedAtMs);
                        ps.setLong(2, endedAtMs);
                        ps.setString(3, mode);
                        ps.setString(4, targetFishId);
                        ps.setString(5, winnerUuid == null ? null : winnerUuid.toString());
                        ps.setString(6, winnerName);
                        ps.setDouble(7, winnerScore);
                        ps.setInt(8, participantsCount);
                        ps.executeUpdate();
                        try (ResultSet keys = ps.getGeneratedKeys()) {
                            return keys.next() ? keys.getLong(1) : 0L;
                        }
                    }
                });
    }

    public synchronized List<TourneyRecord> listRecentTourneys(int limit) throws IOException {
        int bounded = Math.max(1, Math.min(100, limit));
        return inRead(
                conn -> {
                    List<TourneyRecord> out = new ArrayList<>();
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT id, started_at, ended_at, mode, target_fish_id, winner_uuid, winner_name, winner_score, participants_count FROM tourney_history ORDER BY ended_at DESC, id DESC LIMIT ?")) {
                        ps.setInt(1, bounded);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                String wUuid = rs.getString(6);
                                out.add(
                                        new TourneyRecord(
                                                rs.getLong(1),
                                                rs.getLong(2),
                                                rs.getLong(3),
                                                rs.getString(4),
                                                rs.getString(5),
                                                wUuid == null || wUuid.isBlank() ? null : UUID.fromString(wUuid),
                                                rs.getString(7),
                                                rs.getDouble(8),
                                                rs.getInt(9)));
                            }
                        }
                    }
                    return out;
                });
    }

    public static String encodeSellAuditItems(List<SellAuditItem> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(items.size() * 180);
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            SellAuditItem item = items.get(i);
            if (item == null) {
                sb.append("null");
                continue;
            }
            sb.append('{');
            appendSellAuditStringField(sb, "fishId", item.fishId());
            sb.append(',');
            appendSellAuditStringField(sb, "jaName", item.jaName());
            sb.append(',');
            appendSellAuditStringField(
                    sb, "catcherUuid", item.catcherUuid() == null ? null : item.catcherUuid().toString());
            sb.append(',');
            appendSellAuditNumberField(sb, "amount", Integer.toString(item.amount()));
            sb.append(',');
            appendSellAuditNumberField(
                    sb, "sizeCm", Double.isFinite(item.sizeCm()) ? Double.toString(item.sizeCm()) : "0.0");
            sb.append(',');
            appendSellAuditBooleanField(sb, "minigameBonus", item.minigameBonus());
            sb.append(',');
            appendSellAuditNumberField(sb, "baseUnitCoins", Long.toString(item.baseUnitCoins()));
            sb.append(',');
            appendSellAuditNumberField(sb, "bonusUnitCoins", Long.toString(item.bonusUnitCoins()));
            sb.append(',');
            appendSellAuditNumberField(sb, "unitSellCoins", Long.toString(item.unitSellCoins()));
            sb.append(',');
            appendSellAuditBooleanField(sb, "selfCaught", item.selfCaught());
            sb.append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    public synchronized void insertSellAudit(SellAuditRecord record) throws IOException {
        Objects.requireNonNull(record, "record");
        inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT INTO fish_sell_audit(sale_id, player_uuid, player_name, day_key, mode, status, total_base_coins, bonus_bps, total_bonus_coins, total_coins, reserved_minor, operation_id, error_code, items_json, created_at_ms, updated_at_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                        ps.setString(1, record.saleId());
                        ps.setString(2, record.playerUuid().toString());
                        ps.setString(3, record.playerName());
                        ps.setString(4, record.dayKey());
                        ps.setString(5, record.mode());
                        ps.setString(6, record.status());
                        ps.setLong(7, record.totalBaseCoins());
                        ps.setInt(8, record.bonusBps());
                        ps.setLong(9, record.totalBonusCoins());
                        ps.setLong(10, record.totalCoins());
                        ps.setLong(11, record.reservedMinor());
                        ps.setString(12, record.operationId());
                        ps.setString(13, record.errorCode());
                        ps.setString(14, record.itemsJson());
                        ps.setLong(15, record.createdAtMs());
                        ps.setLong(16, record.updatedAtMs());
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    public synchronized void updateSellAuditOutcome(
            String saleId, String status, String operationId, String errorCode, long updatedAtMs)
            throws IOException {
        Objects.requireNonNull(saleId, "saleId");
        inWriteTransaction(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "UPDATE fish_sell_audit SET status = ?, operation_id = ?, error_code = ?, updated_at_ms = ? WHERE sale_id = ?")) {
                        ps.setString(1, status);
                        ps.setString(2, operationId);
                        ps.setString(3, errorCode);
                        ps.setLong(4, updatedAtMs);
                        ps.setString(5, saleId);
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    public synchronized Optional<SellAuditRecord> getSellAudit(String saleId) throws IOException {
        Objects.requireNonNull(saleId, "saleId");
        return inRead(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT sale_id, player_uuid, player_name, day_key, mode, status, total_base_coins, bonus_bps, total_bonus_coins, total_coins, reserved_minor, operation_id, error_code, items_json, created_at_ms, updated_at_ms FROM fish_sell_audit WHERE sale_id = ?")) {
                        ps.setString(1, saleId);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? Optional.of(readSellAudit(rs)) : Optional.empty();
                        }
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
            throw new IOException("failed to close fishing db", ex);
        }
    }

    private static WorldRecord readWorldRecord(ResultSet rs) throws SQLException {
        return new WorldRecord(
                rs.getString(1),
                UUID.fromString(rs.getString(2)),
                rs.getString(3),
                rs.getDouble(4),
                rs.getDouble(5),
                rs.getLong(6));
    }

    private static SellAuditRecord readSellAudit(ResultSet rs) throws SQLException {
        return new SellAuditRecord(
                rs.getString(1),
                UUID.fromString(rs.getString(2)),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6),
                rs.getLong(7),
                rs.getInt(8),
                rs.getLong(9),
                rs.getLong(10),
                rs.getLong(11),
                rs.getString(12),
                rs.getString(13),
                rs.getString(14),
                rs.getLong(15),
                rs.getLong(16));
    }

    private static void appendSellAuditStringField(StringBuilder sb, String key, String value) {
        appendSellAuditJsonString(sb, key);
        sb.append(':');
        if (value == null) {
            sb.append("null");
        } else {
            appendSellAuditJsonString(sb, value);
        }
    }

    private static void appendSellAuditNumberField(StringBuilder sb, String key, String numericLiteral) {
        appendSellAuditJsonString(sb, key);
        sb.append(':').append(numericLiteral);
    }

    private static void appendSellAuditBooleanField(StringBuilder sb, String key, boolean value) {
        appendSellAuditJsonString(sb, key);
        sb.append(':').append(value);
    }

    private static void appendSellAuditJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static DisplayRecord readDisplay(ResultSet rs) throws SQLException {
        String kindRaw = rs.getString(4);
        DisplayKitKind kind =
                DisplayKitKind.fromId(kindRaw)
                        .orElseThrow(() -> new SQLException("Invalid display kind: " + kindRaw));
        return new DisplayRecord(
                rs.getString(1),
                UUID.fromString(rs.getString(2)),
                rs.getString(3),
                kind,
                rs.getString(5),
                rs.getInt(6),
                rs.getInt(7),
                rs.getInt(8),
                rs.getString(9),
                StoredFish.decodeList(rs.getString(10)),
                rs.getLong(11));
    }

    private <T> T inWriteTransaction(SqlWork<T> work) throws IOException {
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

    private <T> T inRead(SqlWork<T> work) throws IOException {
        ensureOpen();
        try {
            return work.run(connection);
        } catch (SQLException | RuntimeException ex) {
            throw new IOException("sqlite read failed", ex);
        }
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("fishing db is closed");
        }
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

    private static void migrateV1ToV2(Connection conn) throws SQLException {
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                st.execute(
                        "CREATE TABLE IF NOT EXISTS schema_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
                st.execute(SELL_AUDIT_DDL);
                st.execute(SELL_AUDIT_INDEX_DDL);
                st.execute(
                        "INSERT OR REPLACE INTO schema_meta(key, value) VALUES ('schema_version', '" + SCHEMA_VERSION + "')");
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

    private static void ensureSellAuditTable(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(SELL_AUDIT_DDL);
            st.execute(SELL_AUDIT_INDEX_DDL);
        }
    }

    private static void createSchema(Connection conn) throws SQLException {
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String ddl : SCHEMA_DDL) {
                    st.execute(ddl);
                }
                st.execute(
                        "INSERT OR REPLACE INTO schema_meta(key, value) VALUES ('schema_version', '" + SCHEMA_VERSION + "')");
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

    static void deleteDbFiles(Path dbFile) {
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
