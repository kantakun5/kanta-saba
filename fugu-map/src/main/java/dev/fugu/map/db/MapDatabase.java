package dev.fugu.map.db;

import dev.fugu.api.party.PartyService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * SQLite persistence for FuguMap (B-242 section 3.7, B-242b section 2.2).
 *
 * <p>A single JDBC connection is owned by a single-thread writer executor: every read and
 * write is serialized through that executor. Fire-and-forget writes are queued asynchronously
 * (failures are logged, never blocking the caller — in particular not the server main thread);
 * synchronous reads and value-returning writes block until their FIFO-queued task completes,
 * which guarantees read-your-writes consistency without ever touching the connection
 * concurrently. {@link #flush()} waits for all previously queued writes.
 * {@link #close()} drains the queue, runs {@code PRAGMA wal_checkpoint(TRUNCATE)} and closes
 * the connection. A database whose {@code schema_meta.version} exceeds
 * {@link #CURRENT_SCHEMA_VERSION} is rejected with {@link IllegalStateException} (Fail-Closed).
 */
public final class MapDatabase implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(MapDatabase.class.getName());

    public static final int CURRENT_SCHEMA_VERSION = 1;

    // ---- row records (section 2.2) ----

    public record PlayerProfileRow(
            UUID mcUuid, String mcName, String discordName, String skinUrl, String skinModel, long updatedAtMs) {
    }

    public record PersonalPinRow(
            UUID pinId,
            UUID ownerUuid,
            String world,
            double x,
            double y,
            double z,
            String name,
            String icon,
            String dyeColorId,
            long createdAtMs,
            long updatedAtMs) {
    }

    public record PartyPinRow(
            UUID pinId,
            UUID partyId,
            UUID ownerUuid,
            String world,
            double x,
            double y,
            double z,
            String label,
            String dyeColorId,
            long createdAtMs) {
    }

    public record DeathRecordRow(
            UUID deathId,
            UUID playerUuid,
            String world,
            double x,
            double y,
            double z,
            String cause,
            String state,
            UUID escrowId,
            Long escrowExpiresAtMs,
            int totalStacks,
            int remainingStacks,
            int remainingItems,
            int recoveredStacks,
            int lostStacks,
            String keyItemsJson,
            int despawnRemainingTicks,
            boolean chunkLoaded,
            long diedAtMs,
            long updatedAtMs) {
    }

    public record AdminEventRow(
            String eventId,
            String title,
            String description,
            String category,
            String world,
            double x,
            double y,
            double z,
            double radius,
            long startsAtMs,
            long expiresAtMs,
            String createdBy) {
    }

    public record DespawnSnapshot(int remainingTicks, boolean chunkLoaded, long updatedAtMs) {
    }

    private final Path dbPath;
    private final Connection connection;
    private final ExecutorService writer;
    private volatile boolean closed;

    public MapDatabase(Path dbPath) {
        this.dbPath = Objects.requireNonNull(dbPath, "dbPath");
        try {
            Path parent = dbPath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException e) {
            throw new RuntimeException("failed to create map database directory for " + dbPath, e);
        }
        Connection conn;
        try {
            Class.forName("org.sqlite.JDBC");
            conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
        } catch (ClassNotFoundException | SQLException e) {
            throw new RuntimeException("failed to open map database at " + dbPath, e);
        }
        try {
            initializeSchema(conn);
        } catch (SQLException e) {
            closeQuietly(conn);
            throw new RuntimeException("failed to initialize map database at " + dbPath, e);
        } catch (RuntimeException e) {
            closeQuietly(conn);
            throw e;
        }
        this.connection = conn;
        this.writer = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "fugu-map-db-writer");
            thread.setDaemon(true);
            return thread;
        });
    }

    // ---- schema ----

    private void initializeSchema(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            // Order fixed by the design memo: busy_timeout -> WAL -> synchronous -> foreign_keys.
            st.execute("PRAGMA busy_timeout = 5000");
            st.execute("PRAGMA journal_mode = WAL");
            st.execute("PRAGMA synchronous = NORMAL");
            st.execute("PRAGMA foreign_keys = ON");
        }
        try (Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE IF NOT EXISTS schema_meta ("
                            + "version INTEGER PRIMARY KEY, "
                            + "applied_at_ms INTEGER NOT NULL)");
        }
        int existingVersion = readMaxSchemaVersion(conn);
        if (existingVersion > CURRENT_SCHEMA_VERSION) {
            throw new IllegalStateException(
                    "map database schema version " + existingVersion
                            + " is newer than supported version " + CURRENT_SCHEMA_VERSION
                            + "; refusing to open (Fail-Closed)");
        }
        try (Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE IF NOT EXISTS player_profiles ("
                            + "mc_uuid TEXT PRIMARY KEY, "
                            + "mc_name TEXT NOT NULL, "
                            + "discord_name TEXT, "
                            + "skin_url TEXT, "
                            + "skin_model TEXT NOT NULL, "
                            + "updated_at_ms INTEGER NOT NULL)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS parties ("
                            + "party_id TEXT PRIMARY KEY, "
                            + "leader_uuid TEXT NOT NULL, "
                            + "created_at_ms INTEGER NOT NULL)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS party_members ("
                            + "party_id TEXT NOT NULL, "
                            + "player_uuid TEXT NOT NULL UNIQUE, "
                            + "joined_at_ms INTEGER NOT NULL, "
                            + "FOREIGN KEY(party_id) REFERENCES parties(party_id) ON DELETE CASCADE)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS party_pins ("
                            + "pin_id TEXT PRIMARY KEY, "
                            + "party_id TEXT NOT NULL, "
                            + "owner_uuid TEXT NOT NULL, "
                            + "world TEXT NOT NULL, "
                            + "x REAL NOT NULL, "
                            + "y REAL NOT NULL, "
                            + "z REAL NOT NULL, "
                            + "label TEXT NOT NULL, "
                            + "dye_color_id TEXT NOT NULL, "
                            + "created_at_ms INTEGER NOT NULL, "
                            + "FOREIGN KEY(party_id) REFERENCES parties(party_id) ON DELETE CASCADE)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS personal_pins ("
                            + "pin_id TEXT PRIMARY KEY, "
                            + "owner_uuid TEXT NOT NULL, "
                            + "world TEXT NOT NULL, "
                            + "x REAL NOT NULL, "
                            + "y REAL NOT NULL, "
                            + "z REAL NOT NULL, "
                            + "name TEXT NOT NULL, "
                            + "icon TEXT NOT NULL, "
                            + "dye_color_id TEXT NOT NULL, "
                            + "created_at_ms INTEGER NOT NULL, "
                            + "updated_at_ms INTEGER NOT NULL)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS death_records ("
                            + "death_id TEXT PRIMARY KEY, "
                            + "player_uuid TEXT NOT NULL, "
                            + "world TEXT NOT NULL, "
                            + "x REAL NOT NULL, "
                            + "y REAL NOT NULL, "
                            + "z REAL NOT NULL, "
                            + "cause TEXT NOT NULL, "
                            + "state TEXT NOT NULL CHECK(state IN "
                            + "('DROPPED_ON_GROUND','ESCROW_HELD','EMPTY_DEATH','RECOVERED','LOST')), "
                            + "escrow_id TEXT, "
                            + "escrow_expires_at_ms INTEGER, "
                            + "total_stacks INTEGER NOT NULL, "
                            + "remaining_stacks INTEGER NOT NULL, "
                            + "remaining_items INTEGER NOT NULL, "
                            + "recovered_stacks INTEGER NOT NULL, "
                            + "lost_stacks INTEGER NOT NULL, "
                            + "key_items_json TEXT NOT NULL, "
                            + "despawn_remaining_ticks INTEGER NOT NULL, "
                            + "chunk_loaded INTEGER NOT NULL, "
                            + "died_at_ms INTEGER NOT NULL, "
                            + "updated_at_ms INTEGER NOT NULL)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS admin_events ("
                            + "event_id TEXT PRIMARY KEY, "
                            + "title TEXT NOT NULL, "
                            + "description TEXT NOT NULL, "
                            + "category TEXT NOT NULL, "
                            + "world TEXT NOT NULL, "
                            + "x REAL NOT NULL, "
                            + "y REAL NOT NULL, "
                            + "z REAL NOT NULL, "
                            + "radius REAL NOT NULL, "
                            + "starts_at_ms INTEGER NOT NULL, "
                            + "expires_at_ms INTEGER NOT NULL, "
                            + "created_by TEXT NOT NULL)");
            st.execute(
                    "CREATE TABLE IF NOT EXISTS chunk_revisions ("
                            + "world TEXT NOT NULL, "
                            + "chunk_x INTEGER NOT NULL, "
                            + "chunk_z INTEGER NOT NULL, "
                            + "rev INTEGER NOT NULL, "
                            + "updated_at_ms INTEGER NOT NULL, "
                            + "PRIMARY KEY(world, chunk_x, chunk_z))");
            // 7 explicit indexes (B-242 section 3.7).
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_party_members_party_joined "
                            + "ON party_members(party_id, joined_at_ms)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_party_pins_party_owner_created "
                            + "ON party_pins(party_id, owner_uuid, created_at_ms)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_personal_pins_owner_created "
                            + "ON personal_pins(owner_uuid, created_at_ms)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_death_records_player_died "
                            + "ON death_records(player_uuid, died_at_ms DESC)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_death_records_escrow ON death_records(escrow_id)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_death_records_state_world "
                            + "ON death_records(state, world)");
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_admin_events_expires ON admin_events(expires_at_ms)");
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO schema_meta(version, applied_at_ms) VALUES (?, ?)")) {
            ps.setInt(1, CURRENT_SCHEMA_VERSION);
            ps.setLong(2, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    private int readMaxSchemaVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_meta")) {
            if (rs.next()) {
                int version = rs.getInt(1);
                return rs.wasNull() ? 0 : version;
            }
            return 0;
        }
    }

    // ---- player profiles ----

    public void upsertPlayerProfile(PlayerProfileRow row) {
        Objects.requireNonNull(row, "row");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO player_profiles(mc_uuid, mc_name, discord_name, skin_url, skin_model, "
                            + "updated_at_ms) VALUES (?, ?, ?, ?, ?, ?) "
                            + "ON CONFLICT(mc_uuid) DO UPDATE SET mc_name=excluded.mc_name, "
                            + "discord_name=excluded.discord_name, skin_url=excluded.skin_url, "
                            + "skin_model=excluded.skin_model, updated_at_ms=excluded.updated_at_ms")) {
                ps.setString(1, row.mcUuid().toString());
                ps.setString(2, row.mcName());
                ps.setString(3, row.discordName());
                ps.setString(4, row.skinUrl());
                ps.setString(5, row.skinModel());
                ps.setLong(6, row.updatedAtMs());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<PlayerProfileRow> findPlayerProfile(UUID mcUuid) {
        Objects.requireNonNull(mcUuid, "mcUuid");
        return call(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT mc_uuid, mc_name, discord_name, skin_url, skin_model, updated_at_ms "
                            + "FROM player_profiles WHERE mc_uuid = ?")) {
                ps.setString(1, mcUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapProfile(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<PlayerProfileRow> loadAllPlayerProfiles() {
        return call(() -> {
            List<PlayerProfileRow> out = new ArrayList<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT mc_uuid, mc_name, discord_name, skin_url, skin_model, updated_at_ms "
                                    + "FROM player_profiles ORDER BY mc_uuid")) {
                while (rs.next()) {
                    out.add(mapProfile(rs));
                }
            }
            return List.copyOf(out);
        });
    }

    // ---- parties ----

    public void saveParty(UUID partyId, UUID leaderUuid, long createdAtMs) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO parties(party_id, leader_uuid, created_at_ms) VALUES (?, ?, ?) "
                            + "ON CONFLICT(party_id) DO UPDATE SET leader_uuid=excluded.leader_uuid, "
                            + "created_at_ms=excluded.created_at_ms")) {
                ps.setString(1, partyId.toString());
                ps.setString(2, leaderUuid.toString());
                ps.setLong(3, createdAtMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void deleteParty(UUID partyId) {
        Objects.requireNonNull(partyId, "partyId");
        runVoid(() -> {
            try (PreparedStatement ps =
                    connection.prepareStatement("DELETE FROM parties WHERE party_id = ?")) {
                ps.setString(1, partyId.toString());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void upsertPartyMember(UUID partyId, UUID playerUuid, long joinedAtMs) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO party_members(party_id, player_uuid, joined_at_ms) VALUES (?, ?, ?) "
                            + "ON CONFLICT(player_uuid) DO UPDATE SET party_id=excluded.party_id, "
                            + "joined_at_ms=excluded.joined_at_ms")) {
                ps.setString(1, partyId.toString());
                ps.setString(2, playerUuid.toString());
                ps.setLong(3, joinedAtMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void deletePartyMember(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM party_members WHERE player_uuid = ?")) {
                ps.setString(1, playerUuid.toString());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void updatePartyLeader(UUID partyId, UUID newLeaderUuid) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(newLeaderUuid, "newLeaderUuid");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE parties SET leader_uuid = ? WHERE party_id = ?")) {
                ps.setString(1, newLeaderUuid.toString());
                ps.setString(2, partyId.toString());
                ps.executeUpdate();
            }
            return null;
        });
    }

    /**
     * Atomically persists a newly created party in a single transaction: the {@code parties}
     * row, the leader's {@code party_members} row, and — when {@code leaderName} is non-blank —
     * the leader's {@code player_profiles.mc_name}. Queued asynchronously on the writer thread;
     * a following synchronous read or {@link #flush()} observes the completed transaction.
     */
    public void createPartyAtomic(UUID partyId, UUID leaderUuid, String leaderName, long createdAtMs) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(leaderUuid, "leaderUuid");
        runVoid(() -> {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO parties(party_id, leader_uuid, created_at_ms) VALUES (?, ?, ?) "
                                + "ON CONFLICT(party_id) DO UPDATE SET leader_uuid=excluded.leader_uuid, "
                                + "created_at_ms=excluded.created_at_ms")) {
                    ps.setString(1, partyId.toString());
                    ps.setString(2, leaderUuid.toString());
                    ps.setLong(3, createdAtMs);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO party_members(party_id, player_uuid, joined_at_ms) VALUES (?, ?, ?) "
                                + "ON CONFLICT(player_uuid) DO UPDATE SET party_id=excluded.party_id, "
                                + "joined_at_ms=excluded.joined_at_ms")) {
                    ps.setString(1, partyId.toString());
                    ps.setString(2, leaderUuid.toString());
                    ps.setLong(3, createdAtMs);
                    ps.executeUpdate();
                }
                if (leaderName != null && !leaderName.isBlank()) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "INSERT INTO player_profiles(mc_uuid, mc_name, discord_name, skin_url, "
                                    + "skin_model, updated_at_ms) VALUES (?, ?, NULL, NULL, 'classic', ?) "
                                    + "ON CONFLICT(mc_uuid) DO UPDATE SET mc_name=excluded.mc_name, "
                                    + "updated_at_ms=excluded.updated_at_ms")) {
                        ps.setString(1, leaderUuid.toString());
                        ps.setString(2, leaderName);
                        ps.setLong(3, createdAtMs);
                        ps.executeUpdate();
                    }
                }
                connection.commit();
            } catch (SQLException e) {
                rollbackQuietly();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
            return null;
        });
    }

    /**
     * Atomically adds a party member in a single transaction: upserts the
     * {@code party_members} row and — when {@code playerName} is non-blank — updates only
     * {@code player_profiles.mc_name} / {@code updated_at_ms}, preserving the existing
     * {@code discord_name} / {@code skin_url} / {@code skin_model} columns. Queued
     * asynchronously on the writer thread like {@link #createPartyAtomic}.
     */
    public void addPartyMemberAtomic(UUID partyId, UUID playerUuid, String playerName, long joinedAtMs) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        runVoid(() -> {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO party_members(party_id, player_uuid, joined_at_ms) VALUES (?, ?, ?) "
                                + "ON CONFLICT(player_uuid) DO UPDATE SET party_id=excluded.party_id, "
                                + "joined_at_ms=excluded.joined_at_ms")) {
                    ps.setString(1, partyId.toString());
                    ps.setString(2, playerUuid.toString());
                    ps.setLong(3, joinedAtMs);
                    ps.executeUpdate();
                }
                if (playerName != null && !playerName.isBlank()) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "INSERT INTO player_profiles(mc_uuid, mc_name, discord_name, skin_url, "
                                    + "skin_model, updated_at_ms) VALUES (?, ?, NULL, NULL, 'classic', ?) "
                                    + "ON CONFLICT(mc_uuid) DO UPDATE SET mc_name=excluded.mc_name, "
                                    + "updated_at_ms=excluded.updated_at_ms")) {
                        ps.setString(1, playerUuid.toString());
                        ps.setString(2, playerName);
                        ps.setLong(3, joinedAtMs);
                        ps.executeUpdate();
                    }
                }
                connection.commit();
            } catch (SQLException e) {
                rollbackQuietly();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
            return null;
        });
    }

    /**
     * Atomically removes a party member in a single transaction. When
     * {@code newLeaderUuidOrNull} is {@code null} the whole party is deleted (FK cascade
     * removes remaining members and party pins); otherwise the member row is deleted and
     * leadership is transferred to {@code newLeaderUuidOrNull} in the same transaction, so a
     * crash can never leave a dangling leader.
     */
    public void removePartyMemberAtomic(UUID partyId, UUID memberUuid, UUID newLeaderUuidOrNull) {
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(memberUuid, "memberUuid");
        runVoid(() -> {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                if (newLeaderUuidOrNull == null) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "DELETE FROM parties WHERE party_id = ?")) {
                        ps.setString(1, partyId.toString());
                        ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "DELETE FROM party_members WHERE party_id = ? AND player_uuid = ?")) {
                        ps.setString(1, partyId.toString());
                        ps.setString(2, memberUuid.toString());
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = connection.prepareStatement(
                            "UPDATE parties SET leader_uuid = ? WHERE party_id = ?")) {
                        ps.setString(1, newLeaderUuidOrNull.toString());
                        ps.setString(2, partyId.toString());
                        ps.executeUpdate();
                    }
                }
                connection.commit();
            } catch (SQLException e) {
                rollbackQuietly();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
            return null;
        });
    }

    /**
     * Loads all parties with their members. Member display names are resolved from
     * {@code player_profiles.mc_name} when available, falling back to the UUID string
     * (the {@code party_members} table intentionally stores no name column, section 3.7).
     * If the stored leader is no longer a member (for example a crash between
     * {@code deletePartyMember} and {@code updatePartyLeader} during a leader leave), the
     * earliest-joined member is restored as leader — the same delegation rule as
     * {@code PartyRulesEngine} — instead of dropping the whole party.
     */
    public List<PartyService.PartySnapshot> loadAllParties() {
        return call(() -> {
            Map<UUID, PartyService.PartySnapshot> parties = new LinkedHashMap<>();
            Map<UUID, List<PartyService.PartyMember>> membersByParty = new LinkedHashMap<>();
            Map<UUID, UUID> leaders = new LinkedHashMap<>();
            Map<UUID, Long> createdByParty = new LinkedHashMap<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT party_id, leader_uuid, created_at_ms FROM parties "
                                    + "ORDER BY created_at_ms, party_id")) {
                while (rs.next()) {
                    UUID partyId = UUID.fromString(rs.getString(1));
                    leaders.put(partyId, UUID.fromString(rs.getString(2)));
                    createdByParty.put(partyId, rs.getLong(3));
                    membersByParty.put(partyId, new ArrayList<>());
                }
            }
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT pm.party_id, pm.player_uuid, pm.joined_at_ms, pp.mc_name "
                                    + "FROM party_members pm "
                                    + "LEFT JOIN player_profiles pp ON pp.mc_uuid = pm.player_uuid "
                                    + "ORDER BY pm.party_id, pm.joined_at_ms, pm.player_uuid")) {
                while (rs.next()) {
                    UUID partyId = UUID.fromString(rs.getString(1));
                    List<PartyService.PartyMember> members = membersByParty.get(partyId);
                    if (members == null) {
                        continue;
                    }
                    UUID memberUuid = UUID.fromString(rs.getString(2));
                    String name = rs.getString(4);
                    members.add(new PartyService.PartyMember(
                            memberUuid, name != null ? name : memberUuid.toString(), rs.getLong(3)));
                }
            }
            for (var entry : leaders.entrySet()) {
                UUID partyId = entry.getKey();
                UUID leaderUuid = entry.getValue();
                List<PartyService.PartyMember> members = membersByParty.getOrDefault(partyId, List.of());
                if (members.isEmpty()) {
                    // Orphan party row with no members: skip it and clean it up so a
                    // ghost party can never be resurrected on the next load.
                    try (PreparedStatement ps = connection.prepareStatement(
                            "DELETE FROM parties WHERE party_id = ?")) {
                        ps.setString(1, partyId.toString());
                        ps.executeUpdate();
                    }
                    continue;
                }
                final UUID storedLeaderUuid = leaderUuid;
                if (!members.isEmpty()
                        && members.stream().noneMatch(m -> m.playerUuid().equals(storedLeaderUuid))) {
                    // Members are ordered by joined_at_ms then player_uuid, so the first
                    // entry is the delegation successor (oldest member).
                    leaderUuid = members.get(0).playerUuid();
                }
                parties.put(
                        partyId,
                        new PartyService.PartySnapshot(
                                partyId, leaderUuid, members, createdByParty.get(partyId)));
            }
            return List.copyOf(parties.values());
        });
    }

    // ---- party pins ----

    public void upsertPartyPin(PartyPinRow row) {
        Objects.requireNonNull(row, "row");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO party_pins(pin_id, party_id, owner_uuid, world, x, y, z, label, "
                            + "dye_color_id, created_at_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON CONFLICT(pin_id) DO UPDATE SET party_id=excluded.party_id, "
                            + "owner_uuid=excluded.owner_uuid, world=excluded.world, x=excluded.x, "
                            + "y=excluded.y, z=excluded.z, label=excluded.label, "
                            + "dye_color_id=excluded.dye_color_id, created_at_ms=excluded.created_at_ms")) {
                ps.setString(1, row.pinId().toString());
                ps.setString(2, row.partyId().toString());
                ps.setString(3, row.ownerUuid().toString());
                ps.setString(4, row.world());
                ps.setDouble(5, row.x());
                ps.setDouble(6, row.y());
                ps.setDouble(7, row.z());
                ps.setString(8, row.label());
                ps.setString(9, row.dyeColorId());
                ps.setLong(10, row.createdAtMs());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void deletePartyPin(UUID pinId) {
        Objects.requireNonNull(pinId, "pinId");
        runVoid(() -> {
            try (PreparedStatement ps =
                    connection.prepareStatement("DELETE FROM party_pins WHERE pin_id = ?")) {
                ps.setString(1, pinId.toString());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void deletePartyPinsByParty(UUID partyId) {
        Objects.requireNonNull(partyId, "partyId");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM party_pins WHERE party_id = ?")) {
                ps.setString(1, partyId.toString());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<PartyPinRow> loadAllPartyPins() {
        return call(() -> {
            List<PartyPinRow> out = new ArrayList<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT pin_id, party_id, owner_uuid, world, x, y, z, label, dye_color_id, "
                                    + "created_at_ms FROM party_pins ORDER BY created_at_ms, pin_id")) {
                while (rs.next()) {
                    out.add(mapPartyPin(rs));
                }
            }
            return List.copyOf(out);
        });
    }

    public List<PartyPinRow> loadPartyPins(UUID partyId) {
        Objects.requireNonNull(partyId, "partyId");
        return call(() -> {
            List<PartyPinRow> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT pin_id, party_id, owner_uuid, world, x, y, z, label, dye_color_id, "
                            + "created_at_ms FROM party_pins WHERE party_id = ? "
                            + "ORDER BY created_at_ms, pin_id")) {
                ps.setString(1, partyId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapPartyPin(rs));
                    }
                }
            }
            return List.copyOf(out);
        });
    }

    public Optional<PartyPinRow> findPartyPin(UUID pinId) {
        Objects.requireNonNull(pinId, "pinId");
        return call(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT pin_id, party_id, owner_uuid, world, x, y, z, label, dye_color_id, "
                            + "created_at_ms FROM party_pins WHERE pin_id = ?")) {
                ps.setString(1, pinId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapPartyPin(rs)) : Optional.empty();
                }
            }
        });
    }

    /**
     * Atomically replaces a party pin in a single transaction: deletes the evicted pin
     * (when non-null, e.g. a FIFO replacement) and upserts the new pin.
     */
    public void replacePartyPinAtomic(UUID evictedPinIdOrNull, PartyPinRow newPin) {
        Objects.requireNonNull(newPin, "newPin");
        runVoid(() -> {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                if (evictedPinIdOrNull != null) {
                    try (PreparedStatement ps = connection.prepareStatement(
                            "DELETE FROM party_pins WHERE pin_id = ?")) {
                        ps.setString(1, evictedPinIdOrNull.toString());
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO party_pins(pin_id, party_id, owner_uuid, world, x, y, z, label, "
                                + "dye_color_id, created_at_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                                + "ON CONFLICT(pin_id) DO UPDATE SET party_id=excluded.party_id, "
                                + "owner_uuid=excluded.owner_uuid, world=excluded.world, x=excluded.x, "
                                + "y=excluded.y, z=excluded.z, label=excluded.label, "
                                + "dye_color_id=excluded.dye_color_id, created_at_ms=excluded.created_at_ms")) {
                    ps.setString(1, newPin.pinId().toString());
                    ps.setString(2, newPin.partyId().toString());
                    ps.setString(3, newPin.ownerUuid().toString());
                    ps.setString(4, newPin.world());
                    ps.setDouble(5, newPin.x());
                    ps.setDouble(6, newPin.y());
                    ps.setDouble(7, newPin.z());
                    ps.setString(8, newPin.label());
                    ps.setString(9, newPin.dyeColorId());
                    ps.setLong(10, newPin.createdAtMs());
                    ps.executeUpdate();
                }
                connection.commit();
            } catch (SQLException e) {
                rollbackQuietly();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
            return null;
        });
    }

    // ---- personal pins ----

    /**
     * Inserts a personal pin only when the owner currently holds fewer than {@code maxPins}
     * pins. The count check and the insert run in a single transaction on the writer thread,
     * so concurrent callers can never exceed the limit.
     */
    public boolean insertPersonalPinIfUnderLimit(PersonalPinRow row, int maxPins) {
        Objects.requireNonNull(row, "row");
        return call(() -> {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                int count;
                try (PreparedStatement ps = connection.prepareStatement(
                        "SELECT COUNT(*) FROM personal_pins WHERE owner_uuid = ?")) {
                    ps.setString(1, row.ownerUuid().toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        count = rs.next() ? rs.getInt(1) : 0;
                    }
                }
                if (count >= maxPins) {
                    connection.rollback();
                    return false;
                }
                try (PreparedStatement ps = connection.prepareStatement(
                        "INSERT INTO personal_pins(pin_id, owner_uuid, world, x, y, z, name, icon, "
                                + "dye_color_id, created_at_ms, updated_at_ms) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    bindPersonalPin(ps, row);
                    ps.executeUpdate();
                }
                connection.commit();
                return true;
            } catch (SQLException e) {
                rollbackQuietly();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        });
    }

    public boolean updatePersonalPin(
            UUID pinId, UUID ownerUuid, String name, String icon, String dyeColorId, long updatedAtMs) {
        Objects.requireNonNull(pinId, "pinId");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return call(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE personal_pins SET name = ?, icon = ?, dye_color_id = ?, updated_at_ms = ? "
                            + "WHERE pin_id = ? AND owner_uuid = ?")) {
                ps.setString(1, name);
                ps.setString(2, icon);
                ps.setString(3, dyeColorId);
                ps.setLong(4, updatedAtMs);
                ps.setString(5, pinId.toString());
                ps.setString(6, ownerUuid.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean deletePersonalPin(UUID pinId, UUID ownerUuid) {
        Objects.requireNonNull(pinId, "pinId");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return call(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM personal_pins WHERE pin_id = ? AND owner_uuid = ?")) {
                ps.setString(1, pinId.toString());
                ps.setString(2, ownerUuid.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    public List<PersonalPinRow> loadPersonalPins(UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return call(() -> {
            List<PersonalPinRow> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT pin_id, owner_uuid, world, x, y, z, name, icon, dye_color_id, "
                            + "created_at_ms, updated_at_ms FROM personal_pins WHERE owner_uuid = ? "
                            + "ORDER BY created_at_ms, pin_id")) {
                ps.setString(1, ownerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapPersonalPin(rs));
                    }
                }
            }
            return List.copyOf(out);
        });
    }

    public List<PersonalPinRow> loadAllPersonalPins() {
        return call(() -> {
            List<PersonalPinRow> out = new ArrayList<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT pin_id, owner_uuid, world, x, y, z, name, icon, dye_color_id, "
                                    + "created_at_ms, updated_at_ms FROM personal_pins "
                                    + "ORDER BY owner_uuid, created_at_ms, pin_id")) {
                while (rs.next()) {
                    out.add(mapPersonalPin(rs));
                }
            }
            return List.copyOf(out);
        });
    }

    // ---- death records ----

    public void upsertDeathRecord(DeathRecordRow row) {
        Objects.requireNonNull(row, "row");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO death_records(death_id, player_uuid, world, x, y, z, cause, state, "
                            + "escrow_id, escrow_expires_at_ms, total_stacks, remaining_stacks, "
                            + "remaining_items, recovered_stacks, lost_stacks, key_items_json, "
                            + "despawn_remaining_ticks, chunk_loaded, died_at_ms, updated_at_ms) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON CONFLICT(death_id) DO UPDATE SET player_uuid=excluded.player_uuid, "
                            + "world=excluded.world, x=excluded.x, y=excluded.y, z=excluded.z, "
                            + "cause=excluded.cause, state=excluded.state, escrow_id=excluded.escrow_id, "
                            + "escrow_expires_at_ms=excluded.escrow_expires_at_ms, "
                            + "total_stacks=excluded.total_stacks, "
                            + "remaining_stacks=excluded.remaining_stacks, "
                            + "remaining_items=excluded.remaining_items, "
                            + "recovered_stacks=excluded.recovered_stacks, "
                            + "lost_stacks=excluded.lost_stacks, key_items_json=excluded.key_items_json, "
                            + "despawn_remaining_ticks=excluded.despawn_remaining_ticks, "
                            + "chunk_loaded=excluded.chunk_loaded, died_at_ms=excluded.died_at_ms, "
                            + "updated_at_ms=excluded.updated_at_ms")) {
                int i = 1;
                ps.setString(i++, row.deathId().toString());
                ps.setString(i++, row.playerUuid().toString());
                ps.setString(i++, row.world());
                ps.setDouble(i++, row.x());
                ps.setDouble(i++, row.y());
                ps.setDouble(i++, row.z());
                ps.setString(i++, row.cause());
                ps.setString(i++, row.state());
                if (row.escrowId() == null) {
                    ps.setNull(i++, Types.VARCHAR);
                } else {
                    ps.setString(i++, row.escrowId().toString());
                }
                if (row.escrowExpiresAtMs() == null) {
                    ps.setNull(i++, Types.INTEGER);
                } else {
                    ps.setLong(i++, row.escrowExpiresAtMs());
                }
                ps.setInt(i++, row.totalStacks());
                ps.setInt(i++, row.remainingStacks());
                ps.setInt(i++, row.remainingItems());
                ps.setInt(i++, row.recoveredStacks());
                ps.setInt(i++, row.lostStacks());
                ps.setString(i++, row.keyItemsJson());
                ps.setInt(i++, row.despawnRemainingTicks());
                ps.setInt(i++, row.chunkLoaded() ? 1 : 0);
                ps.setLong(i++, row.diedAtMs());
                ps.setLong(i, row.updatedAtMs());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void deleteDeathRecord(UUID deathId) {
        Objects.requireNonNull(deathId, "deathId");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM death_records WHERE death_id = ?")) {
                ps.setString(1, deathId.toString());
                ps.executeUpdate();
            }
            return null;
        });
    }

    /** Batch-updates despawn countdowns keyed by death id, in a single transaction. */
    public void batchUpdateDespawnTicks(Map<UUID, DespawnSnapshot> updates) {
        Objects.requireNonNull(updates, "updates");
        if (updates.isEmpty()) {
            ensureOpen();
            return;
        }
        Map<UUID, DespawnSnapshot> copy = Map.copyOf(updates);
        runVoid(() -> {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement ps = connection.prepareStatement(
                        "UPDATE death_records SET despawn_remaining_ticks = ?, chunk_loaded = ?, "
                                + "updated_at_ms = ? WHERE death_id = ?")) {
                    for (var entry : copy.entrySet()) {
                        DespawnSnapshot snapshot = entry.getValue();
                        ps.setInt(1, snapshot.remainingTicks());
                        ps.setInt(2, snapshot.chunkLoaded() ? 1 : 0);
                        ps.setLong(3, snapshot.updatedAtMs());
                        ps.setString(4, entry.getKey().toString());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
                connection.commit();
            } catch (SQLException e) {
                rollbackQuietly();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
            return null;
        });
    }

    public List<DeathRecordRow> loadDeathRecords(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return call(() -> {
            List<DeathRecordRow> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT death_id, player_uuid, world, x, y, z, cause, state, escrow_id, "
                            + "escrow_expires_at_ms, total_stacks, remaining_stacks, remaining_items, "
                            + "recovered_stacks, lost_stacks, key_items_json, despawn_remaining_ticks, "
                            + "chunk_loaded, died_at_ms, updated_at_ms FROM death_records "
                            + "WHERE player_uuid = ? ORDER BY died_at_ms DESC, death_id")) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapDeathRecord(rs));
                    }
                }
            }
            return List.copyOf(out);
        });
    }

    /** Active item-bearing deaths only: {@code DROPPED_ON_GROUND} and {@code ESCROW_HELD}. */
    public List<DeathRecordRow> loadAllActiveDeathRecords() {
        return call(() -> {
            List<DeathRecordRow> out = new ArrayList<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT death_id, player_uuid, world, x, y, z, cause, state, escrow_id, "
                                    + "escrow_expires_at_ms, total_stacks, remaining_stacks, "
                                    + "remaining_items, recovered_stacks, lost_stacks, key_items_json, "
                                    + "despawn_remaining_ticks, chunk_loaded, died_at_ms, updated_at_ms "
                                    + "FROM death_records WHERE state IN ('DROPPED_ON_GROUND', 'ESCROW_HELD') "
                                    + "ORDER BY died_at_ms DESC, death_id")) {
                while (rs.next()) {
                    out.add(mapDeathRecord(rs));
                }
            }
            return List.copyOf(out);
        });
    }

    /** All death records in every state, oldest first ({@code died_at_ms ASC}). */
    public List<DeathRecordRow> loadAllDeathRecords() {
        return call(() -> {
            List<DeathRecordRow> out = new ArrayList<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT death_id, player_uuid, world, x, y, z, cause, state, escrow_id, "
                                    + "escrow_expires_at_ms, total_stacks, remaining_stacks, "
                                    + "remaining_items, recovered_stacks, lost_stacks, key_items_json, "
                                    + "despawn_remaining_ticks, chunk_loaded, died_at_ms, updated_at_ms "
                                    + "FROM death_records ORDER BY died_at_ms ASC, death_id")) {
                while (rs.next()) {
                    out.add(mapDeathRecord(rs));
                }
            }
            return List.copyOf(out);
        });
    }

    // ---- admin events ----

    public void upsertAdminEvent(AdminEventRow row) {
        Objects.requireNonNull(row, "row");
        runVoid(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO admin_events(event_id, title, description, category, world, x, y, z, "
                            + "radius, starts_at_ms, expires_at_ms, created_by) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                            + "ON CONFLICT(event_id) DO UPDATE SET title=excluded.title, "
                            + "description=excluded.description, category=excluded.category, "
                            + "world=excluded.world, x=excluded.x, y=excluded.y, z=excluded.z, "
                            + "radius=excluded.radius, starts_at_ms=excluded.starts_at_ms, "
                            + "expires_at_ms=excluded.expires_at_ms, created_by=excluded.created_by")) {
                ps.setString(1, row.eventId());
                ps.setString(2, row.title());
                ps.setString(3, row.description());
                ps.setString(4, row.category());
                ps.setString(5, row.world());
                ps.setDouble(6, row.x());
                ps.setDouble(7, row.y());
                ps.setDouble(8, row.z());
                ps.setDouble(9, row.radius());
                ps.setLong(10, row.startsAtMs());
                ps.setLong(11, row.expiresAtMs());
                ps.setString(12, row.createdBy());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public boolean deleteAdminEvent(String eventId) {
        Objects.requireNonNull(eventId, "eventId");
        return call(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM admin_events WHERE event_id = ?")) {
                ps.setString(1, eventId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    /** Events active at {@code nowMs}: {@code starts_at_ms <= nowMs < expires_at_ms}. */
    public List<AdminEventRow> loadActiveAdminEvents(long nowMs) {
        return call(() -> {
            List<AdminEventRow> out = new ArrayList<>();
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT event_id, title, description, category, world, x, y, z, radius, "
                            + "starts_at_ms, expires_at_ms, created_by FROM admin_events "
                            + "WHERE starts_at_ms <= ? AND expires_at_ms > ? "
                            + "ORDER BY starts_at_ms, event_id")) {
                ps.setLong(1, nowMs);
                ps.setLong(2, nowMs);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapAdminEvent(rs));
                    }
                }
            }
            return List.copyOf(out);
        });
    }

    // ---- chunk revisions ----

    /**
     * Atomically increments (or creates at 1) the revision of a chunk and returns the new value.
     */
    public long incrementChunkRevision(String world, int chunkX, int chunkZ, long updatedAtMs) {
        Objects.requireNonNull(world, "world");
        return call(() -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO chunk_revisions(world, chunk_x, chunk_z, rev, updated_at_ms) "
                            + "VALUES (?, ?, ?, 1, ?) "
                            + "ON CONFLICT(world, chunk_x, chunk_z) DO UPDATE SET rev = rev + 1, "
                            + "updated_at_ms = excluded.updated_at_ms")) {
                ps.setString(1, world);
                ps.setInt(2, chunkX);
                ps.setInt(3, chunkZ);
                ps.setLong(4, updatedAtMs);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT rev FROM chunk_revisions WHERE world = ? AND chunk_x = ? AND chunk_z = ?")) {
                ps.setString(1, world);
                ps.setInt(2, chunkX);
                ps.setInt(3, chunkZ);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return rs.getLong(1);
                    }
                    throw new SQLException("chunk revision row missing after upsert");
                }
            }
        });
    }

    /**
     * All chunk revisions keyed by {@code "world:chunkX:chunkZ"} (world names never contain
     * {@code ':'} in Paper, so the key round-trips unambiguously).
     */
    public Map<String, Long> loadAllChunkRevisions() {
        return call(() -> {
            Map<String, Long> out = new LinkedHashMap<>();
            try (Statement st = connection.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT world, chunk_x, chunk_z, rev FROM chunk_revisions "
                                    + "ORDER BY world, chunk_x, chunk_z")) {
                while (rs.next()) {
                    String key = rs.getString(1) + ":" + rs.getInt(2) + ":" + rs.getInt(3);
                    out.put(key, rs.getLong(4));
                }
            }
            return Map.copyOf(out);
        });
    }

    // ---- lifecycle ----

    /**
     * Queues {@code PRAGMA wal_checkpoint(TRUNCATE)} on the writer thread without blocking
     * the caller. No-op after close; call {@link #flush()} afterwards if the checkpoint must
     * have completed before proceeding.
     */
    public void checkpointWal() {
        if (closed) {
            return;
        }
        runVoid(() -> {
            try (Statement st = connection.createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
            return null;
        });
    }

    /**
     * Blocks until every previously submitted writer task has completed (the single FIFO
     * writer runs this barrier last). No-op after close.
     */
    public void flush() {
        if (closed) {
            return;
        }
        call(() -> null);
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
        }
        writer.shutdown();
        try {
            if (!writer.awaitTermination(10, TimeUnit.SECONDS)) {
                writer.shutdownNow();
                writer.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            writer.shutdownNow();
        }
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (SQLException ignored) {
            // Best-effort checkpoint during shutdown; the WAL is still replayed on next open.
        }
        closeQuietly(connection);
    }

    // ---- internal helpers ----

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("map database is closed: " + dbPath);
        }
    }

    /**
     * Queues a fire-and-forget write on the single writer thread. The caller never blocks;
     * failures are logged instead of propagated. Because the writer is a single FIFO thread,
     * any later synchronous read ({@link #call}) or {@link #flush()} still observes this
     * write once it runs.
     */
    private void runVoid(Callable<Void> task) {
        ensureOpen();
        try {
            writer.execute(() -> {
                try {
                    task.call();
                } catch (Exception e) {
                    LOGGER.log(Level.WARNING, "map database async write failed", e);
                }
            });
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("map database is closed: " + dbPath, e);
        }
    }

    private <T> T call(Callable<T> task) {
        ensureOpen();
        Future<T> future;
        try {
            future = writer.submit(() -> {
                try {
                    return task.call();
                } catch (SQLException e) {
                    throw wrap(e);
                }
            });
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("map database is closed: " + dbPath, e);
        }
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while waiting for map database writer", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new RuntimeException("map database operation failed", cause);
        }
    }

    private void rollbackQuietly() {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve the original failure.
        }
    }

    private static RuntimeException wrap(SQLException e) {
        return new RuntimeException("map database operation failed", e);
    }

    private static void closeQuietly(Connection conn) {
        try {
            conn.close();
        } catch (SQLException ignored) {
            // Nothing useful to do while closing.
        }
    }

    private static void bindPersonalPin(PreparedStatement ps, PersonalPinRow row) throws SQLException {
        ps.setString(1, row.pinId().toString());
        ps.setString(2, row.ownerUuid().toString());
        ps.setString(3, row.world());
        ps.setDouble(4, row.x());
        ps.setDouble(5, row.y());
        ps.setDouble(6, row.z());
        ps.setString(7, row.name());
        ps.setString(8, row.icon());
        ps.setString(9, row.dyeColorId());
        ps.setLong(10, row.createdAtMs());
        ps.setLong(11, row.updatedAtMs());
    }

    private static PlayerProfileRow mapProfile(ResultSet rs) throws SQLException {
        return new PlayerProfileRow(
                UUID.fromString(rs.getString(1)),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getLong(6));
    }

    private static PersonalPinRow mapPersonalPin(ResultSet rs) throws SQLException {
        return new PersonalPinRow(
                UUID.fromString(rs.getString(1)),
                UUID.fromString(rs.getString(2)),
                rs.getString(3),
                rs.getDouble(4),
                rs.getDouble(5),
                rs.getDouble(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getLong(10),
                rs.getLong(11));
    }

    private static PartyPinRow mapPartyPin(ResultSet rs) throws SQLException {
        return new PartyPinRow(
                UUID.fromString(rs.getString(1)),
                UUID.fromString(rs.getString(2)),
                UUID.fromString(rs.getString(3)),
                rs.getString(4),
                rs.getDouble(5),
                rs.getDouble(6),
                rs.getDouble(7),
                rs.getString(8),
                rs.getString(9),
                rs.getLong(10));
    }

    private static DeathRecordRow mapDeathRecord(ResultSet rs) throws SQLException {
        String escrowId = rs.getString(9);
        long escrowExpiresRaw = rs.getLong(10);
        Long escrowExpires = rs.wasNull() ? null : escrowExpiresRaw;
        return new DeathRecordRow(
                UUID.fromString(rs.getString(1)),
                UUID.fromString(rs.getString(2)),
                rs.getString(3),
                rs.getDouble(4),
                rs.getDouble(5),
                rs.getDouble(6),
                rs.getString(7),
                rs.getString(8),
                escrowId == null ? null : UUID.fromString(escrowId),
                escrowExpires,
                rs.getInt(11),
                rs.getInt(12),
                rs.getInt(13),
                rs.getInt(14),
                rs.getInt(15),
                rs.getString(16),
                rs.getInt(17),
                rs.getInt(18) != 0,
                rs.getLong(19),
                rs.getLong(20));
    }

    private static AdminEventRow mapAdminEvent(ResultSet rs) throws SQLException {
        return new AdminEventRow(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getDouble(6),
                rs.getDouble(7),
                rs.getDouble(8),
                rs.getDouble(9),
                rs.getLong(10),
                rs.getLong(11),
                rs.getString(12));
    }
}
