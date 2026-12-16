package dev.fugu.combat;

import dev.fugu.api.trader.TrainingDummyLedgerService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Persistent training-dummy placement ledger (B-238 design §2.1, {@code
 * plugins/FuguCombat/training-dummies.db}, WAL + {@code synchronous=FULL}).
 *
 * <p>All database work runs on one dedicated daemon worker thread (queue 128); callers on the
 * Paper main thread only ever receive futures, so SQLite waiting on the main thread is zero by
 * construction. The store also implements the cross-plugin {@link TrainingDummyLedgerService} SPI
 * read by the equipment coordinator (source 1 of the dummy ownership union).
 *
 * <p>Placement rows follow the {@code PLACING -> ACTIVE -> REMOVING -> (deleted)} lifecycle. A
 * {@code PLACING} row is first keyed by a service-generated provisional entity UUID (the real
 * ArmorStand UUID does not exist yet); activation re-keys the row to the spawned entity UUID.
 * While the backfill gate is not {@code COMPLETE}, or any {@code PLACING}/{@code REMOVING} row
 * exists for the owner, new placements are refused and purchase snapshots fail closed.
 */
public final class TrainingDummyPlacementStore implements TrainingDummyLedgerService, AutoCloseable {
    public static final int MAX_DUMMIES_PER_PLAYER = 2;
    public static final String STATE_PLACING = "PLACING";
    public static final String STATE_ACTIVE = "ACTIVE";
    public static final String STATE_REMOVING = "REMOVING";
    public static final String BACKFILL_UNVERIFIED = "UNVERIFIED_LEGACY";
    public static final String BACKFILL_COMPLETE = "COMPLETE";
    private static final int LEDGER_VERSION = 1;
    private static final int WORKER_QUEUE_CAPACITY = 128;
    private static final Logger LOGGER = Logger.getLogger(TrainingDummyPlacementStore.class.getName());

    public enum Resolution {
        CONFIRM_REMOVED,
        CONFIRM_ACTIVE
    }

    public record Placement(
            String entityUuid,
            String ownerUuid,
            String originId,
            String state,
            String worldName,
            double x,
            double y,
            double z,
            String profile,
            long placedAtMs,
            long updatedAtMs) {
        public Placement {
            entityUuid = entityUuid == null ? "" : entityUuid;
            ownerUuid = ownerUuid == null ? "" : ownerUuid;
            originId = originId == null ? "" : originId;
            state = state == null ? STATE_ACTIVE : state;
            worldName = worldName == null ? "" : worldName;
            profile = profile == null || profile.isBlank() ? "normal" : profile;
        }

        public Placement withState(String newState, long nowMs) {
            return new Placement(
                    entityUuid, ownerUuid, originId, newState, worldName, x, y, z, profile, placedAtMs, nowMs);
        }
    }

    public record PlacementDraft(
            String provisionalEntityUuid,
            UUID ownerUuid,
            String originId,
            String worldName,
            double x,
            double y,
            double z,
            String profile) {
        public PlacementDraft {
            provisionalEntityUuid =
                    provisionalEntityUuid == null || provisionalEntityUuid.isBlank()
                            ? UUID.randomUUID().toString()
                            : provisionalEntityUuid;
            Objects.requireNonNull(ownerUuid, "ownerUuid");
            originId = originId == null ? "" : originId;
            worldName = worldName == null ? "" : worldName;
            profile = profile == null || profile.isBlank() ? "normal" : profile;
        }
    }

    public record LedgerMeta(
            String backfillStatus, String verifiedWorldsJson, String verifiedAtUtcOrNull, String verifiedByOrNull) {
        public LedgerMeta {
            backfillStatus = backfillStatus == null ? BACKFILL_UNVERIFIED : backfillStatus;
            verifiedWorldsJson = verifiedWorldsJson == null ? "[]" : verifiedWorldsJson;
        }

        public boolean backfillComplete() {
            return BACKFILL_COMPLETE.equals(backfillStatus);
        }
    }

    public record ResolutionAudit(
            String auditId,
            String dummyEntityUuid,
            String ownerUuidOrNull,
            String originIdOrNull,
            String fromState,
            String resolution,
            String evidenceId,
            String actor,
            long createdAtMs) {}

