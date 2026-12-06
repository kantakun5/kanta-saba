package dev.fugu.cooking.db;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.core.CookingRank;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * Thread-safe SQLite store ({@code plugins/FuguCooking/cooking.db}) enforcing WAL,
 * {@code synchronous=FULL}, {@code foreign_keys=ON}, and startup {@code integrity_check}.
 */
public final class CookingDatabase implements AutoCloseable {
    public record DexEntry(
            String playerUuid, String dishId, int bestStars, int cookCount, long firstCookedAtMs) {}

    public record ProfileRow(
            String playerUuid,
            long xp,
            int rankLevel,
            boolean minigameEnabled,
            Set<String> claimedMilestones,
            String title,
            String dailyBonusDay,
            long updatedAtMs) {

        public boolean hasClaimedMilestone(String milestoneId) {
            return claimedMilestones != null && claimedMilestones.contains(milestoneId);
        }
    }

    public record PlacedFeastRow(
            String id,
            String world,
            int x,
            int y,
            int z,
            float yaw,
            String ownerUuid,
            String ownerName,
            String dishId,
            String displayName,
            int stars,
            int servingsLeft,
            int maxServings,
            String vesselKey,
            String fishCredit,
            String fishHabitat,
            String aiComboHash,
            List<String> eaters,
            long placedAtMs,
            List<BuffSpec> buffs,
            boolean satiety,
            boolean bizarre,
            String aiComment) {

        public PlacedFeastRow {
            buffs = buffs == null ? List.of() : List.copyOf(buffs);
            aiComment = Objects.requireNonNullElse(aiComment, "");
        }

        public PlacedFeastRow(
                String id,
                String world,
                int x,
                int y,
                int z,
                float yaw,
                String ownerUuid,
                String ownerName,
                String dishId,
                String displayName,
                int stars,
                int servingsLeft,
                int maxServings,
                String vesselKey,
                String fishCredit,
                String fishHabitat,
                String aiComboHash,
                List<String> eaters,
                long placedAtMs) {
            this(
                    id,
                    world,
                    x,
                    y,
                    z,
                    yaw,
                    ownerUuid,
                    ownerName,
                    dishId,
                    displayName,
                    stars,
                    servingsLeft,
                    maxServings,
                    vesselKey,
                    fishCredit,
                    fishHabitat,
                    aiComboHash,
                    eaters,
                    placedAtMs,
                    List.of(),
                    false,
                    false,
                    "");
        }
    }

    public record PendingDeliveryRow(
            String id,
            String playerUuid,
            String itemKind,
            String itemId,
            int amount,
            long coinsPaid,
            long createdAtMs) {}

    public record PlacedSkilletRow(
            String id, String world, int x, int y, int z, float yaw, String ownerUuid, long placedAtMs) {}

    public record PlantedCropRow(
            String id,
            String world,
            int x,
            int y,
            int z,
            String cropType,
            int stage,
            String ownerUuid,
            long plantedAtMs,
            long nextGrowAtMs) {}

    public record AiDailyUsageRow(String playerUuid, String dayKey, int count, long lastUsedMs) {}

    public enum QuotaDenyReason {
        NONE,
        COOLDOWN,
        DAILY_LIMIT
    }

    public record QuotaCheckResult(
            boolean allowed, QuotaDenyReason denyReason, int countToday, int remainingToday, long retryAfterMs) {}

