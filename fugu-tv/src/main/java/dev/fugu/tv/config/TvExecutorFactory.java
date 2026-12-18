package dev.fugu.tv.config;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Execution slots (all named, daemon=true):
 * tv-db-writer (1 thread, queue 256), tv-core-io (2 threads, queue 64),
 * tv-evidence-io (1 thread, queue 8, 2000ms total deadline enforced by callers),
 * tv-shutdown-drain (on-demand single daemon), tv-dns-io (test-injection only).
 */
public final class TvExecutorFactory {

    public static final int DB_WRITER_QUEUE = 256;
    public static final int CORE_IO_THREADS = 2;
    public static final int CORE_IO_QUEUE = 64;
    public static final long CORE_IO_TIMEOUT_MS = 5_000L;
    public static final int EVIDENCE_IO_THREADS = 1;
    public static final int EVIDENCE_IO_QUEUE = 8;
    public static final long EVIDENCE_IO_DEADLINE_MS = 2_000L;
    /** Startup .dat verification is submitted in bounded chunks of at most this many rows. */
    public static final int DAT_VERIFY_CHUNK = 4;

    private TvExecutorFactory() {}

    public static ThreadFactory namedDaemon(String prefix) {
        AtomicInteger seq = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }

    public static ThreadPoolExecutor createDbWriter() {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(DB_WRITER_QUEUE), namedDaemon("tv-db-writer"),
                new ThreadPoolExecutor.AbortPolicy());
    }

    public static ThreadPoolExecutor createCoreIo() {
        return new ThreadPoolExecutor(CORE_IO_THREADS, CORE_IO_THREADS, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(CORE_IO_QUEUE), namedDaemon("tv-core-io"),
                new ThreadPoolExecutor.AbortPolicy());
    }

    public static ThreadPoolExecutor createEvidenceIo() {
        return new ThreadPoolExecutor(EVIDENCE_IO_THREADS, EVIDENCE_IO_THREADS, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(EVIDENCE_IO_QUEUE), namedDaemon("tv-evidence-io"),
                new ThreadPoolExecutor.AbortPolicy());
    }

    /** Test-only slot for injected DnsResolver; never wired in Wave 2A production paths. */
    public static ThreadPoolExecutor createDnsIo() {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(8), namedDaemon("tv-dns-io"),
                new ThreadPoolExecutor.AbortPolicy());
    }

    /** Bounded shutdown confirmation: true only when the pool terminated within {@code timeoutMs}. */
    public static boolean shutdownBounded(ThreadPoolExecutor executor, long timeoutMs) {
        if (executor == null) {
            return true;
        }
        executor.shutdown();
        try {
            return executor.awaitTermination(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public static Thread newShutdownDrainThread(Runnable task) {
        Thread t = new Thread(task, "tv-shutdown-drain");
        t.setDaemon(true);
        return t;
    }
}