    private final Path dbFile;
    private final boolean newlyCreated;
    private final ThreadPoolExecutor worker;
    private volatile Connection connection;
    private volatile boolean closed;

    public TrainingDummyPlacementStore(Path dbFile) {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        this.newlyCreated = !Files.exists(this.dbFile);
        this.worker =
                new ThreadPoolExecutor(
                        1,
                        1,
                        0L,
                        TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<>(WORKER_QUEUE_CAPACITY),
                        runnable -> {
                            Thread thread = new Thread(runnable, "fugu-combat-dummy-ledger");
                            thread.setDaemon(true);
                            return thread;
                        },
                        new ThreadPoolExecutor.AbortPolicy());
        try {
            worker.execute(
                    () -> {
                        try {
                            ensureConnection();
                        } catch (RuntimeException | SQLException ex) {
                            LOGGER.log(Level.WARNING, "training-dummies.db init failed; will retry on first use", ex);
                        }
                    });
        } catch (RejectedExecutionException ignored) {
            // Worker queue is empty at construction; defensive only.
        }
    }

    public Path dbFile() {
        return dbFile;
    }

    /** True when the database file did not exist at construction (first-install heuristic input). */
    public boolean wasNewlyCreated() {
        return newlyCreated;
    }

    public boolean isClosed() {
        return closed;
    }

    // -------------------------------------------------------------------------------------------------
    // TrainingDummyLedgerService SPI (source 1 of the ownership union)
    // -------------------------------------------------------------------------------------------------

    @Override
    public CompletableFuture<PlacedDummySnapshot> inspectPlacedDummyOriginsAsync(UUID playerUuid) {
        if (closed || playerUuid == null) {
            return CompletableFuture.completedFuture(PlacedDummySnapshot.unavailable());
        }
        return supply(
                        () -> {
                            LedgerMeta meta = readMeta();
                            List<Placement> rows = listByOwnerInternal(playerUuid.toString());
                            boolean pending =
                                    rows.stream()
                                            .anyMatch(
                                                    row ->
                                                            STATE_PLACING.equals(row.state())
                                                                    || STATE_REMOVING.equals(row.state()));
                            Set<String> origins = new LinkedHashSet<>();
                            for (Placement row : rows) {
                                if (!row.originId().isBlank()) {
                                    origins.add(row.originId());
                                }
                            }
                            return new PlacedDummySnapshot(meta.backfillComplete(), pending, origins);
                        })
                .exceptionally(ex -> PlacedDummySnapshot.unavailable());
    }

    // -------------------------------------------------------------------------------------------------
    // Async store operations (worker-confined)
    // -------------------------------------------------------------------------------------------------

    public CompletableFuture<LedgerMeta> metaAsync() {
        return supply(this::readMeta);
    }

    public CompletableFuture<List<Placement>> listPendingTransitionsAsync() {
        return supply(
                () ->
                        query(
                                "SELECT * FROM training_dummy_placements WHERE state IN (?, ?) ORDER BY placed_at_ms",
                                statement -> {
                                    statement.setString(1, STATE_PLACING);
                                    statement.setString(2, STATE_REMOVING);
                                }));
    }

    public CompletableFuture<List<Placement>> listByOwnerAsync(UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return supply(() -> listByOwnerInternal(ownerUuid.toString()));
    }

    public CompletableFuture<Optional<Placement>> findByEntityUuidAsync(UUID entityUuid) {
        Objects.requireNonNull(entityUuid, "entityUuid");
        return supply(
                () -> {
                    List<Placement> rows =
                            query(
                                    "SELECT * FROM training_dummy_placements WHERE dummy_entity_uuid = ?",
                                    statement -> statement.setString(1, entityUuid.toString()));
                    return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
                });
    }

    /**
     * Owner-scoped origin search: the owner UUID condition is mandatory so one player's row can
     * never be matched through another player's identical origin key.
     */
    public CompletableFuture<Optional<Placement>> findByEntityOrOriginAsync(
            String entityUuid, String originId, UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return supply(
                () ->
                        findByEntityOrOriginInternal(
                                entityUuid, originId, ownerUuid.toString()));
    }

