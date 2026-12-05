package dev.fugu.hub;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * In-memory cache + serialized atomic async persistence for {@link PriceBasketHistory}.
 * Prevents /bukka command spam from blocking the main thread on disk I/O.
 */
public final class PriceBasketHistoryStore {
    private final Path path;
    private final Logger logger;
    private final ExecutorService writer;
    private final Object writeLock = new Object();
    private final AtomicBoolean unreadableWarned = new AtomicBoolean();
    private int scale;
    private boolean loaded;
    private boolean closed;
    private PriceBasketHistory cached = PriceBasketHistory.empty();
    private boolean writable = true;
    private long generation;
    private long writtenGeneration;
    private CompletableFuture<Void> lastWrite = CompletableFuture.completedFuture(null);

    public PriceBasketHistoryStore(Path path, int initialScale, Logger logger) {
        this.path = Objects.requireNonNull(path, "path");
        this.scale = initialScale;
        this.logger = logger == null ? Logger.getLogger(PriceBasketHistoryStore.class.getName()) : logger;
        this.writer =
                Executors.newSingleThreadExecutor(
                        runnable -> {
                            Thread thread = new Thread(runnable, "fugu-bukka-history");
                            thread.setDaemon(true);
                            return thread;
                        });
    }

    public static PriceBasketHistoryStore open(JavaPlugin plugin, int initialScale) {
        Path path = plugin.getDataFolder().toPath().resolve(PriceBasketHistory.FILE_NAME);
        PriceBasketHistoryStore store =
                new PriceBasketHistoryStore(path, initialScale, plugin.getLogger());
        store.preload(initialScale);
        return store;
    }

    public synchronized PriceBasketHistory.LoadedFile preload(int expectedScale) {
        if (!loaded || this.scale != expectedScale) {
            this.scale = expectedScale;
            PriceBasketHistory.LoadedFile loadedFile = PriceBasketHistory.load(path, expectedScale);
            this.cached = loadedFile.history();
            this.writable = loadedFile.writable();
            this.loaded = true;
            if (!this.writable
                    && Files.exists(path)
                    && unreadableWarned.compareAndSet(false, true)) {
                logger.warning("bukka history: leave " + PriceBasketHistory.FILE_NAME + " as-is");
            }
        }
        return new PriceBasketHistory.LoadedFile(cached, writable);
    }

    public synchronized PriceBasketHistory.LoadedFile current(int expectedScale) {
        if (!loaded || this.scale != expectedScale) {
            return preload(expectedScale);
        }
        return new PriceBasketHistory.LoadedFile(cached, writable);
    }

    public synchronized CompletableFuture<Void> saveAsync(PriceBasketHistory next, int expectedScale) {
        if (closed || next == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (!loaded || this.scale != expectedScale) {
            preload(expectedScale);
        }
        if (!writable || next.equals(cached)) {
            return CompletableFuture.completedFuture(null);
        }
        this.cached = next;
        long targetGen = ++generation;
        CompletableFuture<Void> future =
                CompletableFuture.runAsync(() -> writeIfLatest(targetGen, expectedScale), writer);
        this.lastWrite = future;
        return future;
    }

    private void writeIfLatest(long targetGen, int targetScale) {
        synchronized (writeLock) {
            PriceBasketHistory snapshot;
            long genToWrite;
            synchronized (this) {
                if (targetGen < generation || !writable) {
                    return;
                }
                snapshot = cached;
                genToWrite = generation;
            }
            try {
                PriceBasketHistory.write(path, snapshot, targetScale);
                synchronized (this) {
                    writtenGeneration = Math.max(writtenGeneration, genToWrite);
                }
            } catch (IOException ex) {
                logger.warning("bukka history: " + ex.getMessage());
            }
        }
    }

    public void flushAndClose() {
        CompletableFuture<Void> pending;
        synchronized (this) {
            closed = true;
            pending = lastWrite;
        }
        try {
            pending.get(3, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException ignored) {
            // fall through to synchronous flush check under writeLock
        } finally {
            writer.shutdown();
        }
        synchronized (writeLock) {
            PriceBasketHistory fallbackSnapshot = null;
            int fallbackScale;
            long genToWrite;
            synchronized (this) {
                if (!writable || generation <= writtenGeneration) {
                    return;
                }
                fallbackSnapshot = cached;
                fallbackScale = scale;
                genToWrite = generation;
            }
            if (fallbackSnapshot != null) {
                try {
                    PriceBasketHistory.write(path, fallbackSnapshot, fallbackScale);
                    synchronized (this) {
                        writtenGeneration = Math.max(writtenGeneration, genToWrite);
                    }
                } catch (IOException ex) {
                    logger.warning("bukka history flush: " + ex.getMessage());
                }
            }
        }
    }
}
