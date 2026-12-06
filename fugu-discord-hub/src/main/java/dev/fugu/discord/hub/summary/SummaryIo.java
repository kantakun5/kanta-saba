package dev.fugu.discord.hub.summary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.logging.Logger;

/** Shared file IO and single-thread async writer helpers for summary logs and state. */
public final class SummaryIo {
    private static final ConcurrentHashMap<Path, Object> PATH_LOCKS = new ConcurrentHashMap<>();
    private static final long[] MOVE_RETRY_DELAYS_MS = {15L, 30L, 50L, 80L, 120L, 150L, 200L, 250L};

    @FunctionalInterface
    interface MoveOp {
        void move(Path source, Path target, boolean atomic) throws IOException;
    }

    private SummaryIo() {}

    static ExecutorService newExecutor(String threadName) {
        return Executors.newSingleThreadExecutor(
                runnable -> {
                    Thread thread = new Thread(runnable, threadName);
                    thread.setDaemon(true);
                    return thread;
                });
    }

    static void submit(ExecutorService executor, Runnable task) {
        if (executor == null) {
            task.run();
            return;
        }
        try {
            executor.execute(task);
        } catch (RejectedExecutionException ex) {
            task.run();
        }
    }

    static void flushSync(ExecutorService executor, Logger logger, String label) {
        if (executor == null || executor.isShutdown()) {
            return;
        }
        try {
            executor.submit(() -> {}).get();
        } catch (RejectedExecutionException ignored) {
            // Already shutting down; close awaits termination.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            warn(logger, label + " flush interrupted");
        } catch (ExecutionException ex) {
            warn(logger, label + " flush failed: " + ex.getCause());
        }
    }

    static void close(ExecutorService executor, Logger logger, String label) {
        if (executor == null) {
            return;
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5L, TimeUnit.SECONDS)) {
                warn(logger, label + " shutdown timed out");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            warn(logger, label + " shutdown interrupted");
        }
    }

    static void appendLine(Path file, String row, Logger logger, String label) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(
                    file,
                    row,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            warn(logger, label + " append failed: " + ex.getMessage());
        }
    }

    public static void writeAtomically(Path file, String content, Logger logger, String label) {
        writeAtomically(
                file, content, logger, label, SummaryIo::defaultMove, SummaryIo::sleepQuietly);
    }

    static void writeAtomically(
            Path file,
            String content,
            Logger logger,
            String label,
            MoveOp moveOp,
            LongConsumer sleeper) {
        Path normalized = file.toAbsolutePath().normalize();
        Object pathLock = PATH_LOCKS.computeIfAbsent(normalized, ignored -> new Object());
        synchronized (pathLock) {
            Path tmp = null;
            try {
                Path parent = normalized.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Path dir = parent != null ? parent : Path.of(".");
                tmp = Files.createTempFile(dir, file.getFileName().toString() + ".", ".tmp");
                Files.writeString(tmp, content, StandardCharsets.UTF_8);
                moveWithRetryAndFallback(tmp, file, content, moveOp, sleeper);
            } catch (IOException ex) {
                warn(logger, label + " save failed: " + ex.getMessage());
            } finally {
                if (tmp != null) {
                    try {
                        Files.deleteIfExists(tmp);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    private static void moveWithRetryAndFallback(
            Path tmp, Path target, String content, MoveOp moveOp, LongConsumer sleeper)
            throws IOException {
        boolean useAtomic = true;
        for (int attempt = 0; ; attempt++) {
            try {
                moveOp.move(tmp, target, useAtomic);
                return;
            } catch (AtomicMoveNotSupportedException ex) {
                useAtomic = false;
                if (attempt >= MOVE_RETRY_DELAYS_MS.length) {
                    break;
                }
                if (attempt > 0) {
                    sleeper.accept(MOVE_RETRY_DELAYS_MS[attempt]);
                }
            } catch (FileSystemException ex) {
                if (attempt >= MOVE_RETRY_DELAYS_MS.length) {
                    break;
                }
                sleeper.accept(MOVE_RETRY_DELAYS_MS[attempt]);
            }
        }
        try {
            moveOp.move(tmp, target, false);
            return;
        } catch (FileSystemException ignored) {
            // Fall through to direct overwrite so transient Windows shared readers do not drop saves.
        }
        Files.writeString(
                target,
                content,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
    }

    private static void defaultMove(Path source, Path target, boolean atomic) throws IOException {
        if (atomic) {
            Files.move(
                    source,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } else {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void sleepQuietly(long millis) {
        if (millis <= 0L) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    static void warn(Logger logger, String message) {
        if (logger != null) {
            logger.warning(message);
        }
    }
}