    /**
     * Inserts a {@code PLACING} row when the backfill gate is complete, the owner has no pending
     * transition, and the owner's placed count is below the fixed cap of 2.
     */
    public CompletableFuture<Boolean> beginPlacingAsync(PlacementDraft draft) {
        Objects.requireNonNull(draft, "draft");
        return supply(
                () ->
                        inTransaction(
                                () -> {
                                    if (!readMeta().backfillComplete()) {
                                        return false;
                                    }
                                    List<Placement> rows =
                                            listByOwnerInternal(draft.ownerUuid().toString());
                                    boolean pending =
                                            rows.stream()
                                                    .anyMatch(
                                                            row ->
                                                                    STATE_PLACING.equals(row.state())
                                                                            || STATE_REMOVING.equals(row.state()));
                                    // Fixed cap is row-count based (ACTIVE + PLACING + REMOVING
                                    // rows), not distinct-origin based: duplicate rows sharing one
                                    // originKey still occupy placement slots and must block a
                                    // third placement.
                                    if (pending || rows.size() >= MAX_DUMMIES_PER_PLAYER) {
                                        return false;
                                    }
                                    long now = System.currentTimeMillis();
                                    try (PreparedStatement statement =
                                            connection()
                                                    .prepareStatement(
                                                            "INSERT INTO training_dummy_placements(dummy_entity_uuid, owner_uuid, origin_id, state, world_name, x, y, z, profile, placed_at_ms, updated_at_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                                        statement.setString(1, draft.provisionalEntityUuid());
                                        statement.setString(2, draft.ownerUuid().toString());
                                        statement.setString(3, draft.originId());
                                        statement.setString(4, STATE_PLACING);
                                        statement.setString(5, draft.worldName());
                                        statement.setDouble(6, draft.x());
                                        statement.setDouble(7, draft.y());
                                        statement.setDouble(8, draft.z());
                                        statement.setString(9, draft.profile());
                                        statement.setLong(10, now);
                                        statement.setLong(11, now);
                                        return statement.executeUpdate() == 1;
                                    }
                                }));
    }

    /** Promotes a {@code PLACING} row to {@code ACTIVE}, re-keying it to the real entity UUID. */
    public CompletableFuture<Boolean> activatePlacingAsync(
            String provisionalEntityUuid, UUID actualEntityUuid, UUID ownerUuid) {
        Objects.requireNonNull(actualEntityUuid, "actualEntityUuid");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return supply(
                () ->
                        executeUpdate(
                                "UPDATE training_dummy_placements SET dummy_entity_uuid = ?, state = ?, updated_at_ms = ? WHERE dummy_entity_uuid = ? AND owner_uuid = ? AND state = ?",
                                statement -> {
                                    statement.setString(1, actualEntityUuid.toString());
                                    statement.setString(2, STATE_ACTIVE);
                                    statement.setLong(3, System.currentTimeMillis());
                                    statement.setString(4, provisionalEntityUuid);
                                    statement.setString(5, ownerUuid.toString());
                                    statement.setString(6, STATE_PLACING);
                                })
                                == 1);
    }

    /**
     * Deletes a {@code PLACING} row (startup resolution: entity absent, item confirmed in
     * inventory). The owner UUID condition is mandatory.
     */
    public CompletableFuture<Boolean> deletePlacingAsync(String entityUuid, UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return supply(
                () ->
                        executeUpdate(
                                        "DELETE FROM training_dummy_placements WHERE dummy_entity_uuid = ? AND owner_uuid = ? AND state = ?",
                                        statement -> {
                                            statement.setString(1, entityUuid);
                                            statement.setString(2, ownerUuid.toString());
                                            statement.setString(3, STATE_PLACING);
                                        })
                                == 1);
    }

    /** Transitions the owner's row matched by entity UUID (preferred) or origin to {@code REMOVING}. */
    public CompletableFuture<Optional<Placement>> beginRemovingAsync(
            String entityUuid, String originId, UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return supply(
                () ->
                        inTransaction(
                                () -> {
                                    Optional<Placement> found =
                                            findByEntityOrOriginInternal(
                                                    entityUuid, originId, ownerUuid.toString());
                                    if (found.isEmpty()) {
                                        return Optional.empty();
                                    }
                                    Placement row = found.get();
                                    if (!STATE_ACTIVE.equals(row.state())
                                            && !STATE_PLACING.equals(row.state())) {
                                        return Optional.empty();
                                    }
                                    String actualKey =
                                            entityUuid == null || entityUuid.isBlank()
                                                    ? row.entityUuid()
                                                    : entityUuid;
                                    int updated =
                                            executeUpdateInternal(
                                                    "UPDATE training_dummy_placements SET dummy_entity_uuid = ?, state = ?, updated_at_ms = ? WHERE dummy_entity_uuid = ?",
                                                    statement -> {
                                                        statement.setString(1, actualKey);
                                                        statement.setString(2, STATE_REMOVING);
                                                        statement.setLong(3, System.currentTimeMillis());
                                                        statement.setString(4, row.entityUuid());
                                                    });
                                    if (updated != 1) {
                                        return Optional.empty();
                                    }
                                    return Optional.of(
                                            row.withState(STATE_REMOVING, System.currentTimeMillis()));
                                }));
    }

    /** Restores a {@code REMOVING} row back to {@code ACTIVE} (startup resolution / pickup abort). */
    public CompletableFuture<Boolean> restoreActiveAsync(
            String entityUuid, String originId, UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return supply(
                () ->
                        executeUpdateWithEntityOrOrigin(
                                        "UPDATE training_dummy_placements SET state = ?, updated_at_ms = ? WHERE dummy_entity_uuid = ? AND state = ?",
                                        STATE_ACTIVE,
                                        entityUuid,
                                        originId,
                                        ownerUuid.toString(),
                                        STATE_REMOVING));
    }

    /** Deletes a {@code REMOVING} row after the pickup save confirmation (frees the placement slot). */
    public CompletableFuture<Boolean> completeRemovingAsync(
            String entityUuid, String originId, UUID ownerUuid) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        return supply(
                () ->
                        executeUpdateWithEntityOrOrigin(
                                        "DELETE FROM training_dummy_placements WHERE dummy_entity_uuid = ? AND state = ?",
                                        null,
                                        entityUuid,
                                        originId,
                                        ownerUuid.toString(),
                                        STATE_REMOVING));
    }

