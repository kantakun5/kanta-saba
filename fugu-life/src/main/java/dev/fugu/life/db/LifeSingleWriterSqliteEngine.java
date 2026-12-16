package dev.fugu.life.db;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sandbox single-writer engine for Fugu Life (spec 3.2.1 / 3.9).
 *
 * <p>All writes run on one dedicated writer thread (its context class loader is pinned to this
 * class's loader) inside {@code BEGIN IMMEDIATE ... COMMIT}. Every transaction handle ends in
 * exactly one exclusive {@link TxOutcome}: {@code NOT_STARTED} (BEGIN never started/failed),
 * {@code COMMITTED} (COMMIT returned normally; a never-executed rollback is never an error),
 * {@code ROLLED_BACK} (explicit ROLLBACK after a pre-commit failure returned normally; rollback
 * failures are never swallowed) or {@code OUTCOME_UNKNOWN}. A caller-side wait timeout produces
 * only a <em>provisional</em> {@code OUTCOME_UNKNOWN} for that caller; the engine keeps watching
 * the final classification. Only a final {@code OUTCOME_UNKNOWN} poisons the engine: the
 * outcome future still signals that classification immediately, but the result future is
 * completed only after the recovery sequence below finishes, so result observers and
 * {@link #close()} never race a writer that is still recovering. The
 * contaminated connection is force-closed and the strict recovery order runs — (1) writer ended,
 * fresh connection + all mandatory PRAGMAs + WAL + {@code integrity_check=ok}; (2) B1..B5 durable
 * fact reconciliation via {@link RecoveryReconciler}; (3) {@code IN_FLIGHT -> UNKNOWN_PENDING}
 * normalization, then the B5 re-check. Synchronous re-entry from the writer thread fails fast.
 *
 * <p>Sandbox fault injection ({@link #setNextFault}) exists solely so unit tests can reproduce
 * commit/rollback failures deterministically against disposable temp files.
 */
public final class LifeSingleWriterSqliteEngine implements AutoCloseable {

    /** Exclusive final classification of one writer transaction. */
    public enum TxOutcome {
        NOT_STARTED,
        COMMITTED,
        ROLLED_BACK,
        OUTCOME_UNKNOWN
    }

    /** Transaction body. Must not BEGIN/COMMIT/ROLLBACK itself nor re-enter this engine. */
    @FunctionalInterface
    public interface TxWork<T> {
        T run(Connection connection) throws Exception;
    }

    /** Read body executed on the writer thread without a write transaction. */
    @FunctionalInterface
    public interface SqlWork<T> {
        T run(Connection connection) throws Exception;
    }

    /** Handles of one submitted write: final outcome future plus work-result future. */
    public record TxHandle<T>(CompletableFuture<TxOutcome> outcome, CompletableFuture<T> result) {
    }

    /** Thrown to synchronous callers when the final outcome is {@link TxOutcome#OUTCOME_UNKNOWN}. */
    public static final class OutcomeUnknownException extends RuntimeException {
        public OutcomeUnknownException(String message) {
            super(message);
        }
    }

    /** Thrown when submitting to a poisoned engine whose recovery failed. */
    public static final class PoisonedException extends RuntimeException {
        public PoisonedException(String message) {
            super(message);
        }
    }

    /** Sandbox-only deterministic failure injection for unit tests. */
    public enum TxFault {
        NONE,
        FAIL_COMMIT_AFTER_WORK,
        FAIL_ROLLBACK
    }

    /**
     * Recovery hooks run on the writer thread in the strict order: step 2 (B1..B5 durable-fact
     * reconciliation on the clean connection) runs before step 3 normalization; step 4 is the
     * B5 re-check after normalization. Implementations must only read durable facts (plus, for
     * B5, apply at most the missing local completion) and never re-issue prior rights.
     */
    public interface RecoveryReconciler {
        default void reconcileB1B5(Connection connection) throws Exception {
        }

        default void recheckB5(Connection connection) throws Exception {
        }
    }

    public static final String RECOVERY_STEP_REOPEN = "REOPEN_AND_PRAGMA";
    public static final String RECOVERY_STEP_RECONCILE = "B1_B5_RECONCILE";
    public static final String RECOVERY_STEP_NORMALIZE = "NORMALIZE_IN_FLIGHT";
    public static final String RECOVERY_STEP_B5_RECHECK = "B5_RECHECK";

    private final LifeDatabase database;
    private final int currentBootEpoch;
    private final BlockingQueue<Task<?>> queue = new LinkedBlockingQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Object submitGate = new Object();
    private final List<String> recoverySteps = new ArrayList<>();
    private final Set<String> unpersistedExpiryObservedBusinesses = ConcurrentHashMap.newKeySet();
    private volatile boolean poisoned;
    private volatile TxFault nextFault = TxFault.NONE;
    private volatile RecoveryReconciler recoveryReconciler = new RecoveryReconciler() {
    };
    private volatile Thread writerThread;

    private record Task<T>(boolean write, TxWork<T> txWork, SqlWork<T> readWork,
                           CompletableFuture<TxOutcome> outcome,
                           CompletableFuture<T> result) {
    }

    public LifeSingleWriterSqliteEngine(LifeDatabase database) throws SQLException {
        this.database = Objects.requireNonNull(database, "database");
        this.currentBootEpoch = LifeDatabase.allocateBootEpoch(database.connection(), System.currentTimeMillis());
        Thread thread = new Thread(this::runLoop, "fugu-life-writer");
        thread.setDaemon(true);
        thread.setContextClassLoader(LifeSingleWriterSqliteEngine.class.getClassLoader());
        this.writerThread = thread;
        thread.start();
    }

    /** Convenience factory: opens the DB, allocates a fresh boot epoch, starts the writer. */
    public static LifeSingleWriterSqliteEngine open(java.nio.file.Path file) throws SQLException {
        return new LifeSingleWriterSqliteEngine(LifeDatabase.open(file));
    }

    public LifeDatabase database() {
        return database;
    }

    /** Boot epoch persisted for this process at startup; never reused by later boots. */
    public int currentBootEpoch() {
        return currentBootEpoch;
    }

    public boolean isClosed() {
        return closed.get();
    }

    /** True only while poisoned recovery is pending/failed; false after successful recovery. */
    public boolean isPoisoned() {
        return poisoned;
    }

    /** Ordered recovery step log (sandbox observability for tests). */
    public List<String> recoverySteps() {
        synchronized (recoverySteps) {
            return List.copyOf(recoverySteps);
        }
    }

    public void setRecoveryReconciler(RecoveryReconciler reconciler) {
        this.recoveryReconciler = Objects.requireNonNull(reconciler, "reconciler");
    }

    /** Sandbox test hook: injects one deterministic failure into the next write transaction. */
    public void setNextFault(TxFault fault) {
        this.nextFault = Objects.requireNonNull(fault, "fault");
    }

    // ---- per-business unpersisted-expiry block (spec 3.2.4 V6-3 common block) ----

    /** Registers a business whose expiry observation could not be persisted (in-memory authority). */
    public void registerUnpersistedExpiry(String businessId) {
        unpersistedExpiryObservedBusinesses.add(Objects.requireNonNull(businessId, "businessId"));
    }

    public boolean isUnpersistedExpiryObserved(String businessId) {
        return unpersistedExpiryObservedBusinesses.contains(businessId);
    }

    /**
     * Clears the in-memory block only after the expiry state was durably committed.
     * Callers must invoke this only after {@link #execute} has returned the committed
     * transaction result — never inside the {@code TxWork} before COMMIT — so that a
     * rollback or outcome-unknown keeps the in-memory block in place.
     */
    public void clearUnpersistedExpiry(String businessId) {
        unpersistedExpiryObservedBusinesses.remove(businessId);
    }

    public Set<String> unpersistedExpiryObservedBusinesses() {
        return Set.copyOf(unpersistedExpiryObservedBusinesses);
    }

    private void checkNotWriterThreadReentry() {
        if (Thread.currentThread() == writerThread) {
            throw new IllegalStateException(
                    "synchronous re-entry into LifeSingleWriterSqliteEngine from its writer thread is forbidden");
        }
    }

    private void checkAccepting() {
        if (closed.get()) {
            throw new IllegalStateException("life single-writer engine closed");
        }
        checkNotWriterThreadReentry();
    }

    /** Submits a write transaction; the handle's outcome future carries the final classification. */
    public <T> TxHandle<T> submit(TxWork<T> work) {
        Objects.requireNonNull(work, "work");
        CompletableFuture<TxOutcome> outcome = new CompletableFuture<>();
        CompletableFuture<T> result = new CompletableFuture<>();
        // Closed-check + offer are atomic w.r.t. close()'s closed=true (submitGate):
        // a task can never be offered after the writer drained and exited (orphan Future).
        synchronized (submitGate) {
            checkAccepting();
            queue.offer(new Task<>(true, work, null, outcome, result));
        }
        return new TxHandle<>(outcome, result);
    }

    /** Submits a read on the writer thread (blocked on the contaminated connection when poisoned). */
    public <T> CompletableFuture<T> read(SqlWork<T> work) {
        Objects.requireNonNull(work, "work");
        CompletableFuture<TxOutcome> outcome = new CompletableFuture<>();
        CompletableFuture<T> result = new CompletableFuture<>();
        synchronized (submitGate) {
            checkAccepting();
            queue.offer(new Task<>(false, null, work, outcome, result));
        }
        return result;
    }

    /**
     * Synchronous write: returns the work result on {@code COMMITTED}, rethrows the work failure
     * on {@code ROLLED_BACK}/{@code NOT_STARTED}, and throws {@link OutcomeUnknownException} on a
     * final {@code OUTCOME_UNKNOWN} (never a retry permission).
     */
    public <T> T execute(TxWork<T> work) throws Exception {
        TxHandle<T> handle = submit(work);
        TxOutcome outcome = handle.outcome().get();
        if (outcome == TxOutcome.COMMITTED) {
            return handle.result().get();
        }
        if (outcome == TxOutcome.OUTCOME_UNKNOWN) {
            // The outcome future signals the final classification immediately, but the result
            // future is only completed after the POISONED recovery sequence finishes; wait for
            // that delivery so synchronous callers never race close() against writer recovery.
            try {
                handle.result().get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
                // The exceptional result is the commit/rollback failure behind OUTCOME_UNKNOWN.
            }
            throw new OutcomeUnknownException(
                    "LOCAL_COMMIT_OUTCOME_UNKNOWN: durable outcome must be reconciled, never retried blindly");
        }
        // NOT_STARTED or ROLLED_BACK: surface the original failure.
        try {
            return handle.result().get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw new IllegalStateException(cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    /**
     * Caller-side wait with timeout. A timeout returns only the <em>provisional</em>
     * {@code OUTCOME_UNKNOWN} for this caller; the engine continues to final classification and
     * poisons/recovers only if that final classification is {@code OUTCOME_UNKNOWN}.
     */
    public TxOutcome awaitOutcome(TxHandle<?> handle, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(handle, "handle");
        Objects.requireNonNull(timeout, "timeout");
        try {
            return handle.outcome().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return TxOutcome.OUTCOME_UNKNOWN;
        } catch (ExecutionException e) {
            throw new IllegalStateException("outcome future failed unexpectedly", e.getCause());
        }
    }

    private void runLoop() {
        Thread.currentThread().setContextClassLoader(LifeSingleWriterSqliteEngine.class.getClassLoader());
        writerThread = Thread.currentThread();
        while (running.get() || !queue.isEmpty()) {
            Task<?> task;
            try {
                task = queue.poll(50, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (task == null) {
                continue;
            }
            try {
                executeTask(task);
            } catch (Throwable unexpected) {
                // Never let the writer die silently with queued handles unresolved.
                try {
                    task.outcome().complete(TxOutcome.OUTCOME_UNKNOWN);
                } catch (Throwable ignored) {
                    // best effort on a dying thread
                }
                task.result().completeExceptionally(unexpected);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private <T> void executeTask(Task<?> raw) {
        Task<T> task = (Task<T>) raw;
        if (poisoned) {
            task.result().completeExceptionally(
                    new PoisonedException("life writer POISONED; recovery pending/failed, writes and reads blocked"));
            task.outcome().complete(TxOutcome.NOT_STARTED);
            return;
        }
        if (!task.write()) {
            try {
                T value = task.readWork().run(database.connection());
                task.result().complete(value);
                task.outcome().complete(TxOutcome.COMMITTED);
            } catch (Throwable t) {
                task.result().completeExceptionally(t);
                task.outcome().complete(TxOutcome.ROLLED_BACK);
            }
            return;
        }
        TxFault fault = nextFault;
        nextFault = TxFault.NONE;
        Connection conn = database.connection();
        boolean begun = false;
        boolean commitStarted = false;
        TxOutcome outcome;
        T value = null;
        Throwable failure = null;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            begun = true;
            value = task.txWork().run(conn);
            commitStarted = true;
            if (fault == TxFault.FAIL_COMMIT_AFTER_WORK) {
                throw new SQLException("sandbox injected commit failure");
            }
            try (Statement st = conn.createStatement()) {
                st.execute("COMMIT");
            }
            outcome = TxOutcome.COMMITTED;
        } catch (Throwable t) {
            failure = t;
            if (!begun) {
                outcome = TxOutcome.NOT_STARTED;
            } else if (commitStarted) {
                outcome = TxOutcome.OUTCOME_UNKNOWN;
            } else {
                // Pre-commit failure: explicit ROLLBACK; its failure is never swallowed.
                try {
                    if (fault == TxFault.FAIL_ROLLBACK) {
                        throw new SQLException("sandbox injected rollback failure");
                    }
                    try (Statement st = conn.createStatement()) {
                        st.execute("ROLLBACK");
                    }
                    outcome = TxOutcome.ROLLED_BACK;
                } catch (Throwable rollbackFailure) {
                    outcome = TxOutcome.OUTCOME_UNKNOWN;
                    failure = rollbackFailure;
                }
            }
        }
        if (outcome == TxOutcome.OUTCOME_UNKNOWN) {
            // Signal the final classification first, then run the strict recovery sequence, and
            // only afterwards complete the result future. Result observers (and close()) thus
            // never proceed while the writer is still recovering on the fresh connection.
            task.outcome().complete(outcome);
            poisoned = true;
            recoverFromPoison();
            completeResult(task, value, failure, outcome);
            return;
        }
        completeResult(task, value, failure, outcome);
        task.outcome().complete(outcome);
    }

    private <T> void completeResult(Task<T> task, T value, Throwable failure, TxOutcome outcome) {
        if (outcome == TxOutcome.COMMITTED) {
            task.result().complete(value);
        } else if (failure != null) {
            task.result().completeExceptionally(failure);
        } else {
            task.result().completeExceptionally(new IllegalStateException("transaction " + outcome));
        }
    }

    private void logStep(String step) {
        synchronized (recoverySteps) {
            recoverySteps.add(step);
        }
    }

    /**
     * Strict recovery order (runs on the writer thread before any further task):
     * 1) close contaminated connection, reopen clean + PRAGMAs + WAL + integrity_check=ok;
     * 2) B1..B5 durable-fact reconciliation; 3) IN_FLIGHT normalization; 4) B5 re-check.
     * On failure the engine stays poisoned (all new work blocked) rather than guessing.
     */
    private void recoverFromPoison() {
        try {
            Connection old = null;
            try {
                old = database.connection();
            } catch (IllegalStateException ignored) {
                // database already closed; nothing to swap
            }
            if (old != null) {
                try {
                    old.close();
                } catch (SQLException ignored) {
                    // force-close of a contaminated connection: close failure must not mask recovery
                }
            }
            Connection fresh = LifeDatabase.openConnection(database.file());
            database.replaceConnection(fresh);
            logStep(RECOVERY_STEP_REOPEN);
            recoveryReconciler.reconcileB1B5(fresh);
            logStep(RECOVERY_STEP_RECONCILE);
            normalizeInFlight(fresh);
            logStep(RECOVERY_STEP_NORMALIZE);
            recoveryReconciler.recheckB5(fresh);
            logStep(RECOVERY_STEP_B5_RECHECK);
            poisoned = false;
        } catch (Throwable recoveryFailure) {
            poisoned = true;
        }
    }

    /** Startup/runtime normalization: every residual {@code IN_FLIGHT} row becomes UNKNOWN_PENDING. */
    public static void normalizeInFlight(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("BEGIN IMMEDIATE");
            try {
                st.executeUpdate("UPDATE life_pending_switches SET status='UNKNOWN_PENDING' WHERE status='IN_FLIGHT'");
                st.executeUpdate("UPDATE life_payout_outbox SET status='UNKNOWN_PENDING' WHERE status='IN_FLIGHT'");
                st.execute("COMMIT");
            } catch (SQLException e) {
                try {
                    st.execute("ROLLBACK");
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            }
        }
    }

    @Override
    public void close() {
        // Only the closed flag is set under submitGate (atomically w.r.t. submit/read
        // check+offer); join/drain/DB-close run outside the lock, so no deadlock.
        synchronized (submitGate) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
        }
        running.set(false);
        Thread thread = writerThread;
        if (thread != null && Thread.currentThread() != thread) {
            try {
                thread.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                thread.interrupt();
                try {
                    thread.join(1_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        Task<?> leftover;
        while ((leftover = queue.poll()) != null) {
            leftover.result().completeExceptionally(new IllegalStateException("engine closed"));
            leftover.outcome().complete(TxOutcome.NOT_STARTED);
        }
        try {
            database.close();
        } catch (SQLException e) {
            throw new IllegalStateException("failed to close life database", e);
        }
    }
}
