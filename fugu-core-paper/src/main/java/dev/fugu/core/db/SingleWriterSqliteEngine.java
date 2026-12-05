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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Single long-lived SQLite writer with WAL/FULL/foreign_keys and a bounded queue.
 * Callers succeed only after COMMIT completes.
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
    private final Object submitLock = new Object();
    private final ThreadLocal<List<Runnable>> postCommitHooks = new ThreadLocal<>();
    private final Connection connection;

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

    public <T> CompletableFuture<T> submit(Callable<T> work) {
        Objects.requireNonNull(work, "work");
        synchronized (submitLock) {
            if (!running.get()) {
                return CompletableFuture.failedFuture(new IllegalStateException("engine closed"));
            }
            CompletableFuture<T> future = new CompletableFuture<>();
            WriteTask<T> task = new WriteTask<>(work, future);
            if (!queue.offer(task)) {
                future.completeExceptionally(new QueueFullException());
            }
            return future;
        }
    }

    /**
     * Registers a hook to run on the writer thread immediately after the current transaction
     * commits. Discarded if the transaction rolls back.
     */
    public void afterCommit(Runnable hook) {
        Objects.requireNonNull(hook, "hook");
        List<Runnable> hooks = postCommitHooks.get();
        if (hooks == null) {
            throw new IllegalStateException("afterCommit must be called inside a writer transaction");
        }
        hooks.add(hook);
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
        while (running.get() || !queue.isEmpty()) {
            try {
                WriteTask<?> task = queue.poll(50, TimeUnit.MILLISECONDS);
                if (task == null) {
                    continue;
                }
                executeTask(task);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private <T> void executeTask(WriteTask<T> task) {
        List<Runnable> hooks = new ArrayList<>();
        postCommitHooks.set(hooks);
        boolean committed = false;
        try {
            try (Statement begin = connection.createStatement()) {
                begin.execute("BEGIN IMMEDIATE");
            }
            T result = task.work.call();
            try (Statement commit = connection.createStatement()) {
                commit.execute("COMMIT");
            }
            committed = true;
            postCommitHooks.remove();
            runPostCommitHooks(hooks);
            task.future.complete(result);
        } catch (Throwable ex) {
            if (!committed) {
                try (Statement rollback = connection.createStatement()) {
                    rollback.execute("ROLLBACK");
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            task.future.completeExceptionally(ex);
        } finally {
            postCommitHooks.remove();
        }
    }

    private static void runPostCommitHooks(List<Runnable> hooks) {
        for (Runnable hook : hooks) {
            try {
                hook.run();
            } catch (Throwable ex) {
                // Post-commit observers must not fail an already-committed transaction.
                Logger.getLogger(SingleWriterSqliteEngine.class.getName())
                        .log(Level.WARNING, "post-commit hook failed", ex);
            }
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
    public synchronized void close() {
        synchronized (submitLock) {
            running.set(false);
        }
        if (Thread.currentThread() != writerThread) {
            try {
                writerThread.join(5_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            if (writerThread.isAlive()) {
                writerThread.interrupt();
                try {
                    writerThread.join(1_000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        WriteTask<?> leftover;
        while ((leftover = queue.poll()) != null) {
            leftover.future.completeExceptionally(new CancellationException("engine closed"));
        }
        try {
            connection.close();
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to close sqlite", ex);
        }
    }

    private record WriteTask<T>(Callable<T> work, CompletableFuture<T> future) {}
}