    private static final String[] DDL = {
        """
        CREATE TABLE IF NOT EXISTS cook_dex(
          player_uuid TEXT NOT NULL,
          dish_id TEXT NOT NULL,
          best_stars INTEGER NOT NULL,
          cook_count INTEGER NOT NULL,
          first_cooked_at INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, dish_id))
        """,
        """
        CREATE TABLE IF NOT EXISTS cook_profile(
          player_uuid TEXT PRIMARY KEY,
          xp INTEGER NOT NULL,
          rank_level INTEGER NOT NULL,
          minigame_enabled INTEGER NOT NULL,
          claimed_milestones TEXT NOT NULL,
          title TEXT NOT NULL,
          daily_bonus_day TEXT NOT NULL,
          updated_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS placed_feasts(
          id TEXT PRIMARY KEY,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          yaw REAL NOT NULL,
          owner_uuid TEXT NOT NULL,
          owner_name TEXT NOT NULL,
          dish_id TEXT NOT NULL,
          display_name TEXT NOT NULL,
          stars INTEGER NOT NULL,
          servings_left INTEGER NOT NULL,
          max_servings INTEGER NOT NULL,
          vessel_key TEXT NOT NULL,
          fish_credit TEXT NOT NULL,
          fish_habitat TEXT NOT NULL,
          ai_combo_hash TEXT NOT NULL,
          eaters_json TEXT NOT NULL,
          placed_at INTEGER NOT NULL,
          buffs_json TEXT NOT NULL DEFAULT '[]',
          satiety INTEGER NOT NULL DEFAULT 0,
          bizarre INTEGER NOT NULL DEFAULT 0,
          ai_comment TEXT NOT NULL DEFAULT '')
        """,
        """
        CREATE TABLE IF NOT EXISTS pending_deliveries(
          id TEXT PRIMARY KEY,
          player_uuid TEXT NOT NULL,
          item_kind TEXT NOT NULL,
          item_id TEXT NOT NULL,
          amount INTEGER NOT NULL,
          coins_paid INTEGER NOT NULL,
          created_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS placed_skillets(
          id TEXT PRIMARY KEY,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          yaw REAL NOT NULL,
          owner_uuid TEXT NOT NULL,
          placed_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS planted_crops(
          id TEXT PRIMARY KEY,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          crop_type TEXT NOT NULL,
          stage INTEGER NOT NULL,
          owner_uuid TEXT NOT NULL,
          planted_at INTEGER NOT NULL,
          next_grow_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS ai_recipes(
          combo_hash TEXT PRIMARY KEY,
          station TEXT NOT NULL,
          ingredients_json TEXT NOT NULL,
          display_name TEXT NOT NULL,
          comment TEXT NOT NULL,
          synergy INTEGER NOT NULL,
          vessel TEXT NOT NULL,
          bizarre INTEGER NOT NULL,
          buffs_json TEXT NOT NULL,
          discoverer_uuid TEXT NOT NULL,
          discoverer_name TEXT NOT NULL,
          times_cooked INTEGER NOT NULL,
          created_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS ai_daily_usage(
          player_uuid TEXT NOT NULL,
          day_key TEXT NOT NULL,
          count INTEGER NOT NULL,
          last_used_ms INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, day_key))
        """,
        "CREATE INDEX IF NOT EXISTS idx_feasts_owner ON placed_feasts(owner_uuid)",
        "CREATE INDEX IF NOT EXISTS idx_feasts_world ON placed_feasts(world, x, y, z)",
        "CREATE INDEX IF NOT EXISTS idx_skillets_owner ON placed_skillets(owner_uuid)",
        "CREATE INDEX IF NOT EXISTS idx_skillets_world ON placed_skillets(world, x, y, z)",
        "CREATE INDEX IF NOT EXISTS idx_crops_owner ON planted_crops(owner_uuid)",
        "CREATE INDEX IF NOT EXISTS idx_crops_world ON planted_crops(world, x, y, z)",
        "CREATE INDEX IF NOT EXISTS idx_crops_due ON planted_crops(next_grow_at)",
        "CREATE INDEX IF NOT EXISTS idx_ai_recipes_created ON ai_recipes(created_at DESC)",
        "CREATE INDEX IF NOT EXISTS idx_pending_deliveries_player ON pending_deliveries(player_uuid, created_at ASC)"
    };

    private final Path dbFile;
    private final Connection connection;
    private boolean closed;