    /** Inserts or refreshes an {@code ACTIVE} row (backfill import / chunk-load registration). */
    public CompletableFuture<Boolean> upsertActiveAsync(Placement placement) {
        Objects.requireNonNull(placement, "placement");
        return supply(
                () -> {
                    // A stand whose owner PDC is missing (all-zero sentinel) stays unverified:
                    // it is never imported into the ledger under the sentinel owner.
                    if (isMissingOwner(placement.ownerUuid())) {
                        return false;
                    }
                    return inTransaction(
                            () -> {
                                upsertActiveInternal(placement.withState(STATE_ACTIVE, System.currentTimeMillis()));
                                return true;
                            });
                });
    }

    /** True for a blank/unparseable/all-zero owner string (owner PDC missing sentinel). */
    static boolean isMissingOwner(String ownerUuid) {
        if (ownerUuid == null || ownerUuid.isBlank()) {
            return true;
        }
        try {
            UUID parsed = UUID.fromString(ownerUuid.trim());
            return parsed.getMostSignificantBits() == 0L && parsed.getLeastSignificantBits() == 0L;
        } catch (IllegalArgumentException ex) {
            return true;
        }
    }

    /**
     * Completes the legacy backfill gate in one transaction: imports every scanned placement as
     * {@code ACTIVE} and flips {@code placement_ledger_meta} to {@code COMPLETE}.
     */
    public CompletableFuture<Integer> completeBackfillAsync(
            Collection<Placement> found, String verifiedWorldsJson, String verifiedBy) {
        List<Placement> safeFound = found == null ? List.of() : List.copyOf(found);
        return supply(
                () ->
                        inTransaction(
                                () -> {
                                    // An individual whose owner PDC is missing stays unverified:
                                    // the whole completion aborts (rolled back) instead of flipping
                                    // the gate to COMPLETE under the all-zero sentinel owner.
                                    for (Placement placement : safeFound) {
                                        if (isMissingOwner(placement.ownerUuid())
                                                || placement.entityUuid().isBlank()) {
                                            throw new IllegalStateException(
                                                    "backfill placement has unverified owner (entity="
                                                            + placement.entityUuid()
                                                            + "); gate stays UNVERIFIED_LEGACY");
                                        }
                                    }
                                    long now = System.currentTimeMillis();
                                    for (Placement placement : safeFound) {
                                        upsertActiveInternal(
                                                placement.withState(STATE_ACTIVE, now));
                                        if (!placement.originId().isBlank()) {
                                            try (PreparedStatement statement =
                                                    connection()
                                                            .prepareStatement(
                                                                    "DELETE FROM training_dummy_placements WHERE origin_id = ? AND owner_uuid = ? AND state = ? AND dummy_entity_uuid != ?")) {
                                                statement.setString(1, placement.originId());
                                                statement.setString(2, placement.ownerUuid());
                                                statement.setString(3, STATE_PLACING);
                                                statement.setString(4, placement.entityUuid());
                                                statement.executeUpdate();
                                            }
                                        }
                                    }
                                    String verifiedAt = Instant.now().toString();
                                    int updated =
                                            executeUpdateInternal(
                                                    "UPDATE placement_ledger_meta SET backfill_status = ?, verified_worlds_json = ?, verified_at_utc = ?, verified_by = ? WHERE ledger_version = ?",
                                                    statement -> {
                                                        statement.setString(1, BACKFILL_COMPLETE);
                                                        statement.setString(
                                                                2,
                                                                verifiedWorldsJson == null
                                                                        ? "[]"
                                                                        : verifiedWorldsJson);
                                                        statement.setString(3, verifiedAt);
                                                        statement.setString(
                                                                4, verifiedBy == null ? "" : verifiedBy);
                                                        statement.setInt(5, LEDGER_VERSION);
                                                    });
                                    if (updated == 0) {
                                        try (PreparedStatement statement =
                                                connection()
                                                        .prepareStatement(
                                                                "INSERT INTO placement_ledger_meta(ledger_version, backfill_status, verified_worlds_json, verified_at_utc, verified_by) VALUES (?, ?, ?, ?, ?)")) {
                                            statement.setInt(1, LEDGER_VERSION);
                                            statement.setString(2, BACKFILL_COMPLETE);
                                            statement.setString(
                                                    3, verifiedWorldsJson == null ? "[]" : verifiedWorldsJson);
                                            statement.setString(4, verifiedAt);
                                            statement.setString(5, verifiedBy == null ? "" : verifiedBy);
                                            statement.executeUpdate();
                                        }
                                    }
                                    return safeFound.size();
                                }));
    }

