package dev.fugu.core.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single long-lived SQLite writer with WAL/FULL/foreign_keys and a bounded queue.
 * Callers succeed only after COMMIT completes; close() drains queued tasks gracefully (BUG-012)
 * and supports post-COMMIT publication hooks (BUG-135).
 */
public final class SingleWriterSqliteEngine implements AutoCloseable {
    public static final class QueueFullException extends RuntimeException {
        public QueueFullException() {
            super("writer queue full");
        }
    }

    private final BlockingQueue<WriteTask<?>> queue;
    private final Thread writerThread;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Connection connection;
    private final List<Runnable> afterCommitHooks = new ArrayList<>();

    public SingleWriterSqliteEngine(String jdbcUrl, int queueCapacity) {
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("queueCapacity must be >= 1");
        }
        this.queue = new ArrayBlockingQueue<>(queueCapacity);
        try {
            this.connection = DriverManager.getConnection(jdbcUrl);
            configurePragmas(connection);
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to open sqlite", ex);
        }
        this.writerThread = new Thread(this::runLoop, "fugu-sqlite-writer");
        this.writerThread.setDaemon(true);
        // Nested types (records/enums) resolve on this thread; inherit the plugin loader, not TCCL.
        this.writerThread.setContextClassLoader(SingleWriterSqliteEngine.class.getClassLoader());
        this.writerThread.start();
    }

    public Connection connection() {
        return connection;
    }

    /**
     * Registers a hook executed on the writer thread ONLY after the current transaction COMMITs
     * successfully, before the task's future completes. Discarded on rollback (BUG-135).
     */
    public void afterCommit(Runnable hook) {
        Objects.requireNonNull(hook, "hook");
        if (Thread.currentThread() != writerThread) {
            throw new IllegalStateException("afterCommit must be called on writer thread");
        }
        afterCommitHooks.add(hook);
    }

    public <T> CompletableFuture<T> submit(Callable<T> work) {
        Objects.requireNonNull(work, "work");
        if (!running.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException("engine closed"));
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        WriteTask<T> task = new WriteTask<>(work, future);
        if (!queue.offer(task)) {
            future.completeExceptionally(new QueueFullException());
            return future;
        }
        // Re-check after offer to close the submit-vs-close race window.
        if (!running.get() && queue.remove(task)) {
            future.completeExceptionally(new IllegalStateException("engine closed"));
        }
        return future;
    }

    public <T> T submitAndJoin(Callable<T> work) {
        try {
            return submit(work).get(30, TimeUnit.SECONDS);
        } catch (Exception ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            if (cause instanceof QueueFullException q) {
                throw q;
            }
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException(cause);
        }
    }

    private void runLoop() {
        try {
            while (running.get() || !queue.isEmpty()) {
                try {
                    WriteTask<?> task =
                            running.get()
                                    ? queue.poll(50, TimeUnit.MILLISECONDS)
                                    : queue.poll();
                    if (task == null) {
                        continue;
                    }
                    executeTask(task);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } finally {
            failRemainingQueued();
        }
    }

    private void failRemainingQueued() {
        WriteTask<?> abandoned;
        while ((abandoned = queue.poll()) != null) {
            abandoned.future.completeExceptionally(new IllegalStateException("engine closed"));
        }
    }

    private <T> void executeTask(WriteTask<T> task) {
        afterCommitHooks.clear();
        try {
            try (Statement begin = connection.createStatement()) {
                begin.execute("BEGIN IMMEDIATE");
            }
            T result = task.work.call();
            try (Statement commit = connection.createStatement()) {
                commit.execute("COMMIT");
            }
            for (Runnable hook : afterCommitHooks) {
                hook.run();
            }
            afterCommitHooks.clear();
            task.future.complete(result);
        } catch (Throwable ex) {
            afterCommitHooks.clear();
            try (Statement rollback = connection.createStatement()) {
                rollback.execute("ROLLBACK");
            } catch (SQLException ignored) {
                // best effort
            }
            task.future.completeExceptionally(ex);
        }
    }

    private static void configurePragmas(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
        try (var rs = connection.createStatement().executeQuery("PRAGMA journal_mode")) {
            if (!rs.next()) {
                throw new IllegalStateException("journal_mode query failed");
            }
            String mode = rs.getString(1);
            // In-memory DBs cannot use WAL; file-backed DBs must.
            if (!"wal".equalsIgnoreCase(mode) && !"memory".equalsIgnoreCase(mode)) {
                throw new IllegalStateException("journal_mode must be WAL (or memory for :memory:): " + mode);
            }
        }
        try (var rs = connection.createStatement().executeQuery("PRAGMA synchronous")) {
            if (!rs.next() || rs.getInt(1) != 2) {
                throw new IllegalStateException("synchronous must be FULL(2)");
            }
        }
        try (var rs = connection.createStatement().executeQuery("PRAGMA foreign_keys")) {
            if (!rs.next() || rs.getInt(1) != 1) {
                throw new IllegalStateException("foreign_keys must be ON");
            }
        }
    }

    @Override
    public void close() {
        running.set(false);
        try {
            // Drain queued tasks gracefully without interrupting the writer mid-drain (BUG-012).
            writerThread.join(10_000);
            if (writerThread.isAlive()) {
                writerThread.interrupt();
                writerThread.join(2_000);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            writerThread.interrupt();
        } finally {
            failRemainingQueued();
        }
        try {
            connection.close();
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to close sqlite", ex);
        }
    }

    private record WriteTask<T>(Callable<T> work, CompletableFuture<T> future) {}
}
