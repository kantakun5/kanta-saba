package dev.fugu.qol.store;

import dev.fugu.qol.QolDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bed-spawn history backed by {@code player_beds} + {@code player_bed_meta} (B-243a §3.2, Q-17).
 *
 * <p>Contract: every insert/promotion stamps a per-player monotonically increasing {@code bed_gen}
 * ({@code latest_bed_gen + 1}); listing is always {@code ORDER BY bed_gen DESC}; duplicate
 * coordinates ({@code UNIQUE(player_uuid, world_uuid, x, y, z)}) promote the existing row to the
 * newest generation instead of inserting a copy; inserting a 6th distinct bed atomically deletes
 * the single oldest (smallest {@code bed_gen}) row inside the same transaction, keeping the newest
 * {@value #MAX_BEDS} rows. The meta generation moves by strict CAS ({@code expectedLatestBedGen}).
 *
 * <p>{@link #pendingBedWrites()} counts submitted-but-not-yet-committed bed writes; Q-17 must
 * suspend its respawn override while it is {@code > 0} or the database is {@code DEGRADED}
 * (see {@link #gateOpen(long, QolDatabase.DbHealth)}).
 */
public final class PlayerBedStore {

    /** Hard upper bound from §3.2 / Q-17 (config {@code multiple-bed-spawn.max-beds} defaults to 5). */
    public static final int MAX_BEDS = 5;

    /** One persisted bed row; coordinates are the normalized {@code Bed.Part.HEAD} cell. */
    public record BedRow(long bedGen, String worldUuid, int x, int y, int z, long updatedMs) {}

    private final QolDatabase database;
    private final int maxBeds;
    private final AtomicLong pendingBedWrites = new AtomicLong(0L);

    public PlayerBedStore(QolDatabase database) {
        this(database, MAX_BEDS);
    }

    public PlayerBedStore(QolDatabase database, int maxBeds) {
        this.database = Objects.requireNonNull(database, "database");
        if (maxBeds < 1 || maxBeds > MAX_BEDS) {
            throw new IllegalArgumentException("maxBeds must be in [1," + MAX_BEDS + "]: " + maxBeds);
        }
        this.maxBeds = maxBeds;
    }

    public QolDatabase database() {
        return database;
    }

    public int maxBeds() {
        return maxBeds;
    }

    /** Submitted bed writes that have not completed yet (Q-17 gate input). */
    public long pendingBedWrites() {
        return pendingBedWrites.get();
    }

    /** Q-17 condition (4) gate fragment owned by this store: no pending writes and DB healthy. */
    public boolean isWriteGateOpen() {
        return gateOpen(pendingBedWrites.get(), database.dbHealth());
    }

    /** Pure gate predicate (unit-testable): open iff no pending writes and health is HEALTHY. */
    public static boolean gateOpen(long pendingBedWrites, QolDatabase.DbHealth health) {
        return pendingBedWrites <= 0L && health == QolDatabase.DbHealth.HEALTHY;
    }

    /**
     * Records (or promotes) a bed inside one transaction using the current meta generation.
     * Returns the newly stamped {@code bed_gen}, or {@code -1} if the CAS lost (not possible on
     * the single writer thread without an explicit expected generation).
     */
    public CompletableFuture<Long> recordBed(UUID playerId, String worldUuid, int x, int y, int z) {
        return recordBed(playerId, worldUuid, x, y, z, System.currentTimeMillis());
    }

    public CompletableFuture<Long> recordBed(UUID playerId, String worldUuid, int x, int y, int z, long nowMs) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldUuid, "worldUuid");
        return submitCounted(
                conn -> recordBedInTx(conn, playerId, worldUuid, x, y, z, nowMs, -1L, true));
    }

    /**
     * Submits a counted bed write: the pending counter is incremented before submission and
     * always decremented exactly once — on completion, and also when {@code database.call}
     * itself throws synchronously while being submitted (submission rejection must not leak
     * a pending count that would pin the Q-17 gate closed forever).
     */
    private <T> CompletableFuture<T> submitCounted(QolDatabase.SqlCallable<T> work) {
        pendingBedWrites.incrementAndGet();
        CompletableFuture<T> result;
        try {
            result = database.call(work);
        } catch (RuntimeException | LinkageError ex) {
            pendingBedWrites.decrementAndGet();
            throw ex;
        }
        result.whenComplete((value, ex) -> pendingBedWrites.decrementAndGet());
        return result;
    }

    /**
     * Strict-CAS variant: proceeds only when {@code player_bed_meta.latest_bed_gen} still equals
     * {@code expectedLatestBedGen} ({@code 0} = no meta row yet). Returns the new {@code bed_gen},
     * or {@code -1} when the generation moved underneath the caller (stale snapshot).
     */
    public CompletableFuture<Long> recordBedCas(
            UUID playerId, String worldUuid, int x, int y, int z, long expectedLatestBedGen) {
        return recordBedCas(playerId, worldUuid, x, y, z, expectedLatestBedGen, System.currentTimeMillis());
    }

    public CompletableFuture<Long> recordBedCas(
            UUID playerId, String worldUuid, int x, int y, int z, long expectedLatestBedGen, long nowMs) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(worldUuid, "worldUuid");
        if (expectedLatestBedGen < 0L) {
            throw new IllegalArgumentException("expectedLatestBedGen must be >= 0: " + expectedLatestBedGen);
        }
        return submitCounted(
                conn -> recordBedInTx(conn, playerId, worldUuid, x, y, z, nowMs, expectedLatestBedGen, false));
    }

    /**
     * The transactional core. When {@code useCurrentGen} is true the expected generation is read
     * inside the same transaction; otherwise the caller's expectation is enforced by the meta CAS
     * and a mismatch aborts with {@code -1} before any bed row is touched.
     */
    long recordBedInTx(
            Connection conn,
            UUID playerId,
            String worldUuid,
            int x,
            int y,
            int z,
            long nowMs,
            long expectedLatestBedGen,
            boolean useCurrentGen)
            throws Exception {
        String playerUuid = playerId.toString();
        long currentGen = readLatestBedGen(conn, playerUuid);
        long expected = useCurrentGen ? currentGen : expectedLatestBedGen;
        if (currentGen != expected) {
            return -1L;
        }
        long newGen = expected + 1L;
        if (!advanceMeta(conn, playerUuid, expected, newGen)) {
            return -1L;
        }
        Long existingBedId = findBedId(conn, playerUuid, worldUuid, x, y, z);
        if (existingBedId != null) {
            // Duplicate coordinate: promote to the newest generation (ORDER BY bed_gen DESC head).
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE player_beds SET bed_gen = ?, updated_ms = ? WHERE bed_id = ?")) {
                ps.setLong(1, newGen);
                ps.setLong(2, nowMs);
                ps.setLong(3, existingBedId);
                if (ps.executeUpdate() != 1) {
                    // Meta CAS already advanced generation: a lost row update here is a hard
                    // inconsistency, not a CAS loss. Throw so the TX rolls back generation too.
                    throw new IllegalStateException(
                            "bed promotion update did not affect exactly 1 row (bedId=" + existingBedId + ")");
                }
            }
            return newGen;
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT INTO player_beds(player_uuid, world_uuid, x, y, z, updated_ms, bed_gen)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, playerUuid);
            ps.setString(2, worldUuid);
            ps.setInt(3, x);
            ps.setInt(4, y);
            ps.setInt(5, z);
            ps.setLong(6, nowMs);
            ps.setLong(7, newGen);
            if (ps.executeUpdate() != 1) {
                // Same rationale as the promotion path: meta already advanced, so this must
                // roll the whole TX back rather than report a benign CAS loss (-1).
                throw new IllegalStateException("bed insert did not affect exactly 1 row (newGen=" + newGen + ")");
            }
        }
        evictOldestBeyondMax(conn, playerUuid);
        return newGen;
    }

    /** Meta CAS: first-ever write inserts {@code latest_bed_gen = 1}; later writes compare-and-set. */
    static boolean advanceMeta(Connection conn, String playerUuid, long expected, long newGen) throws Exception {
        if (expected == 0L) {
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "INSERT INTO player_bed_meta(player_uuid, latest_bed_gen) VALUES (?, ?)"
                                    + " ON CONFLICT(player_uuid) DO NOTHING")) {
                ps.setString(1, playerUuid);
                ps.setLong(2, newGen);
                return ps.executeUpdate() == 1;
            }
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "UPDATE player_bed_meta SET latest_bed_gen = ?"
                                + " WHERE player_uuid = ? AND latest_bed_gen = ?")) {
            ps.setLong(1, newGen);
            ps.setString(2, playerUuid);
            ps.setLong(3, expected);
            return ps.executeUpdate() == 1;
        }
    }

    /** Atomically deletes the single oldest row while the player holds more than {@code maxBeds}. */
    void evictOldestBeyondMax(Connection conn, String playerUuid) throws Exception {
        while (true) {
            long count;
            try (PreparedStatement ps =
                    conn.prepareStatement("SELECT COUNT(*) FROM player_beds WHERE player_uuid = ?")) {
                ps.setString(1, playerUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    count = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            if (count <= maxBeds) {
                return;
            }
            int deleted;
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "DELETE FROM player_beds WHERE bed_id = (SELECT bed_id FROM player_beds"
                                    + " WHERE player_uuid = ? ORDER BY bed_gen ASC LIMIT 1)")) {
                ps.setString(1, playerUuid);
                deleted = ps.executeUpdate();
            }
            if (deleted != 1) {
                // Count said a row exists but the delete landed on nothing: hard inconsistency.
                // Throw so the surrounding TX (meta advance + insert) rolls back instead of
                // silently keeping more than maxBeds rows.
                throw new IllegalStateException(
                        "oldest-bed eviction did not delete exactly 1 row (count=" + count + ")");
            }
        }
    }

    static long readLatestBedGen(Connection conn, String playerUuid) throws Exception {
        try (PreparedStatement ps =
                conn.prepareStatement("SELECT latest_bed_gen FROM player_bed_meta WHERE player_uuid = ?")) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    static Long findBedId(Connection conn, String playerUuid, String worldUuid, int x, int y, int z)
            throws Exception {
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT bed_id FROM player_beds"
                                + " WHERE player_uuid = ? AND world_uuid = ? AND x = ? AND y = ? AND z = ?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, worldUuid);
            ps.setInt(3, x);
            ps.setInt(4, y);
            ps.setInt(5, z);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : null;
            }
        }
    }

    /** Newest-first bed list ({@code ORDER BY bed_gen DESC}, capped at {@link #maxBeds()}). */
    public CompletableFuture<List<BedRow>> listBeds(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return database.call(conn -> readBeds(conn, playerId.toString(), maxBeds));
    }

    static List<BedRow> readBeds(Connection conn, String playerUuid, int limit) throws Exception {
        List<BedRow> rows = new ArrayList<>();
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT bed_gen, world_uuid, x, y, z, updated_ms FROM player_beds"
                                + " WHERE player_uuid = ? ORDER BY bed_gen DESC LIMIT ?")) {
            ps.setString(1, playerUuid);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(
                            new BedRow(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getLong(6)));
                }
            }
        }
        return List.copyOf(rows);
    }

    /** Current {@code latest_bed_gen} (0 when the player has never recorded a bed). */
    public CompletableFuture<Long> latestBedGen(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        String playerUuid = playerId.toString();
        return database.call(conn -> readLatestBedGen(conn, playerUuid));
    }

    /**
     * Deletes one bed by its {@code bed_gen} (strict single-row CAS-style delete used by
     * {@code /beds}); {@code latest_bed_gen} is intentionally not rewound (monotonicity).
     * Returns {@code true} iff exactly one row was deleted.
     */
    public CompletableFuture<Boolean> deleteBed(UUID playerId, long bedGen) {
        Objects.requireNonNull(playerId, "playerId");
        // Deletes are bed writes too: count them in pendingBedWrites so the Q-17 gate stays
        // closed while a delete is in flight (same submission-failure rollback as submitCounted).
        return submitCounted(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "DELETE FROM player_beds WHERE player_uuid = ? AND bed_gen = ?")) {
                        ps.setString(1, playerId.toString());
                        ps.setLong(2, bedGen);
                        return ps.executeUpdate() == 1;
                    }
                });
    }
}