    /**
     * Admin audit resolution for an ambiguous {@code PLACING}/{@code REMOVING} hold (design §2.1):
     * writes the audit row and applies the resolution in the same transaction.
     */
    public CompletableFuture<Boolean> resolvePendingAdminAsync(
            String entityUuidOrOrigin, Resolution resolution, String evidenceId, String actor) {
        Objects.requireNonNull(resolution, "resolution");
        Objects.requireNonNull(evidenceId, "evidenceId");
        return supply(
                () ->
                        inTransaction(
                                () -> {
                                    // Admin resolution is entity-UUID scoped only (the command
                                    // layer supplies a UUID): an origin-only argument never matches
                                    // across owners, so origin searches always carry an owner.
                                    Optional<Placement> found =
                                            findByEntityUuidInternal(entityUuidOrOrigin);
                                    if (found.isEmpty()) {
                                        return false;
                                    }
                                    Placement row = found.get();
                                    long now = System.currentTimeMillis();
                                    try (PreparedStatement statement =
                                            connection()
                                                    .prepareStatement(
                                                            "INSERT INTO training_dummy_resolution_audit(audit_id, dummy_entity_uuid, owner_uuid, origin_id, from_state, resolution, evidence_id, actor, created_at_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                                        statement.setString(1, UUID.randomUUID().toString());
                                        statement.setString(2, row.entityUuid());
                                        statement.setString(3, row.ownerUuid());
                                        statement.setString(4, row.originId());
                                        statement.setString(5, row.state());
                                        statement.setString(6, resolution.name());
                                        statement.setString(7, evidenceId);
                                        statement.setString(8, actor == null ? "" : actor);
                                        statement.setLong(9, now);
                                        statement.executeUpdate();
                                    }
                                    if (resolution == Resolution.CONFIRM_REMOVED) {
                                        executeUpdateInternal(
                                                "DELETE FROM training_dummy_placements WHERE dummy_entity_uuid = ?",
                                                statement ->
                                                        statement.setString(1, row.entityUuid()));
                                    } else {
                                        String resolvedUuid;
                                        try {
                                            resolvedUuid =
                                                    UUID.fromString(entityUuidOrOrigin).toString();
                                        } catch (RuntimeException ignored) {
                                            // Caller passed an origin key; keep the row key.
                                            resolvedUuid = row.entityUuid();
                                        }
                                        final String actualUuid = resolvedUuid;
                                        executeUpdateInternal(
                                                "UPDATE training_dummy_placements SET dummy_entity_uuid = ?, state = ?, updated_at_ms = ? WHERE dummy_entity_uuid = ?",
                                                statement -> {
                                                    statement.setString(1, actualUuid);
                                                    statement.setString(2, STATE_ACTIVE);
                                                    statement.setLong(3, now);
                                                    statement.setString(4, row.entityUuid());
                                                });
                                    }
                                    return true;
                                }));
    }

    public CompletableFuture<List<ResolutionAudit>> listResolutionAuditsAsync() {
        return supply(
                () -> {
                    List<ResolutionAudit> out = new ArrayList<>();
                    try (PreparedStatement statement =
                                    connection()
                                            .prepareStatement(
                                                    "SELECT audit_id, dummy_entity_uuid, owner_uuid, origin_id, from_state, resolution, evidence_id, actor, created_at_ms FROM training_dummy_resolution_audit ORDER BY created_at_ms");
                            ResultSet rs = statement.executeQuery()) {
                        while (rs.next()) {
                            out.add(
                                    new ResolutionAudit(
                                            rs.getString(1),
                                            rs.getString(2),
                                            rs.getString(3),
                                            rs.getString(4),
                                            rs.getString(5),
                                            rs.getString(6),
                                            rs.getString(7),
                                            rs.getString(8),
                                            rs.getLong(9)));
                        }
                    }
                    return out;
                });
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        worker.shutdown();
        try {
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            worker.shutdownNow();
        }
        Connection conn = connection;
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // Nothing useful to do while closing.
            }
            connection = null;
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Worker plumbing (all Connection access happens on the worker thread only)
    // -------------------------------------------------------------------------------------------------

    private interface SqlCallable<T> {
        T call() throws Exception;
    }

    private interface StatementBinder {
        void bind(PreparedStatement statement) throws SQLException;
    }

    private <T> CompletableFuture<T> supply(SqlCallable<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closed) {
            future.completeExceptionally(new IllegalStateException("training dummy ledger is closed"));
            return future;
        }
        try {
            worker.execute(
                    () -> {
                        try {
                            future.complete(task.call());
                        } catch (Exception ex) {
                            future.completeExceptionally(ex);
                        }
                    });
        } catch (RejectedExecutionException ex) {
            future.completeExceptionally(ex);
        }
        return future;
    }

