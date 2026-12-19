package dev.fugu.qol;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Single-writer SQLite store for {@code plugins/FuguQoL/qol.db} (B-243a §4.1).
 *
 * <p>Invariants: WAL + {@code synchronous=FULL} + {@code busy_timeout=5000} + {@code foreign_keys=ON};
 * {@code user_version=1} is set only for a brand-new database (other existing values fail closed);
 * exactly one dedicated writer thread owns the {@link Connection} (opened and closed on that thread,
 * close is guaranteed by a poison pill that no queue-full / shutdownNow path can discard). A bounded
 * public queue of {@value #QUEUE_CAPACITY} rejects work fail-closed (health {@code DEGRADED}) instead
 * of blocking the main thread. {@link #onDisable()} performs a single 5,000&nbsp;ms bounded stop:
 * a drain barrier shortens {@code busy_timeout}, Step-3 conditions are evaluated, and only then is
 * the {@code clean_shutdown} marker written (update count 1, inside the drain deadline).
 */
public final class QolDatabase {

    public static final int QUEUE_CAPACITY = 512;
    public static final long SHUTDOWN_DEADLINE_MS = 5_000L;
    public static final String DB_FILE_NAME = "qol.db";

    /** Canonical §4.1-§4.3 + §3.2 table set (exactly 18 tables; no mirror/shorthand tables). */
    public static final Set<String> CANONICAL_TABLES =
            Set.of(
                    "runtime_meta",
                    "qol_ops",
                    "qol_ops_audit",
                    "concrete_mix_ops",
                    "concrete_mix_drop_events",
                    "qol_world_epochs",
                    "creeper_chunk_provenance",
                    "creeper_explosion_batches",
                    "creeper_restore_cells",
                    "chunk_loaders",
                    "pending_loader_returns",
                    "dragon_encounters",
                    "dragon_damage_hits",
                    "dragon_crystal_breaks",
                    "dragon_payouts",
                    "player_prefs",
                    "player_beds",
                    "player_bed_meta");

    /**
     * Canonical column set per table (mirrors {@link #DDL} exactly). Existing {@code user_version=1}
     * databases are verified against this via {@code PRAGMA table_info} and brand-new creations are
     * verified against it inside the creation transaction before commit.
     */
    public static final Map<String, Set<String>> CANONICAL_COLUMNS =
            Map.ofEntries(
                    Map.entry(
                            "runtime_meta",
                            Set.of("boot_gen", "boot_id", "jvm_pid", "jvm_start_ms", "clean_shutdown", "clean_shutdown_ms")),
                    Map.entry(
                            "qol_ops",
                            Set.of(
                                    "op_id", "op_type", "actor_uuid", "owner_uuid", "session_id", "target_key",
                                    "world_folder_relpath", "world_min_y", "world_max_y", "coord_op_gen",
                                    "superseded_by_op_id", "op_gen", "boot_gen", "before_snapshot",
                                    "expected_after_snapshot", "live_after_snapshot",
                                    "external_mutation_candidate_json", "observed_external_after_snapshot",
                                    "player_dat_state", "world_entity_state", "verified_evidence_hash", "status",
                                    "note", "created_ms", "updated_ms")),
                    Map.entry(
                            "qol_ops_audit",
                            Set.of(
                                    "audit_id", "op_id", "resolver_uuid", "decision", "core_evidence_hash", "note",
                                    "before_evidence", "live_evidence", "resolved_ms")),
                    Map.entry(
                            "concrete_mix_ops",
                            Set.of(
                                    "op_id", "mode", "cauldron_world_uuid", "cauldron_x", "cauldron_y", "cauldron_z",
                                    "before_water_level", "after_water_level", "source_owner_uuid",
                                    "source_item_entity_uuid", "source_item_gen", "source_material",
                                    "source_before_count", "consumed_count", "inv_added_count", "dropped_count",
                                    "remaining_world_count", "result_material", "result_drop_entity_uuid",
                                    "drop_tracking_id", "drop_state")),
                    Map.entry(
                            "concrete_mix_drop_events",
                            Set.of(
                                    "event_id", "op_id", "seq", "delta_count", "remaining_count", "recipient_uuid",
                                    "bag_deltas_json", "channel", "recipient_save_state", "created_ms")),
                    Map.entry(
                            "qol_world_epochs",
                            Set.of("world_uuid", "world_provenance_epoch", "updated_ms")),
                    Map.entry(
                            "creeper_chunk_provenance",
                            Set.of(
                                    "world_uuid", "chunk_x", "chunk_z", "origin_boot_gen", "origin_world_epoch",
                                    "cell_count", "compressed_block_map_blob", "sealed_ms")),
                    Map.entry(
                            "creeper_explosion_batches",
                            Set.of(
                                    "op_id", "world_uuid", "captured_coords_json",
                                    "co_exploded_non_captured_coords_json", "created_ms")),
                    Map.entry(
                            "creeper_restore_cells",
                            Set.of(
                                    "cell_op_id", "op_id", "world_uuid", "world_folder_relpath", "chunk_x", "chunk_z",
                                    "x", "y", "z", "origin_block_data", "capture_boot_gen", "capture_world_epoch",
                                    "capture_chunk_session_seq", "capture_cell_gen", "removed_cell_gen",
                                    "restored_cell_gen", "retry_count", "status", "restore_due_ms", "updated_ms")),
                    Map.entry(
                            "chunk_loaders",
                            Set.of(
                                    "loader_id", "owner_uuid", "world_uuid", "world_folder_relpath", "chunk_x",
                                    "chunk_z", "block_x", "block_y", "block_z", "status", "remaining_ms",
                                    "runtime_gen", "checkpoint_seq", "break_game_time", "last_op_id", "created_ms",
                                    "updated_ms")),
                    Map.entry(
                            "pending_loader_returns",
                            Set.of(
                                    "claim_id", "loader_id", "owner_uuid", "status", "claim_gen", "claim_op_id",
                                    "created_ms", "updated_ms")),
                    Map.entry(
                            "dragon_encounters",
                            Set.of(
                                    "encounter_id", "dragon_uuid", "world_uuid", "boot_gen", "origin_verified",
                                    "initial_hp", "final_hp", "total_healing", "gross_hp_drop",
                                    "attributed_player_damage_total", "unknown_non_player_damage_total",
                                    "unexplained_hp_drop", "attributed_crystal_count", "unknown_crystal_count",
                                    "final_hit_seq", "tracking_gap", "status", "top5_json", "started_ms",
                                    "updated_ms")),
                    Map.entry(
                            "dragon_damage_hits",
                            Set.of(
                                    "encounter_id", "hit_seq", "actor_uuid", "attribution_kind", "raw_final_damage",
                                    "effective_hp_drop", "tick", "cause")),
                    Map.entry(
                            "dragon_crystal_breaks",
                            Set.of("encounter_id", "crystal_uuid", "actor_uuid", "attribution_kind", "tick")),
                    Map.entry(
                            "dragon_payouts",
                            Set.of(
                                    "payout_id", "qol_op_id", "encounter_id", "rank", "player_uuid", "currency_id",
                                    "sink_account_id", "amount_minor", "idempotency_key", "reason", "payload_hash",
                                    "dispatch_attempt_id", "dispatch_jvm_pid", "dispatch_jvm_start_ms",
                                    "dispatch_invoked_ms", "core_deployment_id", "core_control_epoch",
                                    "core_operation_id", "initial_response_code", "initial_response_status",
                                    "initial_response_replay", "status", "verified_evidence_hash", "created_ms",
                                    "updated_ms")),
                    Map.entry(
                            "player_prefs",
                            Set.of("player_uuid", "feature_key", "enabled", "pref_gen", "updated_ms")),
                    Map.entry(
                            "player_beds",
                            Set.of(
                                    "bed_id", "player_uuid", "world_uuid", "x", "y", "z", "updated_ms", "bed_gen")),
                    Map.entry(
                            "player_bed_meta",
                            Set.of("player_uuid", "latest_bed_gen")));

    /** A required explicit index: owning table, ordered columns, uniqueness and partialness. */
    public record ExpectedIndex(String table, List<String> columns, boolean unique, boolean partial) {}

    /** Explicit indexes declared in {@link #DDL}; verified via {@code PRAGMA index_list}/{@code index_info}. */
    public static final Map<String, ExpectedIndex> CANONICAL_INDEXES =
            Map.of(
                    "idx_creeper_active_cell",
                    new ExpectedIndex("creeper_restore_cells", List.of("world_uuid", "x", "y", "z"), true, true),
                    "idx_loader_active_chunk",
                    new ExpectedIndex("chunk_loaders", List.of("world_uuid", "chunk_x", "chunk_z"), true, true),
                    "idx_loader_active_block",
                    new ExpectedIndex("chunk_loaders", List.of("world_uuid", "block_x", "block_y", "block_z"), true, true),
                    "idx_pending_return_active_loader",
                    new ExpectedIndex("pending_loader_returns", List.of("loader_id"), true, true));

    private static final Runnable POISON_PILL = () -> {};

    public enum DbHealth {
        HEALTHY,
        DEGRADED,
        CLOSED
    }

    @FunctionalInterface
    public interface SqlTask {
        void run(Connection connection) throws Exception;
    }

    @FunctionalInterface
    public interface SqlCallable<T> {
        T call(Connection connection) throws Exception;
    }

    public record Metrics(
            long txCount,
            int queueDepth,
            double writeP95Ms,
            double writeMaxMs,
            double txP95Ms,
            double txMaxMs,
            long errorCount,
            DbHealth dbHealth,
            long bootGen,
            String bootId) {}

    private enum TaskKind {
        INIT,
        PUBLIC,
        BARRIER,
        CLEAN_MARKER
    }

    private final Path dbFile;
    private final Logger logger;
    private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
    private final Object admissionLock = new Object();
    private final Object durationLock = new Object();
    private final AtomicBoolean opened = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final AtomicBoolean shutdownDone = new AtomicBoolean(false);
    private final AtomicBoolean poisonQueued = new AtomicBoolean(false);
    private final AtomicBoolean cleanWriteAllowed = new AtomicBoolean(true);
    private final AtomicBoolean shutdownTimedOut = new AtomicBoolean(false);
    private final AtomicLong shutdownGen = new AtomicLong(0L);
    private final AtomicLong txCount = new AtomicLong();
    private final AtomicLong errorCount = new AtomicLong();
    /** Infrastructure-only error tally: business failures (CAS/constraint/validation) count in
     * {@link #errorCount} for metrics but never block the clean-shutdown barrier or degrade health. */
    private final AtomicLong infrastructureErrorCount = new AtomicLong();
    private final AtomicInteger queuedPublicCount = new AtomicInteger(0);
    private final ConcurrentLinkedDeque<Double> writeDurationsMs = new ConcurrentLinkedDeque<>();
    private final AtomicInteger writeDurationCount = new AtomicInteger(0);
    private volatile DbHealth dbHealth = DbHealth.HEALTHY;
    private volatile Connection connection; // owned & closed by the writer thread
    private volatile Thread writerThread;
    private volatile boolean writerTerminated;
    private volatile boolean connectionCloseCompleted;
    private volatile CountDownLatch connectionCloseLatch = new CountDownLatch(1);
    private volatile String bootId;
    private volatile long bootGen;
    private volatile long previousBootGen;
    private volatile boolean previousCleanShutdown;
    private volatile long jvmPid;
    private volatile long jvmStartMs;
    private volatile CompletableFuture<Void> initFuture = new CompletableFuture<>();
    private volatile long shutdownDeadlineNanos;
    private volatile long drainDeadlineNanos;
    private volatile String sqliteCodeSourceCache;

    public QolDatabase(Path dbFile, Logger logger) {
        this.dbFile = dbFile.toAbsolutePath().normalize();
        this.logger = logger == null ? Logger.getLogger(QolDatabase.class.getName()) : logger;
    }

    public QolDatabase(Path dbFile) {
        this(dbFile, Logger.getLogger(QolDatabase.class.getName()));
    }

    /** Opens the DB on the writer thread (created schema + new {@code runtime_meta} boot row). Startup-only wait. */
    public void open() throws Exception {
        if (!opened.compareAndSet(false, true)) {
            return;
        }
        if (shuttingDown.get() || shutdownDone.get()) {
            opened.set(false);
            throw new IllegalStateException("qol.db is shutting down");
        }
        boolean initEnqueued = false;
        try {
            if (dbFile.getParent() != null) {
                Files.createDirectories(dbFile.getParent());
            }
            startWriterThreadIfNeeded();
            CompletableFuture<Void> task =
                    enqueueSql(
                            conn -> {
                                initializeConnection(conn);
                                return null;
                            },
                            false,
                            TaskKind.INIT,
                            false,
                            shutdownGen.get());
            initEnqueued = true;
            initFuture = task;
            task.get(10, TimeUnit.SECONDS);
            // A successful (re)open starts a clean session on the fresh writer generation:
            // clear the DEGRADED flag / error tally left by any earlier failed open attempt on
            // this instance, otherwise a repaired retry would stay degraded forever (and its
            // Step-3 barrier could never pass).
            dbHealth = DbHealth.HEALTHY;
            errorCount.set(0L);
            infrastructureErrorCount.set(0L);
        } catch (Exception ex) {
            // Never leave opened=true after a failed open: a retry must re-attempt honestly and
            // public submit() must reject work against a database that never opened.
            opened.set(false);
            dbHealth = DbHealth.DEGRADED;
            if (!initEnqueued) {
                errorCount.incrementAndGet();
                infrastructureErrorCount.incrementAndGet();
            }
            logger.log(Level.SEVERE, "qol.db 初期化に失敗しました: " + dbFile, ex);
            stopWriterAfterFailedOpen();
            throw ex;
        }
    }

    private void initializeConnection(Connection conn) throws Exception {
        connection = conn;
        int userVersion = readUserVersion(conn);
        Set<String> tables = readTableNames(conn);
        boolean brandNew = userVersion == 0 && tables.isEmpty();
        if (userVersion == 0 && !tables.isEmpty()) {
            throw new SQLException(
                    "qol.db user_version=0 but tables already exist (fail-closed): " + tables);
        }
        if (userVersion != 0 && userVersion != 1) {
            throw new SQLException("qol.db unsupported user_version=" + userVersion + " (expected 1, fail-closed)");
        }
        if (userVersion == 1 && !tables.equals(CANONICAL_TABLES)) {
            Set<String> missing = new LinkedHashSet<>(CANONICAL_TABLES);
            missing.removeAll(tables);
            Set<String> extra = new LinkedHashSet<>(tables);
            extra.removeAll(CANONICAL_TABLES);
            throw new SQLException(
                    "qol.db schema mismatch for user_version=1 (fail-closed): missing=" + missing + " extra=" + extra);
        }
        applyPragmas(conn);
        if (brandNew) {
            createSchemaAtomically(conn);
        } else {
            // Existing v1: table set was checked above; now also verify every canonical column
            // set (PRAGMA table_info) and every required explicit index (PRAGMA index_list).
            verifyCanonicalSchema(conn);
            // Existing v1 databases may still carry the old cell_count <= 2048 CHECK; relax it
            // to the current 4096 cap before any boot work (no-op for already-migrated DBs).
            migrateCreeperChunkProvenanceCellCountCheck(conn);
        }
        loadBootIdentity(conn);
    }

    private static int readUserVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static Set<String> readTableNames(Connection conn) throws SQLException {
        Set<String> names = new LinkedHashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")) {
            while (rs.next()) {
                names.add(rs.getString(1).toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    /**
     * Verifies the full canonical schema: the exact 18-table set, each table's exact column set
     * ({@code PRAGMA table_info}) and each required explicit index (owning table, column order,
     * uniqueness and partialness via {@code PRAGMA index_list} / {@code PRAGMA index_info}).
     * Any missing/extra table, column or index is a fail-closed {@link SQLException}.
     */
    private static void verifyCanonicalSchema(Connection conn) throws SQLException {
        Set<String> tables = readTableNames(conn);
        if (!tables.equals(CANONICAL_TABLES)) {
            Set<String> missing = new LinkedHashSet<>(CANONICAL_TABLES);
            missing.removeAll(tables);
            Set<String> extra = new LinkedHashSet<>(tables);
            extra.removeAll(CANONICAL_TABLES);
            throw new SQLException(
                    "qol.db schema mismatch (fail-closed): missing tables=" + missing + " extra tables=" + extra);
        }
        for (Map.Entry<String, Set<String>> entry : CANONICAL_COLUMNS.entrySet()) {
            Set<String> actualColumns = readColumnNames(conn, entry.getKey());
            if (!actualColumns.equals(entry.getValue())) {
                Set<String> missingColumns = new LinkedHashSet<>(entry.getValue());
                missingColumns.removeAll(actualColumns);
                Set<String> extraColumns = new LinkedHashSet<>(actualColumns);
                extraColumns.removeAll(entry.getValue());
                throw new SQLException(
                        "qol.db column mismatch for table "
                                + entry.getKey()
                                + " (fail-closed): missing columns="
                                + missingColumns
                                + " extra columns="
                                + extraColumns);
            }
        }
        Map<String, String> indexOwnerTable = new LinkedHashMap<>();
        Map<String, boolean[]> indexFlags = new LinkedHashMap<>(); // [unique, partial]
        for (String table : CANONICAL_TABLES) {
            readIndexList(conn, table, indexOwnerTable, indexFlags);
        }
        for (Map.Entry<String, ExpectedIndex> entry : CANONICAL_INDEXES.entrySet()) {
            String indexName = entry.getKey();
            ExpectedIndex expected = entry.getValue();
            String owner = indexOwnerTable.get(indexName);
            if (owner == null) {
                throw new SQLException(
                        "qol.db missing required index " + indexName + " on table " + expected.table() + " (fail-closed)");
            }
            if (!owner.equals(expected.table())) {
                throw new SQLException(
                        "qol.db index "
                                + indexName
                                + " is on table "
                                + owner
                                + " but must be on "
                                + expected.table()
                                + " (fail-closed)");
            }
            boolean[] flags = indexFlags.get(indexName);
            if (flags == null || flags[0] != expected.unique() || flags[1] != expected.partial()) {
                throw new SQLException(
                        "qol.db index "
                                + indexName
                                + " properties mismatch (fail-closed): expected unique="
                                + expected.unique()
                                + " partial="
                                + expected.partial());
            }
            List<String> actualColumns = readIndexColumns(conn, indexName);
            if (!actualColumns.equals(expected.columns())) {
                throw new SQLException(
                        "qol.db index "
                                + indexName
                                + " columns mismatch (fail-closed): expected="
                                + expected.columns()
                                + " actual="
                                + actualColumns);
            }
        }
    }

    private static Set<String> readColumnNames(Connection conn, String table) throws SQLException {
        if (!CANONICAL_TABLES.contains(table)) {
            throw new SQLException("qol.db internal error: non-canonical table in column check: " + table);
        }
        Set<String> names = new LinkedHashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info('" + table + "')")) {
            while (rs.next()) {
                names.add(rs.getString(2).toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    private static void readIndexList(
            Connection conn, String table, Map<String, String> ownerByIndex, Map<String, boolean[]> flagsByIndex)
            throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA index_list('" + table + "')")) {
            boolean hasPartialColumn = rs.getMetaData().getColumnCount() >= 5;
            while (rs.next()) {
                String indexName = rs.getString(2).toLowerCase(Locale.ROOT);
                boolean unique = rs.getInt(3) == 1;
                boolean partial = hasPartialColumn && rs.getInt(5) == 1;
                ownerByIndex.put(indexName, table);
                flagsByIndex.put(indexName, new boolean[] {unique, partial});
            }
        }
    }

    private static List<String> readIndexColumns(Connection conn, String indexName) throws SQLException {
        if (!CANONICAL_INDEXES.containsKey(indexName)) {
            throw new SQLException("qol.db internal error: non-canonical index in column check: " + indexName);
        }
        List<String> columns = new ArrayList<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA index_info('" + indexName + "')")) {
            while (rs.next()) {
                String column = rs.getString(3);
                columns.add(column == null ? "" : column.toLowerCase(Locale.ROOT));
            }
        }
        return columns;
    }

    private void applyPragmas(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA busy_timeout=5000");
            st.execute("PRAGMA foreign_keys=ON");
            // user_version is deliberately NOT overwritten here: existing databases keep theirs.
        }
    }

    private void loadBootIdentity(Connection conn) throws SQLException {
        long prevGen = 0L;
        boolean prevClean = false;
        try (Statement st = conn.createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT boot_gen, clean_shutdown FROM runtime_meta ORDER BY boot_gen DESC LIMIT 1")) {
            if (rs.next()) {
                prevGen = rs.getLong(1);
                prevClean = rs.getInt(2) == 1;
            }
        }
        previousBootGen = prevGen;
        previousCleanShutdown = prevClean;
        bootGen = prevGen + 1L;
        bootId = UUID.randomUUID().toString();
        jvmPid = ProcessHandle.current().pid();
        jvmStartMs = ManagementFactory.getRuntimeMXBean().getStartTime();
        try (var ps =
                conn.prepareStatement(
                        "INSERT INTO runtime_meta(boot_gen, boot_id, jvm_pid, jvm_start_ms, clean_shutdown, clean_shutdown_ms) VALUES (?, ?, ?, ?, 0, NULL)")) {
            ps.setLong(1, bootGen);
            ps.setString(2, bootId);
            ps.setLong(3, jvmPid);
            ps.setLong(4, jvmStartMs);
            ps.executeUpdate();
        }
    }

    /**
     * Canonical {@code creeper_chunk_provenance} DDL (shared by schema creation and the
     * 2048&nbsp;→&nbsp;4096 CHECK migration below; {@code cell_count} cap is 4096, matching the
     * Java-side seal limit).
     */
    private static final String CREEPER_CHUNK_PROVENANCE_DDL =
            "CREATE TABLE IF NOT EXISTS creeper_chunk_provenance(world_uuid TEXT NOT NULL, chunk_x INTEGER NOT NULL, chunk_z INTEGER NOT NULL, origin_boot_gen INTEGER NOT NULL, origin_world_epoch INTEGER NOT NULL, cell_count INTEGER NOT NULL CHECK(cell_count >= 0 AND cell_count <= 4096), compressed_block_map_blob BLOB NOT NULL CHECK(length(compressed_block_map_blob) <= 131072), sealed_ms INTEGER NOT NULL, PRIMARY KEY(world_uuid, chunk_x, chunk_z))";

    /** Legacy {@code creeper_chunk_provenance} CHECK text whose presence triggers the migration. */
    private static final String LEGACY_CREEPER_CELL_COUNT_CHECK = "cell_count <= 2048";

    private static final List<String> DDL =
            List.of(
                    // §4.1 runtime_meta
                    "CREATE TABLE IF NOT EXISTS runtime_meta(boot_gen INTEGER PRIMARY KEY, boot_id TEXT NOT NULL, jvm_pid INTEGER NOT NULL, jvm_start_ms INTEGER NOT NULL, clean_shutdown INTEGER NOT NULL CHECK(clean_shutdown IN (0,1)), clean_shutdown_ms INTEGER)",
                    // §4.1 qol_ops (common operation ledger, 11 op types)
                    "CREATE TABLE IF NOT EXISTS qol_ops(op_id TEXT PRIMARY KEY, op_type TEXT NOT NULL CHECK(op_type IN ('ANVIL_REPAIR','CONCRETE_MIX','INVISIBLE_FRAME_TOGGLE','INVISIBLE_FRAME_AUTO_SHOW','CREEPER_CAPTURE','DRAGON_FINALIZE','DRAGON_PAYOUT','LOADER_PLACE','LOADER_REFUEL','LOADER_BREAK','LOADER_CLAIM')), actor_uuid TEXT NOT NULL, owner_uuid TEXT, session_id TEXT, target_key TEXT NOT NULL, world_folder_relpath TEXT, world_min_y INTEGER, world_max_y INTEGER, coord_op_gen INTEGER NOT NULL, superseded_by_op_id TEXT, op_gen INTEGER NOT NULL, boot_gen INTEGER NOT NULL, before_snapshot TEXT, expected_after_snapshot TEXT, live_after_snapshot TEXT, external_mutation_candidate_json TEXT, observed_external_after_snapshot TEXT, player_dat_state TEXT NOT NULL CHECK(player_dat_state IN ('NOT_APPLICABLE','PENDING','VERIFIED','FAILED')), world_entity_state TEXT NOT NULL CHECK(world_entity_state IN ('NOT_APPLICABLE','PENDING','VERIFIED','FAILED')), verified_evidence_hash TEXT, status TEXT NOT NULL CHECK(status IN ('APPLYING','LIVE_APPLIED','COMMITTED','SUPERSEDED_BY_NEWER_OP','SUPERSEDED_BY_EXTERNAL_MUTATION_PENDING_SAVE','FAILED_ROLLED_BACK','REVIEW_REQUIRED','RESOLVED_MANUAL')), note TEXT, created_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS qol_ops_audit(audit_id TEXT PRIMARY KEY, op_id TEXT UNIQUE NOT NULL, resolver_uuid TEXT NOT NULL, decision TEXT NOT NULL CHECK(decision IN ('CONFIRMED_PAID','CONFIRMED_UNPAID_VOID','FORCE_RESOLVED_MANUAL')), core_evidence_hash TEXT, note TEXT NOT NULL, before_evidence TEXT, live_evidence TEXT, resolved_ms INTEGER NOT NULL)",
                    // §4.1 Q-10 concrete mix (bag deltas live in concrete_mix_drop_events.bag_deltas_json)
                    "CREATE TABLE IF NOT EXISTS concrete_mix_ops(op_id TEXT PRIMARY KEY REFERENCES qol_ops(op_id), mode TEXT NOT NULL CHECK(mode IN ('RIGHT_CLICK','THROW_IN')), cauldron_world_uuid TEXT NOT NULL, cauldron_x INTEGER NOT NULL, cauldron_y INTEGER NOT NULL, cauldron_z INTEGER NOT NULL, before_water_level INTEGER NOT NULL, after_water_level INTEGER NOT NULL, source_owner_uuid TEXT NOT NULL, source_item_entity_uuid TEXT, source_item_gen INTEGER, source_material TEXT NOT NULL, source_before_count INTEGER NOT NULL, consumed_count INTEGER NOT NULL, inv_added_count INTEGER NOT NULL, dropped_count INTEGER NOT NULL, remaining_world_count INTEGER NOT NULL, result_material TEXT NOT NULL, result_drop_entity_uuid TEXT, drop_tracking_id TEXT, drop_state TEXT NOT NULL CHECK(drop_state IN ('NONE','HOLDING_UNPERSISTED','RELEASED_TO_WORLD','PICKED_UP_OBSERVED','REMOVED_EXTERNAL','UNCONFIRMED_QUARANTINED')))",
                    "CREATE TABLE IF NOT EXISTS concrete_mix_drop_events(event_id TEXT PRIMARY KEY, op_id TEXT NOT NULL REFERENCES concrete_mix_ops(op_id), seq INTEGER NOT NULL, delta_count INTEGER NOT NULL, remaining_count INTEGER NOT NULL, recipient_uuid TEXT, bag_deltas_json TEXT, channel TEXT NOT NULL CHECK(channel IN ('VANILLA_INVENTORY','BAG_OR_CANCELLED_CONSUME','ALLAY_OR_DIRECT_CONSUME','REMOVED_EXTERNAL','ENTITY_REMOVED_UNKNOWN')), recipient_save_state TEXT NOT NULL CHECK(recipient_save_state IN ('NOT_APPLICABLE','PENDING','VERIFIED','EXTERNAL_ASYNC_STORE','FAILED')), created_ms INTEGER NOT NULL, UNIQUE(op_id, seq))",
                    // §4.2 Q-12 creeper recover (canonical provenance/restore tables only)
                    "CREATE TABLE IF NOT EXISTS qol_world_epochs(world_uuid TEXT PRIMARY KEY, world_provenance_epoch INTEGER NOT NULL, updated_ms INTEGER NOT NULL)",
                    CREEPER_CHUNK_PROVENANCE_DDL,
                    "CREATE TABLE IF NOT EXISTS creeper_explosion_batches(op_id TEXT PRIMARY KEY REFERENCES qol_ops(op_id), world_uuid TEXT NOT NULL, captured_coords_json TEXT NOT NULL, co_exploded_non_captured_coords_json TEXT NOT NULL, created_ms INTEGER NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS creeper_restore_cells(cell_op_id TEXT PRIMARY KEY, op_id TEXT NOT NULL REFERENCES qol_ops(op_id), world_uuid TEXT NOT NULL, world_folder_relpath TEXT NOT NULL, chunk_x INTEGER NOT NULL, chunk_z INTEGER NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, origin_block_data TEXT NOT NULL, capture_boot_gen INTEGER NOT NULL, capture_world_epoch INTEGER NOT NULL, capture_chunk_session_seq INTEGER NOT NULL, capture_cell_gen INTEGER NOT NULL CHECK(capture_cell_gen = 0), removed_cell_gen INTEGER CHECK(removed_cell_gen IS NULL OR removed_cell_gen = 1), restored_cell_gen INTEGER CHECK(restored_cell_gen IS NULL OR restored_cell_gen = 2), retry_count INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL CHECK(status IN ('RESERVED','SELF_REMOVED','RESTORING','RESTORED','SKIPPED_CONFLICT','REVIEW_REQUIRED')), restore_due_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_creeper_active_cell ON creeper_restore_cells(world_uuid, x, y, z) WHERE status IN ('RESERVED','SELF_REMOVED','RESTORING')",
                    // §4.3 Q-22 fuel chunk loader
                    "CREATE TABLE IF NOT EXISTS chunk_loaders(loader_id TEXT PRIMARY KEY, owner_uuid TEXT NOT NULL, world_uuid TEXT NOT NULL, world_folder_relpath TEXT NOT NULL, chunk_x INTEGER NOT NULL, chunk_z INTEGER NOT NULL, block_x INTEGER NOT NULL, block_y INTEGER NOT NULL, block_z INTEGER NOT NULL, status TEXT NOT NULL CHECK(status IN ('RESERVED','OUT_OF_FUEL','ACTIVATING','ACTIVE','PAUSED_EMPTY','PAUSED_SHUTDOWN','REMOVING_PENDING_WORLD','REVIEW_REQUIRED','REMOVED')), remaining_ms INTEGER NOT NULL CHECK(remaining_ms >= 0 AND remaining_ms <= 259200000), runtime_gen INTEGER NOT NULL, checkpoint_seq INTEGER NOT NULL, break_game_time INTEGER, last_op_id TEXT, created_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL, CHECK((status IN ('RESERVED','OUT_OF_FUEL','REMOVING_PENDING_WORLD','REMOVED') AND remaining_ms = 0) OR (status IN ('ACTIVATING','ACTIVE','PAUSED_EMPTY','PAUSED_SHUTDOWN') AND remaining_ms > 0) OR (status = 'REVIEW_REQUIRED')))",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_loader_active_chunk ON chunk_loaders(world_uuid, chunk_x, chunk_z) WHERE status != 'REMOVED'",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_loader_active_block ON chunk_loaders(world_uuid, block_x, block_y, block_z) WHERE status != 'REMOVED'",
                    "CREATE TABLE IF NOT EXISTS pending_loader_returns(claim_id TEXT PRIMARY KEY, loader_id TEXT NOT NULL REFERENCES chunk_loaders(loader_id), owner_uuid TEXT NOT NULL, status TEXT NOT NULL CHECK(status IN ('LOCKED_PENDING_WORLD_SAVE','PENDING_CLAIM','CLAIMING','CLAIMED','VOIDED_MANUAL','REVIEW_REQUIRED')), claim_gen INTEGER NOT NULL, claim_op_id TEXT, created_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL)",
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_pending_return_active_loader ON pending_loader_returns(loader_id) WHERE status IN ('LOCKED_PENDING_WORLD_SAVE','PENDING_CLAIM','CLAIMING','REVIEW_REQUIRED')",
                    // §4.4 Q-16 dragon damage
                    "CREATE TABLE IF NOT EXISTS dragon_encounters(encounter_id TEXT PRIMARY KEY, dragon_uuid TEXT UNIQUE NOT NULL, world_uuid TEXT NOT NULL, boot_gen INTEGER NOT NULL, origin_verified INTEGER NOT NULL CHECK(origin_verified IN (0,1)), initial_hp REAL NOT NULL, final_hp REAL NOT NULL, total_healing REAL NOT NULL DEFAULT 0.0, gross_hp_drop REAL NOT NULL DEFAULT 0.0, attributed_player_damage_total REAL NOT NULL DEFAULT 0.0, unknown_non_player_damage_total REAL NOT NULL DEFAULT 0.0, unexplained_hp_drop REAL NOT NULL DEFAULT 0.0, attributed_crystal_count INTEGER NOT NULL DEFAULT 0, unknown_crystal_count INTEGER NOT NULL DEFAULT 0, final_hit_seq INTEGER NOT NULL DEFAULT 0, tracking_gap INTEGER NOT NULL DEFAULT 0 CHECK(tracking_gap IN (0,1)), status TEXT NOT NULL CHECK(status IN ('TRACKING','FINALIZING','FROZEN','INCOMPLETE')), top5_json TEXT, started_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL)",
                    "CREATE TABLE IF NOT EXISTS dragon_damage_hits(encounter_id TEXT NOT NULL REFERENCES dragon_encounters(encounter_id), hit_seq INTEGER NOT NULL, actor_uuid TEXT, attribution_kind TEXT NOT NULL CHECK(attribution_kind IN ('PLAYER','UNKNOWN_NON_PLAYER')), raw_final_damage REAL NOT NULL, effective_hp_drop REAL NOT NULL, tick INTEGER NOT NULL, cause TEXT NOT NULL, CHECK((attribution_kind = 'PLAYER' AND actor_uuid IS NOT NULL) OR (attribution_kind = 'UNKNOWN_NON_PLAYER' AND actor_uuid IS NULL)), PRIMARY KEY(encounter_id, hit_seq))",
                    "CREATE TABLE IF NOT EXISTS dragon_crystal_breaks(encounter_id TEXT NOT NULL REFERENCES dragon_encounters(encounter_id), crystal_uuid TEXT NOT NULL, actor_uuid TEXT, attribution_kind TEXT NOT NULL CHECK(attribution_kind IN ('PLAYER','UNKNOWN_NON_PLAYER')), tick INTEGER NOT NULL, CHECK((attribution_kind = 'PLAYER' AND actor_uuid IS NOT NULL) OR (attribution_kind = 'UNKNOWN_NON_PLAYER' AND actor_uuid IS NULL)), PRIMARY KEY(encounter_id, crystal_uuid))",
                    "CREATE TABLE IF NOT EXISTS dragon_payouts(payout_id TEXT PRIMARY KEY, qol_op_id TEXT NOT NULL UNIQUE REFERENCES qol_ops(op_id), encounter_id TEXT NOT NULL REFERENCES dragon_encounters(encounter_id), rank INTEGER NOT NULL CHECK(rank IN (1,2,3)), player_uuid TEXT NOT NULL, currency_id TEXT NOT NULL CHECK(currency_id = 'fugu_coin'), sink_account_id TEXT NOT NULL, amount_minor INTEGER NOT NULL CHECK(amount_minor IN (300000,150000,50000)), idempotency_key TEXT UNIQUE NOT NULL, reason TEXT NOT NULL, payload_hash TEXT NOT NULL, dispatch_attempt_id TEXT, dispatch_jvm_pid INTEGER, dispatch_jvm_start_ms INTEGER, dispatch_invoked_ms INTEGER, core_deployment_id TEXT, core_control_epoch INTEGER, core_operation_id TEXT, initial_response_code TEXT, initial_response_status TEXT, initial_response_replay INTEGER CHECK(initial_response_replay IN (0,1)), status TEXT NOT NULL CHECK(status IN ('UNPAID_CORE_INACTIVE','DISPATCHING','PAID','PRE_DISPATCH_REJECTED','UNKNOWN_NEEDS_REVIEW','RESOLVED_MANUAL')), verified_evidence_hash TEXT, created_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL, UNIQUE(encounter_id, rank))",
                    // §3.2 player prefs + bed history
                    "CREATE TABLE IF NOT EXISTS player_prefs(player_uuid TEXT NOT NULL, feature_key TEXT NOT NULL, enabled INTEGER NOT NULL CHECK(enabled IN (0,1)), pref_gen INTEGER NOT NULL, updated_ms INTEGER NOT NULL, PRIMARY KEY(player_uuid, feature_key))",
                    "CREATE TABLE IF NOT EXISTS player_beds(bed_id INTEGER PRIMARY KEY AUTOINCREMENT, player_uuid TEXT NOT NULL, world_uuid TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL, updated_ms INTEGER NOT NULL, bed_gen INTEGER NOT NULL, UNIQUE(player_uuid, world_uuid, x, y, z))",
                    "CREATE TABLE IF NOT EXISTS player_bed_meta(player_uuid TEXT PRIMARY KEY, latest_bed_gen INTEGER NOT NULL)");

    private void createSchema(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            for (String sql : DDL) {
                st.execute(sql);
            }
        }
    }

    /**
     * Brand-new creation as ONE transaction: all DDL, the canonical-schema verification and the
     * {@code PRAGMA user_version=1} stamp commit together or roll back together, so a database can
     * never be left half-created yet stamped v1 (SQLite treats {@code user_version} as transactional
     * header data). Only a brand-new database is stamped, exactly once, inside this transaction.
     */
    private void createSchemaAtomically(Connection conn) throws SQLException {
        boolean previousAutoCommit = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            try {
                createSchema(conn);
                verifyCanonicalSchema(conn);
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA user_version=1");
                }
                if (readUserVersion(conn) != 1) {
                    throw new SQLException("qol.db failed to stamp user_version=1 on a new database");
                }
                conn.commit();
            } catch (SQLException | RuntimeException ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
                throw ex;
            }
        } finally {
            try {
                conn.setAutoCommit(previousAutoCommit);
            } catch (SQLException ignored) {
                // Connection will be discarded by the failed-open cleanup anyway.
            }
        }
    }

    /**
     * Minimal {@code user_version=1} migration: relaxes a pre-existing
     * {@code creeper_chunk_provenance.cell_count <= 2048} CHECK to 4096 (the Java-side seal cap)
     * by renaming, recreating from {@link #CREEPER_CHUNK_PROVENANCE_DDL}, copying and dropping, all
     * in one transaction. No-op when the stored DDL has no legacy CHECK (brand-new creation never
     * reaches this method; already-migrated databases are untouched). Fail-closed like the rest of
     * schema verification: any failure rolls back and throws.
     *
     * <p>No canonical table references {@code creeper_chunk_provenance}; even so, the rename uses
     * SQLite's recommended procedure — {@code foreign_keys} and {@code legacy_alter_table} are
     * switched outside the transaction (both are no-ops inside one), {@code foreign_key_check}
     * runs inside it, and the previous pragma values are restored outside it afterwards.
     */
    private void migrateCreeperChunkProvenanceCellCountCheck(Connection conn) throws SQLException {
        String currentDdl;
        try (Statement st = conn.createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT sql FROM sqlite_master WHERE type='table' AND name='creeper_chunk_provenance'")) {
            if (!rs.next()) {
                throw new SQLException("qol.db missing table creeper_chunk_provenance (fail-closed)");
            }
            currentDdl = rs.getString(1);
        }
        if (currentDdl == null || !currentDdl.contains(LEGACY_CREEPER_CELL_COUNT_CHECK)) {
            return;
        }
        boolean previousAutoCommit = conn.getAutoCommit();
        boolean previousForeignKeys = readBooleanPragma(conn, "PRAGMA foreign_keys");
        boolean previousLegacyAlterTable = readBooleanPragma(conn, "PRAGMA legacy_alter_table");
        Throwable failure = null;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA foreign_keys=OFF");
                st.execute("PRAGMA legacy_alter_table=ON");
            }
            conn.setAutoCommit(false);
            try {
                try (Statement st = conn.createStatement()) {
                    st.execute("ALTER TABLE creeper_chunk_provenance RENAME TO creeper_chunk_provenance_old");
                    st.execute(CREEPER_CHUNK_PROVENANCE_DDL);
                    st.execute(
                            "INSERT INTO creeper_chunk_provenance(world_uuid,chunk_x,chunk_z,origin_boot_gen,origin_world_epoch,cell_count,compressed_block_map_blob,sealed_ms) SELECT world_uuid,chunk_x,chunk_z,origin_boot_gen,origin_world_epoch,cell_count,compressed_block_map_blob,sealed_ms FROM creeper_chunk_provenance_old");
                    st.execute("DROP TABLE creeper_chunk_provenance_old");
                }
                verifyCanonicalSchema(conn);
                verifyNoForeignKeyViolations(conn, "creeper_chunk_provenance");
                conn.commit();
            } catch (SQLException | RuntimeException ex) {
                try {
                    conn.rollback();
                } catch (SQLException rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
                throw ex;
            }
        } catch (SQLException | RuntimeException ex) {
            failure = ex;
        }
        // Restore outside any transaction (after the commit/rollback above).
        try {
            conn.setAutoCommit(previousAutoCommit);
        } catch (SQLException | RuntimeException ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA legacy_alter_table=" + (previousLegacyAlterTable ? "ON" : "OFF"));
            st.execute("PRAGMA foreign_keys=" + (previousForeignKeys ? "ON" : "OFF"));
        } catch (SQLException | RuntimeException ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        if (failure != null) {
            if (failure instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            throw (RuntimeException) failure;
        }
        logger.info("qol.db: creeper_chunk_provenance の cell_count CHECK (2048) を 4096 へ移行しました");
    }

    private static boolean readBooleanPragma(Connection conn, String pragma) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(pragma)) {
            return rs.next() && rs.getInt(1) == 1;
        }
    }

    private static void verifyNoForeignKeyViolations(Connection conn, String table) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA foreign_key_check('" + table + "')")) {
            if (rs.next()) {
                throw new SQLException(
                        "qol.db foreign_key_check failed for "
                                + table
                                + " after migration (fail-closed): child="
                                + rs.getString(1)
                                + " parent="
                                + rs.getString(3));
            }
        }
    }

    // ---- dedicated writer thread (loop + poison pill; never shutdownNow-discarded) ----

    private void startWriterThreadIfNeeded() {
        Thread current = writerThread;
        if (current != null && current.isAlive()) {
            if (!poisonQueued.get()) {
                return;
            }
            // A poison pill is already queued for this thread (failed-open cleanup timed out).
            // Wait briefly for it to actually exit; queueing the retry behind the pill would lose
            // the init task. If it still has not exited, fail this open attempt honestly instead
            // of pretending a fresh writer exists.
            try {
                current.join(1_000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            if (current.isAlive()) {
                throw new IllegalStateException(
                        "qol.db previous writer is still terminating after a failed open; retry again or use a new QolDatabase instance");
            }
        }
        synchronized (admissionLock) {
            Thread raced = writerThread;
            if (raced != null && raced.isAlive() && !poisonQueued.get()) {
                return;
            }
            // Fresh writer generation: drop any stale poison pills left by a previous generation
            // (they must never kill this writer), then reliably re-arm the once-only poison flag.
            while (queue.remove(POISON_PILL)) {
                // discard stale pills from the previous writer generation
            }
            poisonQueued.set(false);
            connectionCloseLatch = new CountDownLatch(1);
            connectionCloseCompleted = false;
            writerTerminated = false;
            Thread thread = new Thread(this::writerLoop, "fugu-qol-sqlite-writer");
            thread.setDaemon(false);
            writerThread = thread;
            thread.start();
        }
    }

    private void writerLoop() {
        CountDownLatch latch = connectionCloseLatch;
        try {
            while (true) {
                Runnable task;
                try {
                    task = queue.take();
                } catch (InterruptedException interrupted) {
                    // Nobody interrupts this thread by design; keep waiting for real work / poison.
                    continue;
                }
                if (task == POISON_PILL) {
                    break;
                }
                try {
                    task.run();
                } catch (Throwable ex) {
                    logger.log(Level.SEVERE, "qol.db ライタータスクが漏洩例外を投げました", ex);
                }
            }
        } finally {
            // The writer thread always closes its own connection, whatever happened above.
            connectionCloseCompleted = closeConnectionOnOwnerThread();
            connection = null;
            writerTerminated = true;
            latch.countDown();
        }
    }

    private boolean enqueuePoisonPillOnce() {
        synchronized (admissionLock) {
            if (!poisonQueued.compareAndSet(false, true)) {
                return false;
            }
            queue.add(POISON_PILL);
            return true;
        }
    }

    private void stopWriterAfterFailedOpen() {
        Thread thread = writerThread;
        if (thread == null) {
            return;
        }
        enqueuePoisonPillOnce();
        try {
            thread.join(1_000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        if (!thread.isAlive()) {
            synchronized (admissionLock) {
                if (writerThread == thread) {
                    writerThread = null;
                }
                poisonQueued.set(false);
            }
        }
    }

    // ---- submission API (all work runs on the single writer thread, one TX per unit) ----

    public CompletableFuture<Void> submit(SqlTask task) {
        return enqueueSql(
                conn -> {
                    task.run(conn);
                    return null;
                },
                true,
                TaskKind.PUBLIC,
                true,
                shutdownGen.get());
    }

    public <T> CompletableFuture<T> call(SqlCallable<T> work) {
        return enqueueSql(work, true, TaskKind.PUBLIC, true, shutdownGen.get());
    }

    private <T> CompletableFuture<T> enqueueSql(
            SqlCallable<T> work, boolean transactional, TaskKind kind, boolean countedPublic, long capturedGen) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable wrapper =
                () -> {
                    if (countedPublic) {
                        queuedPublicCount.decrementAndGet();
                    }
                    long txStart = System.nanoTime();
                    Connection conn = null;
                    boolean restoreAutoCommit = false;
                    boolean previousAutoCommit = true;
                    boolean txStarted = false;
                    try {
                        checkExecutionFence(kind, capturedGen);
                        conn = kind == TaskKind.INIT ? openConnectionOnWriter() : requireConnection();
                        if (transactional) {
                            previousAutoCommit = conn.getAutoCommit();
                            conn.setAutoCommit(false);
                            restoreAutoCommit = true;
                            txStarted = true;
                        }
                        T result = work.call(conn);
                        if (transactional) {
                            conn.commit();
                            txStarted = false;
                        }
                        future.complete(result);
                    } catch (Throwable ex) {
                        if (txStarted && conn != null) {
                            try {
                                conn.rollback();
                            } catch (Throwable rollbackEx) {
                                ex.addSuppressed(rollbackEx);
                            }
                        }
                        errorCount.incrementAndGet();
                        // 業務例外（CAS競合・検証・制約違反）は計測には残すが健康度と
                        // クリーンバリアは落とさない。インフラ障害のみ DEGRADED にする。
                        if (!isBusinessLevelFailure(ex)) {
                            infrastructureErrorCount.incrementAndGet();
                            if (kind != TaskKind.INIT) {
                                dbHealth = DbHealth.DEGRADED;
                            }
                        }
                        future.completeExceptionally(ex);
                    } finally {
                        if (restoreAutoCommit && conn != null) {
                            try {
                                conn.setAutoCommit(previousAutoCommit);
                            } catch (Throwable ignored) {
                                // Connection is being discarded/closed by its owner thread anyway.
                            }
                        }
                        if (kind != TaskKind.INIT) {
                            recordWriteDuration(System.nanoTime() - txStart);
                            txCount.incrementAndGet();
                        }
                    }
                };
        if (countedPublic) {
            synchronized (admissionLock) {
                String rejectReason = publicAdmissionRejectReason();
                if (rejectReason != null) {
                    future.completeExceptionally(new IllegalStateException(rejectReason));
                    return future;
                }
                if (queuedPublicCount.incrementAndGet() > QUEUE_CAPACITY) {
                    queuedPublicCount.decrementAndGet();
                    errorCount.incrementAndGet();
                    infrastructureErrorCount.incrementAndGet();
                    dbHealth = DbHealth.DEGRADED;
                    logger.warning("qol.db ライタキューが満杯のため書込を拒否しました (depth=" + queueDepth() + ")");
                    future.completeExceptionally(
                            new RejectedExecutionException("qol.db writer queue is full (capacity=" + QUEUE_CAPACITY + ")"));
                    return future;
                }
                queue.add(wrapper);
            }
        } else {
            queue.add(wrapper);
        }
        return future;
    }

    /**
     * Business-level failure classification (Patrol 4 P2-12): CAS conflicts and argument/state
     * validation ({@link IllegalArgumentException} / {@link IllegalStateException}) and SQLite
     * constraint violations (primary result code 19 / {@code SQLITE_CONSTRAINT}, SQLState
     * {@code 23xxx}) anywhere in the cause chain are expected control flow — the transaction
     * rolled back cleanly, so health stays {@code HEALTHY}. Everything else (I/O, corruption,
     * busy/locked, disk full, dead connection, other {@link SQLException}s, failed rollbacks)
     * is infrastructure and degrades health.
     */
    static boolean isBusinessLevelFailure(Throwable ex) {
        if (ex == null) {
            return false;
        }
        boolean business = false;
        Throwable current = ex;
        for (int depth = 0; current != null && depth < 32; depth++) {
            if (current instanceof SQLException sql) {
                if (isConstraintViolation(sql)) {
                    business = true;
                } else {
                    return false;
                }
            } else if (current instanceof IOException) {
                return false;
            } else if (current instanceof IllegalArgumentException
                    || current instanceof IllegalStateException) {
                business = true;
            }
            for (Throwable suppressed : current.getSuppressed()) {
                if (suppressed instanceof IOException) {
                    return false;
                }
                if (suppressed instanceof SQLException sql && !isConstraintViolation(sql)) {
                    return false;
                }
            }
            current = current.getCause();
        }
        return business;
    }

    private static boolean isConstraintViolation(SQLException ex) {
        int code = ex.getErrorCode();
        if (code != 0 && (code & 0xFF) == 19) {
            return true;
        }
        String state = ex.getSQLState();
        return state != null && state.startsWith("23");
    }

    /** Infrastructure-only tally backing the clean-shutdown barrier (see field doc). */
    long infrastructureErrorCount() {
        return infrastructureErrorCount.get();
    }

    private String publicAdmissionRejectReason() {
        if (shuttingDown.get() || shutdownDone.get()) {
            return "qol.db is shutting down";
        }
        if (!opened.get()) {
            return "qol.db is not open";
        }
        if (writerTerminated || writerThread == null || !writerThread.isAlive()) {
            return "qol.db writer is closed";
        }
        return null;
    }

    /**
     * Pre-execution fence checked by every task on the writer thread. Shutdown-internal tasks
     * (barrier / clean marker) must carry the current shutdown generation and a still-allowed
     * clean-write fence; public tasks queued before shutdown may drain only until the drain
     * deadline and only while no shutdown timeout has fired.
     */
    private void checkExecutionFence(TaskKind kind, long capturedGen) throws SQLException {
        if (kind == TaskKind.INIT) {
            return;
        }
        if (shutdownTimedOut.get()) {
            throw new SQLException("qol.db task rejected by shutdown fence: shutdown timed out");
        }
        if ((kind == TaskKind.BARRIER || kind == TaskKind.CLEAN_MARKER)
                && capturedGen != shutdownGen.get()) {
            throw new SQLException("qol.db task rejected by shutdown fence: stale shutdown generation");
        }
        if ((kind == TaskKind.BARRIER || kind == TaskKind.CLEAN_MARKER) && !cleanWriteAllowed.get()) {
            throw new SQLException("qol.db task rejected by shutdown fence: clean write not allowed");
        }
        if (shuttingDown.get()) {
            long deadline = drainDeadlineNanos;
            if (deadline != 0L && System.nanoTime() > deadline) {
                shutdownTimedOut.set(true);
                cleanWriteAllowed.set(false);
                throw new SQLException("qol.db task rejected by shutdown fence: drain deadline exceeded");
            }
        }
    }

    private Connection openConnectionOnWriter() throws SQLException {
        Connection conn = connection;
        if (conn == null) {
            conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
            connection = conn;
        }
        return conn;
    }

    private Connection requireConnection() throws SQLException {
        Connection conn = connection;
        if (conn == null) {
            // Fail-closed: a late task must never reopen the database after init/close.
            throw new SQLException("qol.db connection is not open");
        }
        return conn;
    }

    private void recordWriteDuration(long nanos) {
        double ms = nanos / 1_000_000.0;
        synchronized (durationLock) {
            writeDurationsMs.addLast(ms);
            int count = writeDurationCount.incrementAndGet();
            while (count > 1024) {
                if (writeDurationsMs.pollFirst() == null) {
                    break;
                }
                count = writeDurationCount.decrementAndGet();
            }
        }
    }

    private List<Double> snapshotDurations() {
        synchronized (durationLock) {
            return new ArrayList<>(writeDurationsMs);
        }
    }

    /** Waits (bounded) until every previously queued unit has run. Returns false on timeout. */
    public boolean awaitIdle(long timeoutMs) {
        if (!opened.get() || shuttingDown.get()) {
            return false;
        }
        CompletableFuture<Void> barrier = submit(conn -> {});
        try {
            barrier.get(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    // NOTE: there is deliberately no public clean-marker API. {@code clean_shutdown=1} may be
    // written only by executeCleanMarker on the onDisable(true) path, after every Step-3
    // condition has passed inside the single shutdown deadline.

    /**
     * Single-deadline (5,000&nbsp;ms) bounded stop. Queued work drains until {@code deadline-500ms};
     * a barrier on the writer shortens {@code busy_timeout} and evaluates the Step-3 conditions;
     * only on success is the clean marker queued and confirmed (rows==1, inside the deadline).
     * The writer is then stopped via a poison pill that cannot be discarded, and its connection is
     * closed on the owner thread. If that does not complete in time the health is <em>not</em>
     * {@code CLOSED} and a warning is logged.
     */
    public void onDisable() {
        onDisable(false);
    }

    public void onDisable(boolean markCleanShutdown) {
        onDisable(markCleanShutdown, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SHUTDOWN_DEADLINE_MS));
    }

    /**
     * Bounded stop against a caller-supplied shared deadline (never mints a fresh
     * {@value #SHUTDOWN_DEADLINE_MS}ms): the drain deadline is {@code deadlineNanos - 500ms}
     * and every wait (barrier, clean marker, writer join) is clamped to the remaining time
     * before that same deadline (minimum 0ms), so a tight/expired deadline returns promptly
     * and leaves the clean marker unwritten instead of extending the shutdown.
     */
    public void onDisable(boolean markCleanShutdown, long deadlineNanos) {
        if (!shutdownDone.compareAndSet(false, true)) {
            return;
        }
        long drainDeadlineNanos = deadlineNanos - TimeUnit.MILLISECONDS.toNanos(500L);
        CompletableFuture<Boolean> barrierFuture = null;
        long gen;
        synchronized (admissionLock) {
            shuttingDown.set(true);
            gen = shutdownGen.incrementAndGet();
            shutdownDeadlineNanos = deadlineNanos;
            this.drainDeadlineNanos = drainDeadlineNanos;
            Thread thread = writerThread;
            if (thread != null && thread.isAlive()) {
                barrierFuture =
                        enqueueSql(
                                conn -> evaluateShutdownBarrier(conn),
                                true,
                                TaskKind.BARRIER,
                                false,
                                gen);
            }
        }

        boolean cleanWritten = false;
        if (barrierFuture != null) {
            try {
                long drainRemMs = remainingMs(drainDeadlineNanos);
                Boolean eligible = drainRemMs > 0 ? barrierFuture.get(drainRemMs, TimeUnit.MILLISECONDS) : null;
                boolean fencesOk =
                        cleanWriteAllowed.get()
                                && !shutdownTimedOut.get()
                                && shutdownGen.get() == gen
                                && System.nanoTime() <= drainDeadlineNanos;
                if (markCleanShutdown) {
                    if (Boolean.TRUE.equals(eligible)
                            && fencesOk
                            && dbHealth == DbHealth.HEALTHY
                            && infrastructureErrorCount.get() == 0L) {
                        CompletableFuture<Integer> cleanFuture =
                                enqueueSql(conn -> executeCleanMarker(conn), true, TaskKind.CLEAN_MARKER, false, gen);
                        long cleanRemMs = remainingMs(drainDeadlineNanos);
                        Integer rows = cleanRemMs > 0 ? cleanFuture.get(cleanRemMs, TimeUnit.MILLISECONDS) : null;
                        if (rows != null
                                && rows == 1
                                && System.nanoTime() <= drainDeadlineNanos
                                && !shutdownTimedOut.get()
                                && cleanWriteAllowed.get()
                                && shutdownGen.get() == gen) {
                            cleanWritten = true;
                        } else {
                            markCleanUndetermined(
                                    "clean marker did not complete with update count 1 inside the drain deadline (rows=" + rows + ")");
                        }
                    } else {
                        // Clean was requested but is undetermined: Step-3 conditions unmet
                        // (eligible null/false), a fence already fired / deadline exceeded, or
                        // the DB degraded / recorded an error. Fire both fences on every such
                        // branch — the only branch that must NOT fire is intentional
                        // markCleanShutdown=false, handled by the outer if.
                        markCleanUndetermined(
                                "shutdown barrier/fence conditions unmet (eligible="
                                        + eligible
                                        + ", fencesOk="
                                        + fencesOk
                                        + ", dbHealth="
                                        + dbHealth
                                        + ", errorCount="
                                        + errorCount.get()
                                        + ", infrastructureErrorCount="
                                        + infrastructureErrorCount.get()
                                        + ")");
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                if (markCleanShutdown) {
                    markCleanUndetermined("shutdown drain interrupted");
                }
            } catch (Exception ex) {
                if (markCleanShutdown) {
                    markCleanUndetermined("shutdown barrier/clean marker failed: " + ex);
                }
                logger.log(Level.WARNING, "qol.db 停止ドレインのバリア/クリーンマーカー確定に失敗しました", ex);
            }
        } else if (markCleanShutdown) {
            // No live writer to evaluate the barrier on: clean can never be confirmed.
            markCleanUndetermined("no active writer thread to confirm a clean shutdown");
        }

        Thread thread = writerThread;
        boolean terminated;
        if (thread == null) {
            terminated = true;
        } else {
            enqueuePoisonPillOnce();
            long finalRemMs = remainingMs(deadlineNanos);
            if (finalRemMs > 0) {
                try {
                    thread.join(finalRemMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            terminated = !thread.isAlive();
        }
        if (terminated && (thread == null || connectionCloseCompleted)) {
            dbHealth = DbHealth.CLOSED;
        } else {
            logger.warning(
                    "qol.db ライターが 5000ms 期限内に停止せず接続クローズが未完了です。所有スレッド以外から閉じず CLOSED としません (非クリーン終了, cleanWritten="
                            + cleanWritten
                            + ")");
            if (dbHealth == DbHealth.HEALTHY) {
                dbHealth = DbHealth.DEGRADED;
            }
            if (markCleanShutdown && !cleanWritten) {
                // Writer/connection did not stop inside the single deadline and no clean
                // marker was confirmed: clean is undetermined, so fire both fences.
                markCleanUndetermined("writer did not terminate/close inside the shutdown deadline");
            }
        }
    }

    /**
     * Fires both shutdown fences ({@code cleanWriteAllowed=false}, {@code shutdownTimedOut=true})
     * for every branch where a requested clean shutdown ends up undetermined. Never called on the
     * intentional {@code onDisable(false)} path.
     */
    private void markCleanUndetermined(String reason) {
        cleanWriteAllowed.set(false);
        shutdownTimedOut.set(true);
        logger.warning("qol.db clean_shutdown は不確定です (クリーン書込禁止・タイムアウト確定): " + reason);
    }

    /** Writer-thread drain barrier: shorten busy_timeout, then evaluate every Step-3 condition. */
    private boolean evaluateShutdownBarrier(Connection conn) throws Exception {
        long remaining = remainingMs(drainDeadlineNanos);
        long shortenedBusyTimeout = Math.max(1L, Math.min(1000L, remaining));
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout=" + shortenedBusyTimeout);
        }
        if (queueDepth() != 0) {
            return false;
        }
        if (infrastructureErrorCount.get() != 0L) {
            return false;
        }
        if (dbHealth != DbHealth.HEALTHY) {
            return false;
        }
        if (countRows(conn, "SELECT COUNT(*) FROM qol_ops WHERE status = 'APPLYING'") != 0L) {
            return false;
        }
        if (countRows(conn, "SELECT COUNT(*) FROM dragon_payouts WHERE status = 'DISPATCHING'") != 0L) {
            return false;
        }
        // Re-Patrol 4 P2-8: an in-flight CLAIMING return row means a claim grant may have
        // physically started without a durable CLAIMED transition — clean is undetermined.
        if (countRows(conn, "SELECT COUNT(*) FROM pending_loader_returns WHERE status = 'CLAIMING'") != 0L) {
            return false;
        }
        if (countRows(conn, "SELECT COUNT(*) FROM concrete_mix_ops WHERE drop_state = 'HOLDING_UNPERSISTED'") != 0L) {
            return false;
        }
        if (countRows(
                        conn,
                        "SELECT COUNT(*) FROM qol_ops WHERE status IN ('APPLYING','LIVE_APPLIED','SUPERSEDED_BY_EXTERNAL_MUTATION_PENDING_SAVE') AND player_dat_state = 'PENDING'")
                != 0L) {
            return false;
        }
        if (countRows(conn, "SELECT COUNT(*) FROM concrete_mix_drop_events WHERE recipient_save_state = 'PENDING'") != 0L) {
            return false;
        }
        return true;
    }

    private static long countRows(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1L;
        }
    }

    private int executeCleanMarker(Connection conn) throws SQLException {
        long gen = bootGen;
        long nowMs = System.currentTimeMillis();
        try (var ps =
                conn.prepareStatement(
                        "UPDATE runtime_meta SET clean_shutdown = 1, clean_shutdown_ms = ? WHERE boot_gen = ?")) {
            ps.setLong(1, nowMs);
            ps.setLong(2, gen);
            return ps.executeUpdate();
        }
    }

    /** Remaining milliseconds until {@code deadlineNanos}, clamped at 0 (never negative). */
    static long remainingMs(long deadlineNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    public Metrics metrics() {
        List<Double> durations = snapshotDurations();
        double p95 = percentile(durations, 0.95);
        double max = durations.isEmpty() ? 0.0 : Collections.max(durations);
        return new Metrics(
                txCount.get(),
                queueDepth(),
                p95,
                max,
                p95,
                max,
                errorCount.get(),
                dbHealth,
                bootGen,
                bootId == null ? "" : bootId);
    }

    static double percentile(List<Double> values, double quantile) {
        if (values == null || values.isEmpty()) {
            return 0.0;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int index = (int) Math.ceil(quantile * sorted.size()) - 1;
        index = Math.max(0, Math.min(sorted.size() - 1, index));
        return sorted.get(index);
    }

    public int queueDepth() {
        return queuedPublicCount.get();
    }

    public long txCount() {
        return txCount.get();
    }

    public double writeP95Ms() {
        return percentile(snapshotDurations(), 0.95);
    }

    public double writeMaxMs() {
        List<Double> durations = snapshotDurations();
        return durations.isEmpty() ? 0.0 : Collections.max(durations);
    }

    /** Alias used by the {@code /qol diag metrics} contract ({@code tx_p95_ms}/{@code tx_max_ms}). */
    public double txP95Ms() {
        return writeP95Ms();
    }

    /** Alias used by the {@code /qol diag metrics} contract ({@code tx_p95_ms}/{@code tx_max_ms}). */
    public double txMaxMs() {
        return writeMaxMs();
    }

    public long errorCount() {
        return errorCount.get();
    }

    public DbHealth dbHealth() {
        return dbHealth;
    }

    public boolean isHealthy() {
        return dbHealth == DbHealth.HEALTHY;
    }

    public String bootId() {
        return bootId;
    }

    public long bootGen() {
        return bootGen;
    }

    public long previousBootGen() {
        return previousBootGen;
    }

    public boolean previousCleanShutdown() {
        return previousCleanShutdown;
    }

    public long jvmPid() {
        return jvmPid;
    }

    public long jvmStartMs() {
        return jvmStartMs;
    }

    public Path dbFile() {
        return dbFile;
    }

    public boolean isShuttingDown() {
        return shuttingDown.get();
    }

    // ---- diagnostics used by tests / diag commands (executed on the writer thread) ----

    public <T> T querySync(SqlCallable<T> work) throws Exception {
        return call(work).get(10, TimeUnit.SECONDS);
    }

    public int synchronousMode() throws Exception {
        return querySync(
                conn -> {
                    try (Statement st = conn.createStatement();
                            ResultSet rs = st.executeQuery("PRAGMA synchronous")) {
                        return rs.next() ? rs.getInt(1) : -1;
                    }
                });
    }

    public String journalMode() throws Exception {
        return querySync(
                conn -> {
                    try (Statement st = conn.createStatement();
                            ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                        return rs.next() ? rs.getString(1) : "";
                    }
                });
    }

    public int busyTimeoutMs() throws Exception {
        return querySync(
                conn -> {
                    try (Statement st = conn.createStatement();
                            ResultSet rs = st.executeQuery("PRAGMA busy_timeout")) {
                        return rs.next() ? rs.getInt(1) : -1;
                    }
                });
    }

    public boolean foreignKeysEnabled() throws Exception {
        return querySync(
                conn -> {
                    try (Statement st = conn.createStatement();
                            ResultSet rs = st.executeQuery("PRAGMA foreign_keys")) {
                        return rs.next() && rs.getInt(1) == 1;
                    }
                });
    }

    public int userVersion() throws Exception {
        return querySync(
                conn -> {
                    try (Statement st = conn.createStatement();
                            ResultSet rs = st.executeQuery("PRAGMA user_version")) {
                        return rs.next() ? rs.getInt(1) : -1;
                    }
                });
    }

    public Set<String> tableNames() throws Exception {
        return querySync(conn -> readTableNames(conn));
    }

    /**
     * {@code org.sqlite.JDBC} CodeSource location plus the SHA-256 of that JAR file
     * ({@code <#sha256=hex>} suffix), for {@code /qol diag identity}. {@code "unknown"} when the
     * driver class or its CodeSource cannot be located.
     */
    public String sqliteCodeSource() {
        String cached = sqliteCodeSourceCache;
        if (cached != null) {
            return cached;
        }
        String computed = computeSqliteCodeSource();
        sqliteCodeSourceCache = computed;
        return computed;
    }

    private String computeSqliteCodeSource() {
        try {
            Class<?> jdbcClass = Class.forName("org.sqlite.JDBC", false, QolDatabase.class.getClassLoader());
            var protectionDomain = jdbcClass.getProtectionDomain();
            var codeSource = protectionDomain == null ? null : protectionDomain.getCodeSource();
            URL location = codeSource == null ? null : codeSource.getLocation();
            if (location == null) {
                return "unknown";
            }
            String base = location.toString();
            try {
                Path jar = Path.of(location.toURI());
                if (Files.isRegularFile(jar)) {
                    return base + "#sha256=" + sha256Hex(jar);
                }
            } catch (Exception ignored) {
                // CodeSource string alone is still useful evidence.
            }
            return base;
        } catch (Throwable ex) {
            return "unknown";
        }
    }

    static String sha256Hex(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read);
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IOException("SHA-256 unavailable", ex);
        }
    }

    /** Closes the writer-owned connection; runs only in the writer loop's finally (owner thread). */
    private boolean closeConnectionOnOwnerThread() {
        Connection conn = connection;
        if (conn == null) {
            return true;
        }
        try {
            conn.close();
            return true;
        } catch (SQLException ex) {
            logger.log(Level.SEVERE, "qol.db 接続のクローズに失敗しました (所有スレッドでのクローズ未完了)", ex);
            return false;
        }
    }
}
