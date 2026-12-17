package dev.fugu.life.plugin;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Production {@link LifePluginRuntime}: one daemon DB thread behind a bounded
 * queue (default {@link LifePluginRuntime#DEFAULT_DB_QUEUE_CAPACITY}).
 * Saturation rejects new work by returning {@code false} from
 * {@link #submitDbTask} instead of throwing on the main thread, and result
 * delivery goes back through the Bukkit scheduler ({@code runTask}). A
 * {@code null} plugin (package-private test constructor only) runs main
 * actions inline so the bounded queue can be unit-tested without a server.
 */
public final class BukkitLifePluginRuntime implements LifePluginRuntime {

    private final JavaPlugin plugin;
    private final ThreadPoolExecutor dbExecutor;
    private final AtomicBoolean shutdown = new AtomicBoolean(false);

    public BukkitLifePluginRuntime(JavaPlugin plugin) {
        this(plugin, LifePluginRuntime.DEFAULT_DB_QUEUE_CAPACITY);
    }

    BukkitLifePluginRuntime(JavaPlugin plugin, int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("db queue capacity must be >= 1: " + capacity);
        }
        this.plugin = plugin;
        ThreadFactory factory = new ThreadFactory() {
            private final AtomicInteger seq = new AtomicInteger(0);

            @Override
            public Thread newThread(Runnable task) {
                Thread thread = new Thread(task, "fugu-life-db-" + seq.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
        };
        this.dbExecutor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(capacity), factory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Override
    public boolean submitDbTask(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (shutdown.get()) {
            return false;
        }
        try {
            dbExecutor.execute(task);
            return true;
        } catch (RejectedExecutionException rejected) {
            return false;
        }
    }

    @Override
    public void runOnMain(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (plugin == null || plugin.getServer() == null) {
            task.run();
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            // Plugin already disabled / scheduler unavailable: drop the stale
            // delivery rather than sending from the DB thread.
            if (plugin.isEnabled()) {
                throw ex;
            }
        }
    }

    @Override
    public void shutdown() {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }
        dbExecutor.shutdown();
        try {
            if (!dbExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                dbExecutor.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            dbExecutor.shutdownNow();
        }
    }

    @Override
    public boolean isShutdown() {
        return shutdown.get();
    }

    /** Queued + running DB tasks (tests/diagnostics). */
    int queueSize() {
        return dbExecutor.getQueue().size();
    }
}