    private Connection connection() throws SQLException {
        Connection conn = connection;
        if (conn == null) {
            conn = ensureConnection();
        }
        return conn;
    }

    private Connection ensureConnection() throws SQLException {
        Connection existing = connection;
        if (existing != null && !existing.isClosed()) {
            return existing;
        }
        try {
            Path parent = dbFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException ex) {
            throw new SQLException("cannot create training-dummies.db directory", ex);
        }
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ex) {
            throw new SQLException("sqlite-jdbc driver unavailable for training-dummies.db", ex);
        }
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
        try (Statement statement = conn.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("PRAGMA synchronous=FULL");
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute(
                    """
                    CREATE TABLE IF NOT EXISTS placement_ledger_meta (
                      ledger_version INTEGER PRIMARY KEY,
                      backfill_status TEXT NOT NULL CHECK(backfill_status IN ('UNVERIFIED_LEGACY','COMPLETE')),
                      verified_worlds_json TEXT NOT NULL,
                      verified_at_utc TEXT,
                      verified_by TEXT
                    )
                    """);
            statement.execute(
                    """
                    CREATE TABLE IF NOT EXISTS training_dummy_placements (
                      dummy_entity_uuid TEXT PRIMARY KEY,
                      owner_uuid TEXT NOT NULL,
                      origin_id TEXT NOT NULL,
                      state TEXT NOT NULL CHECK(state IN ('PLACING','ACTIVE','REMOVING')),
                      world_name TEXT NOT NULL,
                      x REAL,
                      y REAL,
                      z REAL,
                      profile TEXT NOT NULL,
                      placed_at_ms INTEGER NOT NULL,
                      updated_at_ms INTEGER NOT NULL
                    )
                    """);
            statement.execute(
                    """
                    CREATE TABLE IF NOT EXISTS training_dummy_resolution_audit (
                      audit_id TEXT PRIMARY KEY,
                      dummy_entity_uuid TEXT NOT NULL,
                      owner_uuid TEXT,
                      origin_id TEXT,
                      from_state TEXT NOT NULL,
                      resolution TEXT NOT NULL,
                      evidence_id TEXT NOT NULL,
                      actor TEXT NOT NULL,
                      created_at_ms INTEGER NOT NULL
                    )
                    """);
            statement.execute(
                    """
                    INSERT OR IGNORE INTO placement_ledger_meta(ledger_version, backfill_status, verified_worlds_json, verified_at_utc, verified_by)
                    VALUES (1, 'UNVERIFIED_LEGACY', '[]', NULL, NULL)
                    """);
        } catch (SQLException ex) {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // Preserve the original failure.
            }
            throw ex;
        }
        connection = conn;
        return conn;
    }

    private <T> T inTransaction(SqlCallable<T> task) throws Exception {
        Connection conn = connection();
        boolean previousAutoCommit = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            T result = task.call();
            conn.commit();
            return result;
        } catch (Exception ex) {
            try {
                conn.rollback();
            } catch (SQLException rollbackEx) {
                LOGGER.log(Level.WARNING, "training dummy ledger rollback failed", rollbackEx);
            }
            throw ex;
        } finally {
            conn.setAutoCommit(previousAutoCommit);
        }
    }

    private LedgerMeta readMeta() throws SQLException {
        try (PreparedStatement statement =
                        connection()
                                .prepareStatement(
                                        "SELECT backfill_status, verified_worlds_json, verified_at_utc, verified_by FROM placement_ledger_meta WHERE ledger_version = ?");
                ) {
            statement.setInt(1, LEDGER_VERSION);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    return new LedgerMeta(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4));
                }
            }
        }
        return new LedgerMeta(BACKFILL_UNVERIFIED, "[]", null, null);
    }

    private List<Placement> listByOwnerInternal(String ownerUuid) throws SQLException {
        return query(
                "SELECT * FROM training_dummy_placements WHERE owner_uuid = ? ORDER BY placed_at_ms",
                statement -> statement.setString(1, ownerUuid));
    }

    /**
     * Owner-scoped lookup: {@code ownerUuid} is mandatory whenever an origin is matched, so a
     * shared origin key can never resolve to another player's row.
     */
    private Optional<Placement> findByEntityOrOriginInternal(
            String entityUuid, String originId, String ownerUuid) throws SQLException {
        List<Placement> rows =
                query(
                        "SELECT * FROM training_dummy_placements WHERE owner_uuid = ? AND (dummy_entity_uuid = ? OR origin_id = ?) ORDER BY placed_at_ms DESC",
                        statement -> {
                            statement.setString(1, ownerUuid == null ? "" : ownerUuid);
                            statement.setString(2, entityUuid == null ? "" : entityUuid);
                            statement.setString(3, originId == null ? "" : originId);
                        });
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private Optional<Placement> findByEntityUuidInternal(String entityUuid) throws SQLException {
        List<Placement> rows =
                query(
                        "SELECT * FROM training_dummy_placements WHERE dummy_entity_uuid = ? ORDER BY placed_at_ms DESC",
                        statement ->
                                statement.setString(1, entityUuid == null ? "" : entityUuid));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private void upsertActiveInternal(Placement placement) throws SQLException {
        if (!placement.originId().isBlank()) {
            // A provisional PLACING row for the same origin of the same owner is superseded by
            // the real entity row.
            try (PreparedStatement statement =
                    connection()
                            .prepareStatement(
                                    "DELETE FROM training_dummy_placements WHERE origin_id = ? AND owner_uuid = ? AND state = ? AND dummy_entity_uuid != ?")) {
                statement.setString(1, placement.originId());
                statement.setString(2, placement.ownerUuid());
                statement.setString(3, STATE_PLACING);
                statement.setString(4, placement.entityUuid());
                statement.executeUpdate();
            }
        }
        try (PreparedStatement statement =
                connection()
                        .prepareStatement(
                                """
                                INSERT INTO training_dummy_placements(dummy_entity_uuid, owner_uuid, origin_id, state, world_name, x, y, z, profile, placed_at_ms, updated_at_ms)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                ON CONFLICT(dummy_entity_uuid) DO UPDATE SET
                                  owner_uuid = excluded.owner_uuid,
                                  origin_id = excluded.origin_id,
                                  state = excluded.state,
                                  world_name = excluded.world_name,
                                  x = excluded.x,
                                  y = excluded.y,
                                  z = excluded.z,
                                  profile = excluded.profile,
                                  updated_at_ms = excluded.updated_at_ms
                                """)) {
            statement.setString(1, placement.entityUuid());
            statement.setString(2, placement.ownerUuid());
            statement.setString(3, placement.originId());
            statement.setString(4, STATE_ACTIVE);
            statement.setString(5, placement.worldName());
            statement.setDouble(6, placement.x());
            statement.setDouble(7, placement.y());
            statement.setDouble(8, placement.z());
            statement.setString(9, placement.profile());
            statement.setLong(10, placement.placedAtMs() > 0 ? placement.placedAtMs() : System.currentTimeMillis());
            statement.setLong(11, placement.updatedAtMs() > 0 ? placement.updatedAtMs() : System.currentTimeMillis());
            statement.executeUpdate();
        }
    }

    private int executeUpdate(String sql, StatementBinder binder) throws SQLException {
        return executeUpdateInternal(sql, binder);
    }

    private int executeUpdateInternal(String sql, StatementBinder binder) throws SQLException {
        try (PreparedStatement statement = connection().prepareStatement(sql)) {
            binder.bind(statement);
            return statement.executeUpdate();
        }
    }

    private boolean executeUpdateWithEntityOrOrigin(
            String sql,
            String stateParamOrNull,
            String entityUuid,
            String originId,
            String ownerUuid,
            String requiredState)
            throws Exception {
        return inTransaction(
                () -> {
                    Optional<Placement> found =
                            findByEntityOrOriginInternal(entityUuid, originId, ownerUuid);
                    if (found.isEmpty() || !requiredState.equals(found.get().state())) {
                        return false;
                    }
                    int updated =
                            executeUpdateInternal(
                                    sql,
                                    statement -> {
                                        int index = 1;
                                        if (stateParamOrNull != null) {
                                            statement.setString(index++, stateParamOrNull);
                                            statement.setLong(index++, System.currentTimeMillis());
                                        }
                                        statement.setString(index++, found.get().entityUuid());
                                        statement.setString(index, requiredState);
                                    });
                    return updated == 1;
                });
    }

    private List<Placement> query(String sql, StatementBinder binder) throws SQLException {
        List<Placement> out = new ArrayList<>();
        try (PreparedStatement statement = connection().prepareStatement(sql)) {
            binder.bind(statement);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    out.add(
                            new Placement(
                                    rs.getString("dummy_entity_uuid"),
                                    rs.getString("owner_uuid"),
                                    rs.getString("origin_id"),
                                    rs.getString("state"),
                                    rs.getString("world_name"),
                                    rs.getDouble("x"),
                                    rs.getDouble("y"),
                                    rs.getDouble("z"),
                                    rs.getString("profile"),
                                    rs.getLong("placed_at_ms"),
                                    rs.getLong("updated_at_ms")));
                }
            }
        }
        return out;
    }
}
