package dev.fugu.enchant;

import dev.fugu.api.qol.MendingMetricsSnapshot;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Single-writer SQLite store for {@code plugins/FuguEnchantBridge/mending-ops.db} (B-243a section
 * 2.1). WAL + {@code synchronous=FULL} + {@code busy_timeout=5000} + {@code foreign_keys=ON} +
 * {@code user_version=1}; exactly one dedicated writer thread owns the connection and a bounded
 * queue ({@value #QUEUE_CAPACITY}) rejects work fail-closed. Startup quarantines every {@code
 * APPLYING}/{@code LIVE_APPLIED} row to {@code REVIEW_REQUIRED}; shutdown is a single bounded
 * 5,000 ms stop that converges never-started {@code APPLYING} rows to {@code FAILED_ROLLED_BACK}.
 *
 * <p>All SQL runs on the writer thread. Public methods only enqueue work and return futures, so
 * the main thread never blocks on SQLite.
 */
public final class MendingOpsStore {
    public static final int QUEUE_CAPACITY = 512;
    public static final long SHUTDOWN_DEADLINE_MS = 5_000L;
    public static final String DB_FILE_NAME = "mending-ops.db";

    private static final String DDL_RUNTIME_META =
            "CREATE TABLE IF NOT EXISTS mending_runtime_meta("
                    + "boot_gen INTEGER PRIMARY KEY, boot_id TEXT NOT NULL, jvm_pid INTEGER NOT NULL, "
                    + "jvm_start_ms INTEGER NOT NULL, clean_shutdown INTEGER NOT NULL "
                    + "CHECK(clean_shutdown IN (0,1)), clean_shutdown_ms INTEGER)";
    private static final String DDL_OPS =
            "CREATE TABLE IF NOT EXISTS mending_ops("
                    + "op_id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, session_id TEXT NOT NULL, "
                    + "boot_gen INTEGER NOT NULL, op_gen INTEGER NOT NULL, before_slot INTEGER NOT NULL, "
                    + "before_item_fp TEXT NOT NULL, expected_after_item_fp TEXT NOT NULL, "
                    + "live_after_item_fp TEXT, before_xp INTEGER NOT NULL, expected_after_xp INTEGER NOT NULL, "
                    + "player_dat_state TEXT NOT NULL CHECK(player_dat_state IN "
                    + "('NOT_APPLICABLE','PENDING','VERIFIED','FAILED')), "
                    + "status TEXT NOT NULL CHECK(status IN "
                    + "('APPLYING','LIVE_APPLIED','COMMITTED','FAILED_ROLLED_BACK','REVIEW_REQUIRED',"
                    + "'RESOLVED_MANUAL')), "
                    + "note TEXT, created_ms INTEGER NOT NULL, updated_ms INTEGER NOT NULL, "
                    + "CHECK(NOT (status = 'LIVE_APPLIED' AND player_dat_state = 'NOT_APPLICABLE')))";
    private static final String DDL_AUDIT =
            "CREATE TABLE IF NOT EXISTS mending_ops_audit("
                    + "audit_id TEXT PRIMARY KEY, op_id TEXT UNIQUE NOT NULL, resolver_uuid TEXT NOT NULL, "
                    + "decision TEXT NOT NULL CHECK(decision IN ('FORCE_RESOLVED_MANUAL')), "
                    + "note TEXT NOT NULL, before_evidence TEXT, live_evidence TEXT, "
                    + "resolved_ms INTEGER NOT NULL)";

    private static final Runnable POISON_PILL = () -> {};

    @FunctionalInterface
    private interface SqlWork {
        boolean run(Connection connection) throws Exception;
    }

    /** One reservation row (Step 1 of BetterMending). */
    public record ReserveRequest(
            String opId,
            UUID playerUuid,
            String sessionId,
            long bootGen,
            long opGen,
            int beforeSlot,
            String beforeItemFp,
            String expectedAfterItemFp,
            long beforeXp,
            long expectedAfterXp,
            long createdMs) {}

    private final Path dbFile;
    private final Logger logger;
    private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);
    private final ConcurrentHashMap<String, AtomicBoolean> applyStartedByOp =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> opPlayerUuid = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> playersWithReviewRequired = ConcurrentHashMap.newKeySet();
    private final AtomicLong txCount = new AtomicLong(0L);
    private final AtomicLong totalOps = new AtomicLong(0L);
    private final AtomicLong committedOps = new AtomicLong(0L);
    private final AtomicLong reviewRequiredOps = new AtomicLong(0L);
    private final AtomicLong rolledBackOps = new AtomicLong(0L);
    private final Object durationLock = new Object();
    private final List<Double> txDurationsMs = new ArrayList<>();
    private final List<Double> datSaveDurationsMs = new ArrayList<>();
    private final List<Double> datReadDurationsMs = new ArrayList<>();
    private final AtomicBoolean opened = new AtomicBoolean(false);
    private final AtomicBoolean shutdownStarted = new AtomicBoolean(false);
    private volatile boolean healthy = false;
    private volatile boolean intakeOpen = false;
    private volatile boolean shuttingDown = false;
    private volatile long bootGen = 0L;
    private volatile String bootId = "";
    private volatile List<String> quarantinedOpIds = List.of();
    private final long processStartMs = ManagementFactory.getRuntimeMXBean().getStartTime();
    private final long jvmPid = ProcessHandle.current().pid();
    private Thread writerThread;
    private Connection connection; // writer-thread owned

    public MendingOpsStore(Path dbFile, Logger logger) {
        this.dbFile = dbFile;
        this.logger = logger != null ? logger : Logger.getLogger(MendingOpsStore.class.getName());
    }

    public Path dbFile() {
        return dbFile;
    }

    public boolean isIntakeOpen() {
        return intakeOpen && healthy && !shuttingDown;
    }

    public boolean isHealthy() {
        return healthy;
    }

    public long bootGen() {
        return bootGen;
    }

    public String bootId() {
        return bootId;
    }

    public long jvmPid() {
        return jvmPid;
    }

    public long processStartMs() {
        return processStartMs;
    }

    public int queueDepth() {
        return queue.size();
    }

    public long txCount() {
        return txCount.get();
    }

    public List<String> quarantinedOpIds() {
        return quarantinedOpIds;
    }

    /** True while this player owns at least one unresolved {@code REVIEW_REQUIRED} op. */
    public boolean hasUnresolvedReviewRequired(UUID playerUuid) {
        return playerUuid != null && playersWithReviewRequired.contains(playerUuid);
    }

    /** Registers the per-op apply-started flag (set by BetterMending Step 3). */
    public void registerApplyStarted(String opId, AtomicBoolean flag) {
        if (opId != null && flag != null) {
            applyStartedByOp.put(opId, flag);
        }
    }

    public void unregisterApplyStarted(String opId) {
        if (opId != null) {
            applyStartedByOp.remove(opId);
        }
    }

    public void recordDatSaveWriteMs(double ms) {
        recordDuration(datSaveDurationsMs, ms);
    }

    public void recordDatSnapshotReadMs(double ms) {
        recordDuration(datReadDurationsMs, ms);
    }

    /**
     * Opens the writer thread and runs startup recovery synchronously (plugin enable only):
     * schema/pragma setup, {@code boot_gen} bump with {@code clean_shutdown=0}, quarantine of all
     * pending rows, then intake opens.
     */
    public boolean open() {
        if (!opened.compareAndSet(false, true)) {
            return healthy;
        }
        writerThread = new Thread(this::writerLoop, "fugu-mending-writer");
        writerThread.setDaemon(true);
        writerThread.start();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        // Init runs raw on the writer thread (it opens the connection the other tasks assume).
        boolean offered =
                queue.offer(
                        () -> {
                            boolean result = false;
                            try {
                                result = initOnWriter();
                            } catch (Throwable e) {
                                logger.log(Level.WARNING, "mending-ops.db init crashed", e);
                                healthy = false;
                            }
                            ok.set(result);
                            latch.countDown();
                        });
        if (!offered) {
            latch.countDown();
        }
        try {
            boolean done = latch.await(15, TimeUnit.SECONDS);
            if (!done) {
                logger.warning("mending-ops.db init timed out; intake stays closed");
                healthy = false;
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            healthy = false;
            return false;
        }
        return ok.get() && healthy;
    }

    /** Reserves one op as {@code APPLYING}/{@code PENDING} (durable before any apply). */
    public CompletableFuture<Boolean> reserve(ReserveRequest request) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        if (request == null) {
            future.complete(false);
            return future;
        }
        submitNow(
                conn -> {
                    long now = System.currentTimeMillis();
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT INTO mending_ops(op_id, player_uuid, session_id, boot_gen, "
                                            + "op_gen, before_slot, before_item_fp, expected_after_item_fp, "
                                            + "live_after_item_fp, before_xp, expected_after_xp, "
                                            + "player_dat_state, status, note, created_ms, updated_ms) "
                                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                        ps.setString(1, request.opId());
                        ps.setString(2, String.valueOf(request.playerUuid()));
                        ps.setString(3, request.sessionId());
                        ps.setLong(4, request.bootGen());
                        ps.setLong(5, request.opGen());
                        ps.setInt(6, request.beforeSlot());
                        ps.setString(7, request.beforeItemFp());
                        ps.setString(8, request.expectedAfterItemFp());
                        ps.setNull(9, java.sql.Types.VARCHAR);
                        ps.setLong(10, request.beforeXp());
                        ps.setLong(11, request.expectedAfterXp());
                        ps.setString(12, "PENDING");
                        ps.setString(13, "APPLYING");
                        ps.setNull(14, java.sql.Types.VARCHAR);
                        ps.setLong(15, request.createdMs() > 0 ? request.createdMs() : now);
                        ps.setLong(16, now);
                        int updated = ps.executeUpdate();
                        if (updated == 1) {
                            totalOps.incrementAndGet();
                            opPlayerUuid.put(request.opId(), String.valueOf(request.playerUuid()));
                        }
                        return updated == 1;
                    }
                },
                future,
                null);
        return future;
    }

    /** Marks an op {@code LIVE_APPLIED} after live re-read verification (Step 3). */
    public CompletableFuture<Boolean> updateLiveApplied(String opId, String liveAfterItemFp) {
        return submitStatusUpdate(opId, conn -> {
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE mending_ops SET status='LIVE_APPLIED', live_after_item_fp=?, "
                                    + "updated_ms=? WHERE op_id=? AND status='APPLYING'")) {
                ps.setString(1, liveAfterItemFp);
                ps.setLong(2, System.currentTimeMillis());
                ps.setString(3, opId);
                return ps.executeUpdate() == 1;
            }
        });
    }

    /** Marks an op {@code VERIFIED}/{@code COMMITTED} after .dat verification (Step 4). */
    public CompletableFuture<Boolean> updateCommitted(String opId) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        submitNow(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "UPDATE mending_ops SET status='COMMITTED', player_dat_state='VERIFIED', "
                                            + "updated_ms=? WHERE op_id=? AND status='LIVE_APPLIED'")) {
                        ps.setLong(1, System.currentTimeMillis());
                        ps.setString(2, opId);
                        boolean ok = ps.executeUpdate() == 1;
                        if (ok) {
                            committedOps.incrementAndGet();
                        }
                        return ok;
                    }
                },
                future,
                null);
        return future;
    }

    /** Rolls back a never-applied (or fully restored) op: {@code FAILED_ROLLED_BACK}/{@code NOT_APPLICABLE}. */
    public CompletableFuture<Boolean> updateRolledBack(String opId, String note) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        submitNow(
                conn -> {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "UPDATE mending_ops SET status='FAILED_ROLLED_BACK', "
                                            + "player_dat_state='NOT_APPLICABLE', note=?, updated_ms=? "
                                            + "WHERE op_id=? AND status IN ('APPLYING','LIVE_APPLIED')")) {
                        ps.setString(1, note);
                        ps.setLong(2, System.currentTimeMillis());
                        ps.setString(3, opId);
                        boolean ok = ps.executeUpdate() == 1;
                        if (ok) {
                            rolledBackOps.incrementAndGet();
                        }
                        return ok;
                    }
                },
                future,
                null);
        return future;
    }

    /**
     * Quarantines an op for manual review. When {@code datFailed} the dat state becomes {@code
     * FAILED}; otherwise the current dat state is kept.
     */
    public CompletableFuture<Boolean> updateReviewRequired(
            String opId, String note, boolean datFailed) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        submitNow(
                conn -> {
                    String sql =
                            datFailed
                                    ? "UPDATE mending_ops SET status='REVIEW_REQUIRED', "
                                            + "player_dat_state='FAILED', note=?, updated_ms=? "
                                            + "WHERE op_id=? AND status IN ('APPLYING','LIVE_APPLIED')"
                                    : "UPDATE mending_ops SET status='REVIEW_REQUIRED', note=?, "
                                            + "updated_ms=? WHERE op_id=? AND status IN "
                                            + "('APPLYING','LIVE_APPLIED')";
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        ps.setString(1, note);
                        ps.setLong(2, System.currentTimeMillis());
                        ps.setString(3, opId);
                        boolean ok = ps.executeUpdate() == 1;
                        if (ok) {
                            reviewRequiredOps.incrementAndGet();
                            markPlayerReview(opId);
                        }
                        return ok;
                    }
                },
                future,
                null);
        return future;
    }

    /** Manual resolution: audit row + {@code RESOLVED_MANUAL} in one transaction. */
    public CompletableFuture<Boolean> resolveManual(
            String opId,
            UUID resolverUuid,
            String note,
            String beforeEvidence,
            String liveEvidence) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        submitNow(
                conn -> {
                    long now = System.currentTimeMillis();
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT INTO mending_ops_audit(audit_id, op_id, resolver_uuid, "
                                            + "decision, note, before_evidence, live_evidence, resolved_ms) "
                                            + "VALUES(?,?,?,?,?,?,?,?)")) {
                        ps.setString(1, UUID.randomUUID().toString());
                        ps.setString(2, opId);
                        ps.setString(3, String.valueOf(resolverUuid));
                        ps.setString(4, "FORCE_RESOLVED_MANUAL");
                        ps.setString(5, note == null ? "" : note);
                        ps.setString(6, beforeEvidence);
                        ps.setString(7, liveEvidence);
                        ps.setLong(8, now);
                        if (ps.executeUpdate() != 1) {
                            return false;
                        }
                    }
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "UPDATE mending_ops SET status='RESOLVED_MANUAL', note=?, "
                                            + "updated_ms=? WHERE op_id=?")) {
                        ps.setString(1, note);
                        ps.setLong(2, now);
                        ps.setString(3, opId);
                        boolean ok = ps.executeUpdate() == 1;
                        if (ok && reviewRequiredOps.get() > 0) {
                            reviewRequiredOps.decrementAndGet();
                        }
                        if (ok) {
                            refreshPlayerReview(conn, opId);
                        }
                        return ok;
                    }
                },
                future,
                null);
        return future;
    }

    /** Snapshot for {@code EnchantDurabilityQuerySpi.mendingMetrics()}. */
    public MendingMetricsSnapshot metrics() {
        List<Double> tx;
        List<Double> save;
        List<Double> read;
        synchronized (durationLock) {
            tx = new ArrayList<>(txDurationsMs);
            save = new ArrayList<>(datSaveDurationsMs);
            read = new ArrayList<>(datReadDurationsMs);
        }
        return new MendingMetricsSnapshot(
                totalOps.get(),
                committedOps.get(),
                reviewRequiredOps.get(),
                rolledBackOps.get(),
                txCount.get(),
                queueDepth(),
                percentile(tx, 0.95),
                maxOrNaN(tx),
                percentile(save, 0.95),
                maxOrNaN(save),
                percentile(read, 0.95),
                maxOrNaN(read),
                healthy && !shuttingDown);
    }

    /**
     * Single bounded stop (total {@code <= 5,000 ms}): closes intake, shortens {@code
     * busy_timeout}, converges never-started {@code APPLYING} rows, writes the clean-shutdown
     * marker only when drained in time, then stops the writer.
     *
     * @return true when the clean marker was written in time
     */
    public boolean shutdown(long deadlineNanos) {
        if (!shutdownStarted.compareAndSet(false, true)) {
            return healthy;
        }
        intakeOpen = false;
        shuttingDown = true;
        long deadline = deadlineNanos > 0 ? deadlineNanos : System.nanoTime() + msToNanos(SHUTDOWN_DEADLINE_MS);
        AtomicBoolean cleanWritten = new AtomicBoolean(false);
        CountDownLatch drained = new CountDownLatch(1);
        boolean queued = offerTask(() -> {
            try {
                drainOnWriter(deadline);
                cleanWritten.set(writeCleanMarkerOnWriter());
            } catch (Exception e) {
                logger.log(Level.WARNING, "mending-ops drain failed", e);
            } finally {
                drained.countDown();
            }
        }, deadline);
        if (queued) {
            long remainMs = remainingMs(deadline);
            try {
                drained.await(Math.max(0L, remainMs), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        // Poison the writer with a single non-blocking offer, then join with remaining time.
        if (!queue.offer(POISON_PILL)) {
            logger.warning("mending writer queue full at shutdown; poison pill could not be queued");
        }
        Thread t = writerThread;
        if (t != null) {
            long remainMs = remainingMs(deadline);
            try {
                t.join(Math.max(1L, remainMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        boolean clean = cleanWritten.get() && drained.getCount() == 0;
        if (!clean) {
            logger.warning("mending-ops.db shutdown exceeded its bounded deadline; "
                    + "clean_shutdown marker not written");
        }
        return clean;
    }

    // ------------------------------------------------------------------ writer internals

    private void writerLoop() {
        try {
            while (true) {
                Runnable task;
                try {
                    task = queue.take();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (task == POISON_PILL) {
                    break;
                }
                try {
                    task.run();
                } catch (Throwable e) {
                    logger.log(Level.WARNING, "mending writer task failed", e);
                }
            }
        } finally {
            Connection c = connection;
            connection = null;
            if (c != null) {
                try {
                    c.close();
                } catch (SQLException ignored) {
                    // closing on shutdown
                }
            }
        }
    }

    private boolean initOnWriter() {
        try {
            Files.createDirectories(dbFile.toAbsolutePath().getParent());
        } catch (IOException e) {
            logger.log(Level.WARNING, "cannot create mending-ops.db directory", e);
            healthy = false;
            return false;
        }
        Connection conn;
        try {
            conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
        } catch (SQLException e) {
            logger.log(Level.WARNING, "cannot open mending-ops.db", e);
            healthy = false;
            return false;
        }
        connection = conn;
        try {
            executePragmas(conn, 5000);
            int userVersion = queryUserVersion(conn);
            boolean tablesExist = hasAllTables(conn);
            if (userVersion == 0 && !tablesExist) {
                createSchema(conn);
            } else if (userVersion != 1 || !tablesExist) {
                logger.warning("mending-ops.db schema/version mismatch (user_version="
                        + userVersion + ", tables=" + tablesExist + "); intake closed");
                healthy = false;
                intakeOpen = false;
                return false;
            }
            long prevBootGen = 0L;
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT boot_gen FROM mending_runtime_meta ORDER BY boot_gen DESC LIMIT 1")) {
                if (rs.next()) {
                    prevBootGen = rs.getLong(1);
                }
            }
            bootGen = prevBootGen + 1L;
            bootId = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "INSERT INTO mending_runtime_meta(boot_gen, boot_id, jvm_pid, jvm_start_ms, "
                                    + "clean_shutdown, clean_shutdown_ms) VALUES(?,?,?,?,0,NULL)")) {
                ps.setLong(1, bootGen);
                ps.setString(2, bootId);
                ps.setLong(3, jvmPid);
                ps.setLong(4, processStartMs);
                if (ps.executeUpdate() != 1) {
                    throw new SQLException("runtime meta insert failed");
                }
            }
            // Quarantine every pending row (no world/.dat matching for mending ops).
            List<String> pending = new ArrayList<>();
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery(
                            "SELECT op_id FROM mending_ops WHERE status IN ('APPLYING','LIVE_APPLIED') "
                                    + "ORDER BY created_ms ASC, op_id ASC")) {
                while (rs.next()) {
                    pending.add(rs.getString(1));
                }
            }
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE mending_ops SET status='REVIEW_REQUIRED', updated_ms=? "
                                    + "WHERE status IN ('APPLYING','LIVE_APPLIED')")) {
                ps.setLong(1, now);
                ps.executeUpdate();
            }
            quarantinedOpIds = List.copyOf(pending);
            reviewRequiredOps.set(pending.size());
            loadCounts(conn);
            loadReviewIndexes(conn);
            healthy = true;
            intakeOpen = true;
            // txCount counts real operation transactions only (never the init/bootstrap pass).
            return true;
        } catch (Exception e) {
            logger.log(Level.WARNING, "mending-ops.db init failed", e);
            healthy = false;
            intakeOpen = false;
            return false;
        }
    }

    private void loadReviewIndexes(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT op_id, player_uuid FROM mending_ops")) {
            while (rs.next()) {
                opPlayerUuid.put(rs.getString(1), rs.getString(2));
            }
        }
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT DISTINCT player_uuid FROM mending_ops WHERE status='REVIEW_REQUIRED'")) {
            while (rs.next()) {
                try {
                    playersWithReviewRequired.add(UUID.fromString(rs.getString(1)));
                } catch (RuntimeException ignored) {
                    // unparseable stored uuid: metrics counts only
                }
            }
        }
    }

    private void markPlayerReview(String opId) {
        String playerUuid = opPlayerUuid.get(opId);
        if (playerUuid == null) {
            return;
        }
        try {
            playersWithReviewRequired.add(UUID.fromString(playerUuid));
        } catch (RuntimeException ignored) {
            // unparseable stored uuid: metrics counts only
        }
    }

    private void refreshPlayerReview(Connection conn, String opId) throws SQLException {
        String playerUuid = opPlayerUuid.get(opId);
        if (playerUuid == null) {
            return;
        }
        UUID playerId;
        try {
            playerId = UUID.fromString(playerUuid);
        } catch (RuntimeException e) {
            return;
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT COUNT(*) FROM mending_ops WHERE player_uuid=? AND status='REVIEW_REQUIRED'")) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                long remaining = rs.next() ? rs.getLong(1) : 0L;
                if (remaining > 0) {
                    playersWithReviewRequired.add(playerId);
                } else {
                    playersWithReviewRequired.remove(playerId);
                }
            }
        }
    }

    private void loadCounts(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*), "
                                + "COALESCE(SUM(status='COMMITTED'),0), "
                                + "COALESCE(SUM(status='REVIEW_REQUIRED'),0), "
                                + "COALESCE(SUM(status='FAILED_ROLLED_BACK'),0) FROM mending_ops")) {
            if (rs.next()) {
                totalOps.set(rs.getLong(1));
                committedOps.set(rs.getLong(2));
                // reviewRequiredOps was set from the quarantine list; keep the DB total instead.
                reviewRequiredOps.set(rs.getLong(3));
                rolledBackOps.set(rs.getLong(4));
            }
        }
    }

    private void drainOnWriter(long deadlineNanos) throws Exception {
        Connection conn = connection;
        if (conn == null) {
            return;
        }
        long remainMs = remainingMs(deadlineNanos);
        executePragmas(conn, (int) Math.max(0L, Math.min(1000L, remainMs)));
        List<String> applying = new ArrayList<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT op_id FROM mending_ops WHERE status='APPLYING'")) {
            while (rs.next()) {
                applying.add(rs.getString(1));
            }
        }
        long now = System.currentTimeMillis();
        for (String opId : applying) {
            if (System.nanoTime() >= deadlineNanos) {
                break;
            }
            AtomicBoolean started = applyStartedByOp.get(opId);
            if (started != null && started.get()) {
                continue; // apply may be live; leave for next-boot quarantine
            }
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "UPDATE mending_ops SET status='FAILED_ROLLED_BACK', "
                                    + "player_dat_state='NOT_APPLICABLE', note='shutdown_before_apply', "
                                    + "updated_ms=? WHERE op_id=? AND status='APPLYING'")) {
                ps.setLong(1, now);
                ps.setString(2, opId);
                if (ps.executeUpdate() == 1) {
                    rolledBackOps.incrementAndGet();
                }
            }
        }
    }

    private boolean writeCleanMarkerOnWriter() {
        Connection conn = connection;
        if (conn == null || bootGen <= 0) {
            return false;
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "UPDATE mending_runtime_meta SET clean_shutdown=1, clean_shutdown_ms=? "
                                + "WHERE boot_gen=? AND clean_shutdown=0")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setLong(2, bootGen);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            logger.log(Level.WARNING, "mending clean_shutdown marker failed", e);
            return false;
        }
    }

    private CompletableFuture<Boolean> submitStatusUpdate(String opId, SqlWork work) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        submitNow(conn -> work.run(conn), future, null);
        return future;
    }

    /**
     * Enqueues {@code work} on the writer thread inside one transaction. When {@code future} is
     * non-null it completes with the work result (false on any failure). When {@code latch} is
     * non-null it counts down after completion.
     */
    private void submitNow(SqlWork work, CompletableFuture<Boolean> future, CountDownLatch latch) {
        Runnable task = () -> {
            long start = System.nanoTime();
            boolean ok = false;
            Connection conn = connection;
            if (conn == null) {
                healthy = false;
            } else {
                boolean previousAutoCommit = true;
                try {
                    previousAutoCommit = conn.getAutoCommit();
                    conn.setAutoCommit(false);
                    ok = work.run(conn);
                    if (ok) {
                        conn.commit();
                        txCount.incrementAndGet();
                    } else {
                        conn.rollback();
                    }
                } catch (Exception e) {
                    ok = false;
                    healthy = false;
                    try {
                        conn.rollback();
                    } catch (SQLException ignored) {
                        // rollback best effort
                    }
                    logger.log(Level.WARNING, "mending-ops write failed", e);
                } finally {
                    try {
                        conn.setAutoCommit(previousAutoCommit);
                    } catch (SQLException ignored) {
                        // restore best effort
                    }
                }
            }
            recordTxDuration(System.nanoTime() - start);
            if (future != null) {
                future.complete(ok);
            }
            if (latch != null) {
                latch.countDown();
            }
        };
        if (!offerTask(task, System.nanoTime() + msToNanos(5000L))) {
            healthy = false;
            if (future != null) {
                future.complete(false);
            }
            if (latch != null) {
                latch.countDown();
            }
        }
    }

    /**
     * Single non-blocking offer: the caller (potentially the main thread) never sleeps or blocks
     * waiting for queue space. A full queue fails the submission immediately (fail-closed).
     */
    private boolean offerTask(Runnable task, long deadlineNanos) {
        return queue.offer(task);
    }

    private void recordTxDuration(long nanos) {
        recordDuration(txDurationsMs, nanos / 1_000_000.0);
    }

    private void recordDuration(List<Double> series, double ms) {
        if (!Double.isFinite(ms) || ms < 0.0) {
            return;
        }
        synchronized (durationLock) {
            series.add(ms);
            while (series.size() > 2048) {
                series.remove(0);
            }
        }
    }

    private static void executePragmas(Connection conn, int busyTimeoutMs) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA busy_timeout=" + Math.max(0, busyTimeoutMs));
            st.execute("PRAGMA foreign_keys=ON");
        }
    }

    private static int queryUserVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static boolean hasAllTables(Connection conn) throws SQLException {
        java.util.Set<String> found = new java.util.HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT name FROM sqlite_master WHERE type='table'")) {
            while (rs.next()) {
                found.add(rs.getString(1));
            }
        }
        return found.contains("mending_runtime_meta")
                && found.contains("mending_ops")
                && found.contains("mending_ops_audit");
    }

    private static void createSchema(Connection conn) throws SQLException {
        boolean previousAutoCommit = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute(DDL_RUNTIME_META);
                st.execute(DDL_OPS);
                st.execute(DDL_AUDIT);
                st.execute("PRAGMA user_version=1");
            }
            conn.commit();
        } catch (SQLException e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(previousAutoCommit);
        }
    }

    private static long msToNanos(long ms) {
        return TimeUnit.MILLISECONDS.toNanos(Math.max(0L, ms));
    }

    private static long remainingMs(long deadlineNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
    }

    static double percentile(List<Double> values, double p) {
        if (values == null || values.isEmpty()) {
            return Double.NaN;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int index = (int) Math.ceil(p * sorted.size()) - 1;
        index = Math.max(0, Math.min(sorted.size() - 1, index));
        return sorted.get(index);
    }

    private static double maxOrNaN(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return Double.NaN;
        }
        return Collections.max(values);
    }
}
