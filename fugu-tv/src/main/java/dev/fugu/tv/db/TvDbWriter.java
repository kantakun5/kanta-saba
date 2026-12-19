package dev.fugu.tv.db;

import dev.fugu.tv.config.TvExecutorFactory;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Single-thread FIFO writer queue (capacity 256) serializing all tv.db transactions. */
public final class TvDbWriter implements AutoCloseable {

    private final ThreadPoolExecutor executor;

    public TvDbWriter() {
        this.executor = TvExecutorFactory.createDbWriter();
    }

    public TvDbWriter(ThreadPoolExecutor executor) {
        this.executor = executor;
    }

    public Future<?> submit(Runnable task) {
        return executor.submit(task);
    }

    public <T> Future<T> submit(Callable<T> task) {
        return executor.submit(task);
    }

    public int pendingTasks() {
        return executor.getQueue().size();
    }

    public boolean isAccepting() {
        return !executor.isShutdown();
    }

    /** Bounded termination within the overall shutdown deadline; never waits unbounded. */
    public boolean shutdownBounded(long timeoutMs) {
        executor.shutdown();
        try {
            return executor.awaitTermination(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public ThreadPoolExecutor executor() {
        return executor;
    }

    @Override
    public void close() {
        shutdownBounded(1_000L);
    }
}