    public CookingDatabase(Path dbFile) throws IOException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        boolean existedBefore = Files.exists(this.dbFile);
        if (existedBefore) {
            if (Files.isDirectory(this.dbFile)) {
                throw new IOException("cooking db path is a directory: " + this.dbFile);
            }
            if (Files.size(this.dbFile) == 0L) {
                throw new IOException("cooking db file is empty: " + this.dbFile);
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
            throw new IOException("failed to open cooking db: " + this.dbFile, ex);
        }

        try {
            configurePragmas(conn);
            if (!integrityCheckConn(conn)) {
                throw new IOException("cooking db integrity check failed: " + this.dbFile);
            }
            try (Statement st = conn.createStatement()) {
                for (String sql : DDL) {
                    st.execute(sql);
                }
            }
            migratePlacedFeastsColumns(conn);
            this.connection = conn;
        } catch (IOException ex) {
            closeQuietly(conn);
            throw ex;
        } catch (SQLException | RuntimeException ex) {
            closeQuietly(conn);
            throw new IOException("failed to initialize cooking db: " + this.dbFile, ex);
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

    private static void migratePlacedFeastsColumns(Connection conn) throws SQLException {
        Set<String> cols = new LinkedHashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(placed_feasts)")) {
            while (rs.next()) {
                String name = rs.getString("name");
                if (name != null) {
                    cols.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        try (Statement st = conn.createStatement()) {
            if (!cols.contains("buffs_json")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN buffs_json TEXT NOT NULL DEFAULT '[]'");
            }
            if (!cols.contains("satiety")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN satiety INTEGER NOT NULL DEFAULT 0");
            }
            if (!cols.contains("bizarre")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN bizarre INTEGER NOT NULL DEFAULT 0");
            }
            if (!cols.contains("ai_comment")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN ai_comment TEXT NOT NULL DEFAULT ''");
            }
        }
    }

    private static boolean integrityCheckConn(Connection conn) {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            if (!rs.next()) {
                return false;
            }
            return "ok".equalsIgnoreCase(rs.getString(1));
        } catch (SQLException ex) {
            return false;
        }
    }

    public Path dbFile() {
        return dbFile;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    public synchronized boolean integrityCheck() {
        if (closed) {
            return false;
        }
        return integrityCheckConn(connection);
    }

    public synchronized String journalMode() throws SQLException {
        ensureOpen();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
            return rs.next() ? rs.getString(1) : "";
        }
    }

    // =========================================================================
    // 1. cook_dex
    // =========================================================================

    public synchronized DexEntry recordCook(
            UUID playerUuid, String dishId, int stars, long nowMs) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dishId, "dishId");
        int clampedStars = Math.max(1, Math.min(3, stars));
        String p = playerUuid.toString();
        String upsert = """
                INSERT INTO cook_dex(player_uuid, dish_id, best_stars, cook_count, first_cooked_at)
                VALUES(?, ?, ?, 1, ?)
                ON CONFLICT(player_uuid, dish_id) DO UPDATE SET
                  best_stars = MAX(cook_dex.best_stars, excluded.best_stars),
                  cook_count = cook_dex.cook_count + 1
                """;
        try (PreparedStatement ps = connection.prepareStatement(upsert)) {
            ps.setString(1, p);
            ps.setString(2, dishId);
            ps.setInt(3, clampedStars);
            ps.setLong(4, nowMs);
            ps.executeUpdate();
        }
        return getDexEntry(playerUuid, dishId).orElseThrow();
    }

    public synchronized Optional<DexEntry> getDexEntry(UUID playerUuid, String dishId) throws SQLException {
        ensureOpen();
        String sql = "SELECT player_uuid, dish_id, best_stars, cook_count, first_cooked_at "
                + "FROM cook_dex WHERE player_uuid = ? AND dish_id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, dishId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(readDexEntry(rs));
                }
                return Optional.empty();
            }
        }
    }

    public synchronized List<DexEntry> listDexEntries(UUID playerUuid) throws SQLException {
        ensureOpen();
        String sql = "SELECT player_uuid, dish_id, best_stars, cook_count, first_cooked_at "
                + "FROM cook_dex WHERE player_uuid = ? ORDER BY first_cooked_at ASC";
        List<DexEntry> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readDexEntry(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countStandardDishesCooked(UUID playerUuid, Set<String> standardIds)
            throws SQLException {
        int count = 0;
        for (DexEntry entry : listDexEntries(playerUuid)) {
            if (standardIds.contains(entry.dishId())) {
                count++;
            }
        }
        return count;
    }

    public synchronized int countStandardDishesThreeStar(UUID playerUuid, Set<String> standardIds)
            throws SQLException {
        int count = 0;
        for (DexEntry entry : listDexEntries(playerUuid)) {
            if (entry.bestStars() >= 3 && standardIds.contains(entry.dishId())) {
                count++;
            }
        }
        return count;
    }

    private static DexEntry readDexEntry(ResultSet rs) throws SQLException {
        return new DexEntry(
                rs.getString("player_uuid"),
                rs.getString("dish_id"),
                rs.getInt("best_stars"),
                rs.getInt("cook_count"),
                rs.getLong("first_cooked_at"));
    }

    // =========================================================================
    // 2. cook_profile
    // =========================================================================

    public synchronized ProfileRow getOrCreateProfile(UUID playerUuid, long nowMs) throws SQLException {
        ensureOpen();
        String p = playerUuid.toString();
        Optional<ProfileRow> existing = findProfile(p);
        if (existing.isPresent()) {
            return existing.get();
        }
        String sql = """
                INSERT OR IGNORE INTO cook_profile(
                  player_uuid, xp, rank_level, minigame_enabled, claimed_milestones, title, daily_bonus_day, updated_at)
                VALUES(?, 0, 1, 1, '', '', '', ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, p);
            ps.setLong(2, nowMs);
            ps.executeUpdate();
        }
        return findProfile(p).orElseThrow();
    }

    public synchronized ProfileRow addXpAndUpdateRank(UUID playerUuid, long xpDelta, long nowMs)
            throws SQLException {
        ProfileRow current = getOrCreateProfile(playerUuid, nowMs);
        long nextXp = Math.max(0L, current.xp() + Math.max(0L, xpDelta));
        int nextRank = CookingRank.forXp(nextXp).level();
        String sql = "UPDATE cook_profile SET xp = ?, rank_level = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, nextXp);
            ps.setInt(2, nextRank);
            ps.setLong(3, nowMs);
            ps.setString(4, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized ProfileRow setRankLevel(UUID playerUuid, int rankLevel, long nowMs) throws SQLException {
        CookingRank rank = CookingRank.forLevel(rankLevel);
        getOrCreateProfile(playerUuid, nowMs);
        String sql = "UPDATE cook_profile SET xp = ?, rank_level = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, rank.requiredXp());
            ps.setInt(2, rank.level());
            ps.setLong(3, nowMs);
            ps.setString(4, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized ProfileRow setMinigameEnabled(UUID playerUuid, boolean enabled, long nowMs)
            throws SQLException {
        getOrCreateProfile(playerUuid, nowMs);
        String sql = "UPDATE cook_profile SET minigame_enabled = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, enabled ? 1 : 0);
            ps.setLong(2, nowMs);
            ps.setString(3, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized ProfileRow markMilestoneClaimed(
            UUID playerUuid, String milestoneId, String optionalTitle, long nowMs) throws SQLException {
        ProfileRow current = getOrCreateProfile(playerUuid, nowMs);
        Set<String> merged = new LinkedHashSet<>(current.claimedMilestones());
        if (milestoneId != null && !milestoneId.isBlank()) {
            merged.add(milestoneId.strip());
        }
        String nextTitle = (optionalTitle != null && !optionalTitle.isBlank())
                ? optionalTitle.strip()
                : current.title();
        String sql = "UPDATE cook_profile SET claimed_milestones = ?, title = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, String.join(",", merged));
            ps.setString(2, nextTitle);
            ps.setLong(3, nowMs);
            ps.setString(4, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized ProfileRow setTitle(UUID playerUuid, String title, long nowMs) throws SQLException {
        getOrCreateProfile(playerUuid, nowMs);
        String sql = "UPDATE cook_profile SET title = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, title == null ? "" : title.strip());
            ps.setLong(2, nowMs);
            ps.setString(3, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized boolean tryClaimDailyBonusDay(UUID playerUuid, String dayKey, long nowMs)
            throws SQLException {
        ProfileRow current = getOrCreateProfile(playerUuid, nowMs);
        if (dayKey.equals(current.dailyBonusDay())) {
            return false;
        }
        String sql = "UPDATE cook_profile SET daily_bonus_day = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, dayKey);
            ps.setLong(2, nowMs);
            ps.setString(3, playerUuid.toString());
            ps.executeUpdate();
        }
        return true;
    }

    private Optional<ProfileRow> findProfile(String playerUuid) throws SQLException {
        String sql = "SELECT player_uuid, xp, rank_level, minigame_enabled, claimed_milestones, "
                + "title, daily_bonus_day, updated_at FROM cook_profile WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new ProfileRow(
                        rs.getString("player_uuid"),
                        rs.getLong("xp"),
                        rs.getInt("rank_level"),
                        rs.getInt("minigame_enabled") != 0,
                        parseCsvSet(rs.getString("claimed_milestones")),
                        rs.getString("title"),
                        rs.getString("daily_bonus_day"),
                        rs.getLong("updated_at")));
            }
        }
    }

    // =========================================================================
    // 3. placed_feasts
    // =========================================================================

    public synchronized void insertFeast(PlacedFeastRow row) throws SQLException {
        ensureOpen();
        String sql = """
                INSERT INTO placed_feasts(
                  id, world, x, y, z, yaw, owner_uuid, owner_name, dish_id, display_name,
                  stars, servings_left, max_servings, vessel_key, fish_credit, fish_habitat,
                  ai_combo_hash, eaters_json, placed_at, buffs_json, satiety, bizarre, ai_comment)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.world());
            ps.setInt(3, row.x());
            ps.setInt(4, row.y());
            ps.setInt(5, row.z());
            ps.setFloat(6, row.yaw());
            ps.setString(7, row.ownerUuid());
            ps.setString(8, row.ownerName());
            ps.setString(9, row.dishId());
            ps.setString(10, row.displayName());
            ps.setInt(11, row.stars());
            ps.setInt(12, row.servingsLeft());
            ps.setInt(13, row.maxServings());
            ps.setString(14, row.vesselKey());
            ps.setString(15, row.fishCredit());
            ps.setString(16, row.fishHabitat());
            ps.setString(17, row.aiComboHash());
            ps.setString(18, encodeStringList(row.eaters()));
            ps.setLong(19, row.placedAtMs());
            ps.setString(20, encodeBuffs(row.buffs()));
            ps.setInt(21, row.satiety() ? 1 : 0);
            ps.setInt(22, row.bizarre() ? 1 : 0);
            ps.setString(23, row.aiComment());
            ps.executeUpdate();
        }
    }

    public synchronized Optional<PlacedFeastRow> findFeast(String id) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_feasts WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readFeast(rs)) : Optional.empty();
            }
        }
    }

    public synchronized Optional<PlacedFeastRow> findFeastAt(String world, int x, int y, int z)
            throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_feasts WHERE world = ? AND x = ? AND y = ? AND z = ? LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, world);
            ps.setInt(2, x);
            ps.setInt(3, y);
            ps.setInt(4, z);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readFeast(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<PlacedFeastRow> listFeastsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_feasts WHERE owner_uuid = ? ORDER BY placed_at ASC";
        List<PlacedFeastRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readFeast(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<PlacedFeastRow> listAllFeasts() throws SQLException {
        ensureOpen();
        List<PlacedFeastRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM placed_feasts ORDER BY placed_at ASC")) {
            while (rs.next()) {
                out.add(readFeast(rs));
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countFeastsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        String sql = "SELECT COUNT(*) FROM placed_feasts WHERE owner_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized void updateFeastServings(String id, int servingsLeft, List<String> eaters)
            throws SQLException {
        ensureOpen();
        String sql = "UPDATE placed_feasts SET servings_left = ?, eaters_json = ? WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, Math.max(0, servingsLeft));
            ps.setString(2, encodeStringList(eaters));
            ps.setString(3, id);
            ps.executeUpdate();
        }
    }

    public synchronized boolean deleteFeast(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM placed_feasts WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    private static PlacedFeastRow readFeast(ResultSet rs) throws SQLException {
        return new PlacedFeastRow(
                rs.getString("id"),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                rs.getFloat("yaw"),
                rs.getString("owner_uuid"),
                rs.getString("owner_name"),
                rs.getString("dish_id"),
                rs.getString("display_name"),
                rs.getInt("stars"),
                rs.getInt("servings_left"),
                rs.getInt("max_servings"),
                rs.getString("vessel_key"),
                rs.getString("fish_credit"),
                rs.getString("fish_habitat"),
                rs.getString("ai_combo_hash"),
                decodeStringList(rs.getString("eaters_json")),
                rs.getLong("placed_at"),
                decodeBuffs(rs.getString("buffs_json")),
                rs.getInt("satiety") != 0,
                rs.getInt("bizarre") != 0,
                Objects.requireNonNullElse(rs.getString("ai_comment"), ""));
    }

    // =========================================================================
    // 4. placed_skillets
    // =========================================================================

    public synchronized void insertSkillet(PlacedSkilletRow row) throws SQLException {
        ensureOpen();
        String sql = """
                INSERT INTO placed_skillets(id, world, x, y, z, yaw, owner_uuid, placed_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.world());
            ps.setInt(3, row.x());
            ps.setInt(4, row.y());
            ps.setInt(5, row.z());
            ps.setFloat(6, row.yaw());
            ps.setString(7, row.ownerUuid());
            ps.setLong(8, row.placedAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized Optional<PlacedSkilletRow> findSkillet(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM placed_skillets WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readSkillet(rs)) : Optional.empty();
            }
        }
    }

    public synchronized Optional<PlacedSkilletRow> findSkilletAt(String world, int x, int y, int z)
            throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_skillets WHERE world = ? AND x = ? AND y = ? AND z = ? LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, world);
            ps.setInt(2, x);
            ps.setInt(3, y);
            ps.setInt(4, z);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readSkillet(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<PlacedSkilletRow> listAllSkillets() throws SQLException {
        ensureOpen();
        List<PlacedSkilletRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM placed_skillets ORDER BY placed_at ASC")) {
            while (rs.next()) {
                out.add(readSkillet(rs));
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countSkilletsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM placed_skillets WHERE owner_uuid = ?")) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized boolean deleteSkillet(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM placed_skillets WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    private static PlacedSkilletRow readSkillet(ResultSet rs) throws SQLException {
        return new PlacedSkilletRow(
                rs.getString("id"),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                rs.getFloat("yaw"),
                rs.getString("owner_uuid"),
                rs.getLong("placed_at"));
    }

    // =========================================================================
    // 5. planted_crops
    // =========================================================================

    public synchronized void insertCrop(PlantedCropRow row) throws SQLException {
        ensureOpen();
        String sql = """
                INSERT INTO planted_crops(id, world, x, y, z, crop_type, stage, owner_uuid, planted_at, next_grow_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.world());
            ps.setInt(3, row.x());
            ps.setInt(4, row.y());
            ps.setInt(5, row.z());
            ps.setString(6, row.cropType());
            ps.setInt(7, row.stage());
            ps.setString(8, row.ownerUuid());
            ps.setLong(9, row.plantedAtMs());
            ps.setLong(10, row.nextGrowAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized Optional<PlantedCropRow> findCrop(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM planted_crops WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readCrop(rs)) : Optional.empty();
            }
        }
    }

    public synchronized Optional<PlantedCropRow> findCropAt(String world, int x, int y, int z)
            throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM planted_crops WHERE world = ? AND x = ? AND y = ? AND z = ? LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, world);
            ps.setInt(2, x);
            ps.setInt(3, y);
            ps.setInt(4, z);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readCrop(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<PlantedCropRow> listAllCrops() throws SQLException {
        ensureOpen();
        List<PlantedCropRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM planted_crops ORDER BY planted_at ASC")) {
            while (rs.next()) {
                out.add(readCrop(rs));
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<PlantedCropRow> listDueCrops(long nowMs) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM planted_crops WHERE stage < 3 AND next_grow_at <= ?";
        List<PlantedCropRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, nowMs);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readCrop(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countCropsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM planted_crops WHERE owner_uuid = ?")) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized void updateCropStage(String id, int stage, long nextGrowAtMs) throws SQLException {
        ensureOpen();
        String sql = "UPDATE planted_crops SET stage = ?, next_grow_at = ? WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, Math.max(0, Math.min(3, stage)));
            ps.setLong(2, nextGrowAtMs);
            ps.setString(3, id);
            ps.executeUpdate();
        }
    }

    public synchronized boolean deleteCrop(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM planted_crops WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    private static PlantedCropRow readCrop(ResultSet rs) throws SQLException {
        return new PlantedCropRow(
                rs.getString("id"),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                rs.getString("crop_type"),
                rs.getInt("stage"),
                rs.getString("owner_uuid"),
                rs.getLong("planted_at"),
                rs.getLong("next_grow_at"));
    }

    // =========================================================================
    // 6. ai_recipes
    // =========================================================================

    public synchronized boolean insertAiRecipeIfAbsent(AiRecipeRecord record) throws SQLException {
        ensureOpen();
        String sql = """
                INSERT OR IGNORE INTO ai_recipes(
                  combo_hash, station, ingredients_json, display_name, comment, synergy,
                  vessel, bizarre, buffs_json, discoverer_uuid, discoverer_name, times_cooked, created_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, record.comboHash());
            ps.setString(2, record.station().name());
            ps.setString(3, encodeStringList(record.ingredientTokens()));
            ps.setString(4, record.displayName());
            ps.setString(5, record.comment());
            ps.setInt(6, record.synergy());
            ps.setString(7, record.vessel().id());
            ps.setInt(8, record.bizarre() ? 1 : 0);
            ps.setString(9, encodeBuffs(record.buffs()));
            ps.setString(10, record.discovererUuid());
            ps.setString(11, record.discovererName());
            ps.setInt(12, record.timesCooked());
            ps.setLong(13, record.createdAtMs());
            return ps.executeUpdate() > 0;
        }
    }

    public synchronized Optional<AiRecipeRecord> findAiRecipe(String comboHash) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM ai_recipes WHERE combo_hash = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, comboHash);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readAiRecipe(rs)) : Optional.empty();
            }
        }
    }

    public synchronized int incrementAiCookCount(String comboHash) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE ai_recipes SET times_cooked = times_cooked + 1 WHERE combo_hash = ?")) {
            ps.setString(1, comboHash);
            ps.executeUpdate();
        }
        return findAiRecipe(comboHash).map(AiRecipeRecord::timesCooked).orElse(1);
    }

    public synchronized List<AiRecipeRecord> listAiRecipes(int limit, int offset) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM ai_recipes ORDER BY created_at DESC LIMIT ? OFFSET ?";
        List<AiRecipeRecord> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            ps.setInt(2, Math.max(0, offset));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readAiRecipe(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countAiRecipes() throws SQLException {
        ensureOpen();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM ai_recipes")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static AiRecipeRecord readAiRecipe(ResultSet rs) throws SQLException {
        DishStation station = DishStation.CAULDRON;
        try {
            station = DishStation.valueOf(rs.getString("station").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
        }
        return new AiRecipeRecord(
                rs.getString("combo_hash"),
                station,
                decodeStringList(rs.getString("ingredients_json")),
                rs.getString("display_name"),
                rs.getString("comment"),
                rs.getInt("synergy"),
                AiVesselType.fromId(rs.getString("vessel")),
                rs.getInt("bizarre") != 0,
                decodeBuffs(rs.getString("buffs_json")),
                rs.getString("discoverer_uuid"),
                rs.getString("discoverer_name"),
                rs.getInt("times_cooked"),
                rs.getLong("created_at"),
                true,
                true);
    }

    // =========================================================================
    // 7. ai_daily_usage (atomic cooldown + daily cap)
    // =========================================================================

    public synchronized Optional<AiDailyUsageRow> getAiUsage(UUID playerUuid, String dayKey) throws SQLException {
        ensureOpen();
        String sql = "SELECT player_uuid, day_key, count, last_used_ms FROM ai_daily_usage "
                + "WHERE player_uuid = ? AND day_key = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new AiDailyUsageRow(
                        rs.getString("player_uuid"),
                        rs.getString("day_key"),
                        rs.getInt("count"),
                        rs.getLong("last_used_ms")));
            }
        }
    }

    public synchronized QuotaCheckResult tryConsumeAiQuota(
            UUID playerUuid, String dayKey, long nowMs, long cooldownMs, int dailyLimit) throws SQLException {
        ensureOpen();
        String p = playerUuid.toString();
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            int count = 0;
            long lastUsed = 0L;
            try (PreparedStatement sel = connection.prepareStatement(
                    "SELECT count, last_used_ms FROM ai_daily_usage WHERE player_uuid = ? AND day_key = ?")) {
                sel.setString(1, p);
                sel.setString(2, dayKey);
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        count = rs.getInt("count");
                        lastUsed = rs.getLong("last_used_ms");
                    }
                }
            }
            if (count >= dailyLimit) {
                connection.rollback();
                return new QuotaCheckResult(false, QuotaDenyReason.DAILY_LIMIT, count, 0, 0L);
            }
            long elapsed = nowMs - lastUsed;
            if (lastUsed > 0L && elapsed < cooldownMs) {
                long retry = Math.max(1L, cooldownMs - elapsed);
                connection.rollback();
                return new QuotaCheckResult(
                        false, QuotaDenyReason.COOLDOWN, count, Math.max(0, dailyLimit - count), retry);
            }
            int nextCount = count + 1;
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT INTO ai_daily_usage(player_uuid, day_key, count, last_used_ms)
                    VALUES(?, ?, ?, ?)
                    ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                      count = excluded.count,
                      last_used_ms = excluded.last_used_ms
                    """)) {
                upsert.setString(1, p);
                upsert.setString(2, dayKey);
                upsert.setInt(3, nextCount);
                upsert.setLong(4, nowMs);
                upsert.executeUpdate();
            }
            connection.commit();
            return new QuotaCheckResult(
                    true, QuotaDenyReason.NONE, nextCount, Math.max(0, dailyLimit - nextCount), 0L);
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    // =========================================================================
    // 8. pending_deliveries (offline shop purchase durability)
    // =========================================================================

    public synchronized void insertPendingDelivery(PendingDeliveryRow row) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(row, "row");
        String sql = """
                INSERT OR IGNORE INTO pending_deliveries(id, player_uuid, item_kind, item_id, amount, coins_paid, created_at)
                VALUES(?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.playerUuid());
            ps.setString(3, row.itemKind());
            ps.setString(4, row.itemId());
            ps.setInt(5, Math.max(1, row.amount()));
            ps.setLong(6, Math.max(0L, row.coinsPaid()));
            ps.setLong(7, row.createdAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized List<PendingDeliveryRow> listPendingDeliveries(UUID playerUuid) throws SQLException {
        ensureOpen();
        String sql = "SELECT id, player_uuid, item_kind, item_id, amount, coins_paid, created_at "
                + "FROM pending_deliveries WHERE player_uuid = ? ORDER BY created_at ASC";
        List<PendingDeliveryRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new PendingDeliveryRow(
                            rs.getString("id"),
                            rs.getString("player_uuid"),
                            rs.getString("item_kind"),
                            rs.getString("item_id"),
                            rs.getInt("amount"),
                            rs.getLong("coins_paid"),
                            rs.getLong("created_at")));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized boolean deletePendingDelivery(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM pending_deliveries WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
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
            throw new IOException("failed to close cooking db", ex);
        }
    }

    private void ensureOpen() throws SQLException {
        if (closed) {
            throw new SQLException("cooking db is closed");
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException ignored) {
            }
        }
    }

    private static Set<String> parseCsvSet(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.strip();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    static String encodeStringList(List<String> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(escapeJson(items.get(i))).append('"');
        }
        return sb.append(']').toString();
    }

    static List<String> decodeStringList(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.strip())) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        String s = json.strip();
        int i = 0;
        while (i < s.length()) {
            if (s.charAt(i) == '"') {
                int[] nextIdx = new int[1];
                String parsed = readJsonString(s, i, nextIdx);
                out.add(parsed);
                i = nextIdx[0];
            } else {
                i++;
            }
        }
        return List.copyOf(out);
    }

    static String encodeBuffs(List<BuffSpec> buffs) {
        if (buffs == null || buffs.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < buffs.size(); i++) {
            BuffSpec b = buffs.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"t\":\"").append(escapeJson(b.effectType())).append("\",")
                    .append("\"a\":").append(b.amplifier()).append(',')
                    .append("\"d\":").append(b.durationSeconds()).append(',')
                    .append("\"s\":").append(b.satiety()).append('}');
        }
        return sb.append(']').toString();
    }

    static List<BuffSpec> decodeBuffs(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.strip())) {
            return List.of();
        }
        List<BuffSpec> out = new ArrayList<>();
        int idx = 0;
        while ((idx = json.indexOf('{', idx)) >= 0) {
            int end = json.indexOf('}', idx);
            if (end < 0) break;
            String obj = json.substring(idx + 1, end);
            String t = extractStringField(obj, "t");
            int a = extractIntField(obj, "a", 0);
            int d = extractIntField(obj, "d", 180);
            boolean s = extractBoolField(obj, "s");
            if (!t.isEmpty() || s) {
                out.add(new BuffSpec(t, a, d, s));
            }
            idx = end + 1;
        }
        return List.copyOf(out);
    }

    private static String extractStringField(String obj, String key) {
        String pat = "\"" + key + "\":\"";
        int p = obj.indexOf(pat);
        if (p < 0) return "";
        int[] nextIdx = new int[1];
        return readJsonString(obj, p + pat.length() - 1, nextIdx);
    }

    private static int extractIntField(String obj, String key, int def) {
        String pat = "\"" + key + "\":";
        int p = obj.indexOf(pat);
        if (p < 0) return def;
        int start = p + pat.length();
        int end = start;
        while (end < obj.length() && (Character.isDigit(obj.charAt(end)) || obj.charAt(end) == '-')) end++;
        try {
            return Integer.parseInt(obj.substring(start, end));
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private static boolean extractBoolField(String obj, String key) {
        String pat = "\"" + key + "\":";
        int p = obj.indexOf(pat);
        if (p < 0) return false;
        return obj.regionMatches(p + pat.length(), "true", 0, 4);
    }

    private static String readJsonString(String src, int openQuotePos, int[] nextPos) {
        StringBuilder sb = new StringBuilder();
        int i = openQuotePos + 1;
        while (i < src.length()) {
            char c = src.charAt(i++);
            if (c == '"') {
                nextPos[0] = i;
                return sb.toString();
            }
            if (c == '\\' && i < src.length()) {
                char esc = src.charAt(i++);
                switch (esc) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    default -> sb.append(esc);
                }
            } else {
                sb.append(c);
            }
        }
        nextPos[0] = src.length();
        return sb.toString();
    }

    private static String escapeJson(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
