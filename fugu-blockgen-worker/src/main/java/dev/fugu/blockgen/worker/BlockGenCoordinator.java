package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockTextureAst;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * Bounded execution coordinator: inference (2) / raster (8) / queue (32) /
 * one-in-flight-per-player, idempotency tracking with LRU+TTL cache, and
 * exactly-once slot release (each slot guarded by an {@link AtomicBoolean}).
 * Late results arriving after timeout/cancel are discarded and never cached as success.
 */
public final class BlockGenCoordinator implements AutoCloseable {
    private final int maxInference;
    private final int maxRaster;
    private final int maxQueueDepth;
    private final int maxInFlightPerPlayer;
    private final long inferenceTimeoutMs;
    private final long totalDeadlineMs;
    private final int idempotencyMaxEntries;
    private final long idempotencyTtlMs;
    private final LongSupplier clockMillis;

    private final Object stateLock = new Object();
    private final Map<String, TaskState> activeByRequestId = new HashMap<>();
    private final Map<String, Integer> playerCounts = new HashMap<>();
    private final LinkedHashMap<String, CachedResult> cache;
    private int queuedCount;
    private int runningInference;
    private int runningRaster;
    private boolean shutdown;

    private final ThreadPoolExecutor inferenceExecutor;
    private final ThreadPoolExecutor rasterExecutor;

    public BlockGenCoordinator() {
        this(CustomBlockContract.WORKER_MAX_CONCURRENT_INFERENCE,
                CustomBlockContract.WORKER_MAX_CONCURRENT_RASTER,
                CustomBlockContract.WORKER_MAX_QUEUE_DEPTH,
                CustomBlockContract.WORKER_MAX_IN_FLIGHT_PER_PLAYER,
                CustomBlockContract.WORKER_INFERENCE_TIMEOUT_MS,
                CustomBlockContract.WORKER_TOTAL_DEADLINE_MS,
                CustomBlockContract.WORKER_IDEMPOTENCY_CACHE_MAX_ENTRIES,
                CustomBlockContract.WORKER_IDEMPOTENCY_TTL_SECONDS * 1000L,
                System::currentTimeMillis);
    }

    public BlockGenCoordinator(
            int maxInference, int maxRaster, int maxQueueDepth, int maxInFlightPerPlayer,
            long inferenceTimeoutMs, long totalDeadlineMs,
            int idempotencyMaxEntries, long idempotencyTtlMs, LongSupplier clockMillis) {
        if (maxInference < 1 || maxRaster < 1 || maxQueueDepth < 0 || maxInFlightPerPlayer < 1
                || inferenceTimeoutMs <= 0 || totalDeadlineMs <= 0
                || idempotencyMaxEntries < 1 || idempotencyTtlMs <= 0) {
            throw new IllegalArgumentException("coordinator limits invalid");
        }
        this.maxInference = maxInference;
        this.maxRaster = maxRaster;
        this.maxQueueDepth = maxQueueDepth;
        this.maxInFlightPerPlayer = maxInFlightPerPlayer;
        this.inferenceTimeoutMs = inferenceTimeoutMs;
        this.totalDeadlineMs = totalDeadlineMs;
        this.idempotencyMaxEntries = idempotencyMaxEntries;
        this.idempotencyTtlMs = idempotencyTtlMs;
        this.clockMillis = Objects.requireNonNull(clockMillis, "clock");
        this.cache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedResult> eldest) {
                return size() > BlockGenCoordinator.this.idempotencyMaxEntries;
            }
        };
        this.inferenceExecutor = new ThreadPoolExecutor(
                maxInference, maxInference, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, maxInference + maxQueueDepth)),
                daemonFactory("blockgen-inference"), new ThreadPoolExecutor.AbortPolicy());
        this.rasterExecutor = new ThreadPoolExecutor(
                maxRaster, maxRaster, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(32, maxQueueDepth)),
                daemonFactory("blockgen-raster"), new ThreadPoolExecutor.AbortPolicy());
    }

    private static ThreadFactory daemonFactory(String prefix) {
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    // ----- slot guards -----

    private static final class SlotGuard {
        final AtomicBoolean released = new AtomicBoolean(false);
        private final Runnable releaseAction;
        SlotGuard(Runnable releaseAction) { this.releaseAction = releaseAction; }
        void release() {
            if (released.compareAndSet(false, true)) releaseAction.run();
        }
    }

    private static final class CachedResult {
        final String playerKey;
        final BlockGenDtos.BlockGenResult result;
        final long expiresAtMs;
        CachedResult(String playerKey, BlockGenDtos.BlockGenResult result, long expiresAtMs) {
            this.playerKey = playerKey; this.result = result; this.expiresAtMs = expiresAtMs;
        }
    }

    private record RasterOutcome(byte[] png, BlockTextureAst ast, BlockResolution resolution) {}

    private final class TaskState {
        final String requestId;
        final String playerKey;
        final long deadlineEpochMs;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        final AtomicBoolean terminal = new AtomicBoolean(false);
        final CompletableFuture<BlockGenDtos.BlockGenResult> completion = new CompletableFuture<>();
        volatile Future<?> inferenceFuture;
        volatile Future<?> rasterFuture;
        volatile BlockGenDtos.BlockGenResult terminalResult;
        boolean inferenceStarted;
        boolean rasterStarted;

        final SlotGuard queueGuard;
        final SlotGuard inferenceGuard;
        final SlotGuard rasterGuard;
        final SlotGuard playerGuard;

        TaskState(String requestId, String playerKey, long deadlineEpochMs) {
            this.requestId = requestId;
            this.playerKey = playerKey;
            this.deadlineEpochMs = deadlineEpochMs;
            this.queueGuard = new SlotGuard(() -> {
                synchronized (stateLock) { if (queuedCount > 0) queuedCount--; }
            });
            this.inferenceGuard = new SlotGuard(() -> {
                synchronized (stateLock) { if (inferenceStarted && runningInference > 0) runningInference--; }
            });
            this.rasterGuard = new SlotGuard(() -> {
                synchronized (stateLock) { if (rasterStarted && runningRaster > 0) runningRaster--; }
            });
            this.playerGuard = new SlotGuard(() -> {
                synchronized (stateLock) {
                    Integer c = playerCounts.get(this.playerKey);
                    if (c == null) return;
                    if (c <= 1) playerCounts.remove(this.playerKey); else playerCounts.put(this.playerKey, c - 1);
                }
            });
        }

        void releaseQueue() { queueGuard.release(); }
        void releaseInference() { inferenceGuard.release(); }
        void releaseRaster() { rasterGuard.release(); }
        void releasePlayer() { playerGuard.release(); }
        // NOTE: inference/raster counters are deliberately NOT released here.
        // They are released exactly once by the worker lambda that incremented
        // them, in its finally block; releasing them from terminalize() could
        // race a late worker start (increment after terminalize) and leak.
        void releaseAll() { releaseQueue(); releasePlayer(); }
    }

    // ----- public operations -----

    public BlockGenDtos.BlockGenResult generate(BlockGenDtos.GenerateRequest request, BlockAstGenerator generator) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(generator, "generator");
        return executeTask(
                request.requestId(), request.playerKey(), request.deadlineEpochMs(),
                () -> generator.generate(request),
                ast -> {
                    if (ast.resolution() != request.resolution()) {
                        throw new WorkerException(CustomBlockErrorCode.TEXTURE_AST_INVALID);
                    }
                    return new RasterOutcome(
                            BlockTextureRasterizer.rasterizeToPng(ast), ast, request.resolution());
                });
    }

    public BlockGenDtos.BlockGenResult editRegion(BlockGenDtos.EditRegionRequest request, BlockAstGenerator generator) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(generator, "generator");
        // Pre-validate the base PNG BEFORE any AI inference slot is consumed:
        // a bad base must fail closed without ever calling the generator.
        byte[] base;
        try {
            request.rect().validateFor(request.resolution());
            try {
                base = Base64.getDecoder().decode(request.basePngBase64());
            } catch (IllegalArgumentException e) {
                throw new WorkerException(CustomBlockErrorCode.PNG_CORRUPT, e);
            }
            if (base.length > CustomBlockContract.MAX_PNG_BYTES) {
                throw new WorkerException(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED);
            }
            if (!Sha256.hex(base).equals(request.baseSha256())) {
                throw new WorkerException(CustomBlockErrorCode.PNG_HASH_MISMATCH);
            }
            int[] dims = DeterministicPngCodec.peekDimensions(base);
            int edge = request.resolution().edge();
            if (dims[0] != 6 * edge || dims[1] != edge) {
                throw new WorkerException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
            }
            // Full decode pre-validation: a base with a valid IHDR but corrupt
            // zlib stream / missing IEND also fails here, before any AI slot use.
            DeterministicPngCodec.decode(base);
        } catch (WorkerException e) {
            return failedResult(request.requestId(), e.code());
        } catch (IllegalArgumentException e) {
            return failedResult(request.requestId(), CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        final byte[] validatedBase = base;
        return executeTask(
                request.requestId(), request.playerKey(), request.deadlineEpochMs(),
                () -> generator.generateForEdit(request),
                ast -> {
                    if (ast.resolution() != request.resolution()) {
                        throw new WorkerException(CustomBlockErrorCode.TEXTURE_AST_INVALID);
                    }
                    byte[] png = BlockTextureRasterizer.editRegion(
                            validatedBase, request.baseSha256(), request.resolution(), request.rect(), ast);
                    return new RasterOutcome(png, ast, request.resolution());
                });
    }

    public BlockGenDtos.ScriptValidationResult validateScript(BlockGenDtos.ValidateScriptRequest request) {
        Objects.requireNonNull(request, "request");
        return BlockScriptValidator.validate(request.script(), request.requestId());
    }

    /** Cancels an active request. Returns true only when this call claimed the cancellation and the settled winner is CANCELLED. */
    public boolean cancel(String requestId) {
        if (requestId == null) return false;
        TaskState task;
        synchronized (stateLock) {
            task = activeByRequestId.get(requestId);
        }
        if (task == null) return false;
        boolean claimed = task.cancelled.compareAndSet(false, true);
        BlockGenDtos.BlockGenResult cancelled = cancelledResult(requestId);
        // Dekker-style pairing with the leader's future assignment: cancel
        // before settling, then again after, so a future assigned in between
        // is still cancelled and removed from the executor queue.
        cancelAndRemoveInference(task.inferenceFuture);
        cancelAndRemoveRaster(task.rasterFuture);
        BlockGenDtos.BlockGenResult settled = terminalize(task, cancelled);
        cancelAndRemoveInference(task.inferenceFuture);
        cancelAndRemoveRaster(task.rasterFuture);
        return claimed && settled.status() == BlockGenDtos.BlockGenStatus.CANCELLED;
    }

    public boolean cancel(BlockGenDtos.CancelRequest request) {
        return request != null && cancel(request.requestId());
    }

    public boolean isReady() {
        synchronized (stateLock) {
            return !shutdown && queuedCount < maxQueueDepth;
        }
    }

    public boolean isShutdown() {
        synchronized (stateLock) { return shutdown; }
    }

    public int queuedDepth() {
        synchronized (stateLock) { return queuedCount; }
    }

    public int activeCount() {
        synchronized (stateLock) { return activeByRequestId.size(); }
    }

    public int runningInference() {
        synchronized (stateLock) { return runningInference; }
    }

    public int runningRaster() {
        synchronized (stateLock) { return runningRaster; }
    }

    public int cacheSize() {
        synchronized (stateLock) {
            pruneCacheLocked(clockMillis.getAsLong());
            return cache.size();
        }
    }

    public boolean isPlayerInFlight(String playerKey) {
        synchronized (stateLock) { return playerCounts.getOrDefault(playerKey, 0) > 0; }
    }

    /** Package-private raster-pool submission used by the raster phase (and its tests). */
    <T> Future<T> submitRasterBounded(Callable<T> task) {
        return rasterExecutor.submit(() -> {
            synchronized (stateLock) { runningRaster++; }
            try {
                return task.call();
            } finally {
                synchronized (stateLock) { if (runningRaster > 0) runningRaster--; }
            }
        });
    }

    @Override
    public void close() {
        List<TaskState> tasks;
        synchronized (stateLock) {
            if (shutdown) return;
            shutdown = true;
            tasks = new ArrayList<>(activeByRequestId.values());
        }
        for (TaskState t : tasks) {
            t.cancelled.set(true);
            terminalize(t, cancelledResult(t.requestId));
            cancelAndRemoveInference(t.inferenceFuture);
            cancelAndRemoveRaster(t.rasterFuture);
        }
        inferenceExecutor.shutdownNow();
        rasterExecutor.shutdownNow();
        try {
            inferenceExecutor.awaitTermination(3, TimeUnit.SECONDS);
            rasterExecutor.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ----- core execution -----

    private interface RasterCall {
        RasterOutcome apply(BlockTextureAst ast) throws Exception;
    }

    private BlockGenDtos.BlockGenResult executeTask(
            String requestId, String playerKey, long clientDeadlineEpochMs,
            Callable<BlockTextureAst> inferenceCall, RasterCall rasterCall) {
        long now = clockMillis.getAsLong();
        long effectiveDeadline = Math.min(now + totalDeadlineMs, clientDeadlineEpochMs);

        TaskState task;
        TaskState follower = null;
        synchronized (stateLock) {
            if (shutdown) {
                return failedResult(requestId, CustomBlockErrorCode.WORKER_UNAVAILABLE);
            }
            pruneCacheLocked(now);
            CachedResult cached = cache.get(requestId);
            if (cached != null) {
                if (!cached.playerKey.equals(playerKey)) {
                    return failedResult(requestId, CustomBlockErrorCode.IDEMPOTENCY_CONFLICT);
                }
                return cached.result;
            }
            TaskState existing = activeByRequestId.get(requestId);
            if (existing != null) {
                if (!existing.playerKey.equals(playerKey)) {
                    return failedResult(requestId, CustomBlockErrorCode.IDEMPOTENCY_CONFLICT);
                }
                follower = existing;
            }
            if (follower == null) {
                if (playerCounts.getOrDefault(playerKey, 0) >= maxInFlightPerPlayer) {
                    return failedResult(requestId, CustomBlockErrorCode.PLAYER_IN_FLIGHT);
                }
                if (runningInference + queuedCount >= maxInference + maxQueueDepth) {
                    return failedResult(requestId, CustomBlockErrorCode.WORKER_BUSY);
                }
                if (effectiveDeadline <= now) {
                    return timeoutResult(requestId);
                }
                task = new TaskState(requestId, playerKey, effectiveDeadline);
                activeByRequestId.put(requestId, task);
                playerCounts.merge(playerKey, 1, Integer::sum);
                queuedCount++;
            } else {
                task = null;
            }
        }
        if (follower != null) {
            return awaitFollower(follower, effectiveDeadline);
        }

        // Leader path: inference on the bounded inference pool.
        Future<BlockTextureAst> infFuture;
        try {
            infFuture = inferenceExecutor.submit(() -> {
                synchronized (stateLock) {
                    task.releaseQueue();
                    if (task.cancelled.get() || task.timedOut.get() || task.terminal.get()) {
                        throw new CancellationException("abandoned");
                    }
                    if (!task.inferenceStarted) {
                        task.inferenceStarted = true;
                        runningInference++;
                    }
                }
                try {
                    return inferenceCall.call();
                } finally {
                    task.releaseInference();
                }
            });
        } catch (RejectedExecutionException e) {
            // Transient overload: settle (releasing queue/player/active) without
            // polluting the idempotency cache, so a retry can succeed later.
            BlockGenDtos.BlockGenResult r = failedResult(requestId, CustomBlockErrorCode.WORKER_BUSY);
            return terminalize(task, r, false);
        }
        task.inferenceFuture = infFuture;
        if (task.cancelled.get() || task.timedOut.get()) {
            cancelAndRemoveInference(infFuture);
        }

        BlockTextureAst ast;
        long inferenceBudget = Math.min(inferenceTimeoutMs, task.deadlineEpochMs - clockMillis.getAsLong());
        if (inferenceBudget <= 0) {
            task.timedOut.set(true);
            cancelAndRemoveInference(infFuture);
            return terminalize(task, timeoutResult(requestId));
        }
        try {
            ast = infFuture.get(inferenceBudget, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.timedOut.set(true);
            cancelAndRemoveInference(infFuture);
            return terminalize(task, timeoutResult(requestId));
        } catch (CancellationException e) {
            if (task.cancelled.get()) {
                return terminalize(task, cancelledResult(requestId));
            }
            task.timedOut.set(true);
            return terminalize(task, timeoutResult(requestId));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            task.cancelled.set(true);
            cancelAndRemoveInference(infFuture);
            return terminalize(task, cancelledResult(requestId));
        } catch (ExecutionException e) {
            if (task.cancelled.get()) {
                return terminalize(task, cancelledResult(requestId));
            }
            if (task.timedOut.get()) {
                return terminalize(task, timeoutResult(requestId));
            }
            return terminalize(task, mapFailure(requestId, e.getCause()));
        }
        // Late arrival after cancel/timeout/deadline: discard, never rasterize or cache success.
        if (task.cancelled.get()) {
            return terminalize(task, cancelledResult(requestId));
        }
        if (task.timedOut.get() || clockMillis.getAsLong() >= task.deadlineEpochMs) {
            task.timedOut.set(true);
            return terminalize(task, timeoutResult(requestId));
        }
        if (ast == null) {
            return terminalize(task,
                    failedResult(requestId, CustomBlockErrorCode.TEXTURE_AST_INVALID));
        }

        // Raster phase on the bounded raster pool.
        Future<RasterOutcome> rasFuture;
        final BlockTextureAst astFinal = ast;
        try {
            rasFuture = rasterExecutor.submit(() -> {
                synchronized (stateLock) {
                    task.releaseQueue();
                    if (task.cancelled.get() || task.timedOut.get() || task.terminal.get()) {
                        throw new CancellationException("abandoned");
                    }
                    if (!task.rasterStarted) {
                        task.rasterStarted = true;
                        runningRaster++;
                    }
                }
                try {
                    return rasterCall.apply(astFinal);
                } finally {
                    task.releaseRaster();
                }
            });
        } catch (RejectedExecutionException e) {
            // Transient overload: settle without caching (see inference path).
            BlockGenDtos.BlockGenResult r = failedResult(requestId, CustomBlockErrorCode.WORKER_UNAVAILABLE);
            return terminalize(task, r, false);
        }
        task.rasterFuture = rasFuture;
        if (task.cancelled.get() || task.timedOut.get()) {
            cancelAndRemoveRaster(rasFuture);
        }
        long rasterBudget = task.deadlineEpochMs - clockMillis.getAsLong();
        if (rasterBudget <= 0) {
            task.timedOut.set(true);
            cancelAndRemoveRaster(rasFuture);
            return terminalize(task, timeoutResult(requestId));
        }
        RasterOutcome outcome;
        try {
            outcome = rasFuture.get(rasterBudget, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.timedOut.set(true);
            cancelAndRemoveRaster(rasFuture);
            return terminalize(task, timeoutResult(requestId));
        } catch (CancellationException e) {
            if (task.cancelled.get()) {
                return terminalize(task, cancelledResult(requestId));
            }
            task.timedOut.set(true);
            return terminalize(task, timeoutResult(requestId));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            task.cancelled.set(true);
            cancelAndRemoveRaster(rasFuture);
            return terminalize(task, cancelledResult(requestId));
        } catch (ExecutionException e) {
            if (task.cancelled.get()) {
                return terminalize(task, cancelledResult(requestId));
            }
            if (task.timedOut.get()) {
                return terminalize(task, timeoutResult(requestId));
            }
            return terminalize(task, mapFailure(requestId, e.getCause()));
        }
        if (task.cancelled.get()) {
            return terminalize(task, cancelledResult(requestId));
        }
        if (task.timedOut.get() || clockMillis.getAsLong() >= task.deadlineEpochMs) {
            return terminalize(task, timeoutResult(requestId));
        }
        String sha = Sha256.hex(outcome.png());
        String pngB64 = Base64.getEncoder().encodeToString(outcome.png());
        BlockGenDtos.BlockGenResult success = BlockGenDtos.BlockGenResult.succeeded(
                requestId, sha, outcome.resolution(), outcome.ast(), pngB64);
        return terminalize(task, success);
    }

    private BlockGenDtos.BlockGenResult awaitFollower(TaskState existing, long effectiveDeadline) {
        long budget = effectiveDeadline - clockMillis.getAsLong();
        if (budget <= 0) return timeoutResult(existing.requestId);
        try {
            return existing.completion.get(budget, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return timeoutResult(existing.requestId);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return cancelledResult(existing.requestId);
        } catch (ExecutionException | CancellationException e) {
            return existing.terminalResult != null ? existing.terminalResult : cancelledResult(existing.requestId);
        }
    }

    /**
     * Settles the task exactly once and returns the confirmed winner result.
     * Every leader/cancel/close path must return this value so a CAS loser can
     * never surface its local candidate while the cache holds the winner
     * (split-brain between cancellation and completion).
     */
    private BlockGenDtos.BlockGenResult terminalize(TaskState task, BlockGenDtos.BlockGenResult candidate) {
        return terminalize(task, candidate, true);
    }

    private BlockGenDtos.BlockGenResult terminalize(
            TaskState task, BlockGenDtos.BlockGenResult candidate, boolean cacheResult) {
        boolean winner = false;
        BlockGenDtos.BlockGenResult result;
        synchronized (stateLock) {
            if (task.terminal.compareAndSet(false, true)) {
                winner = true;
                task.terminalResult = candidate;
                result = candidate;
                activeByRequestId.remove(task.requestId, task);
                if (cacheResult) {
                    long now = clockMillis.getAsLong();
                    pruneCacheLocked(now);
                    cache.put(task.requestId,
                            new CachedResult(task.playerKey, result, now + idempotencyTtlMs));
                }
                // Single linearization point: terminal flag, active removal,
                // cache insertion, and queue/player slot release all happen
                // inside this one critical section. Only completion signalling
                // stays outside the lock.
                task.releaseAll();
            } else {
                result = task.terminalResult;
            }
        }
        if (winner) {
            task.completion.complete(result);
        }
        return result;
    }

    private void cancelAndRemoveInference(Future<?> future) {
        if (future == null) return;
        future.cancel(true);
        if (future instanceof Runnable r) {
            inferenceExecutor.remove(r);
        }
    }

    private void cancelAndRemoveRaster(Future<?> future) {
        if (future == null) return;
        future.cancel(true);
        if (future instanceof Runnable r) {
            rasterExecutor.remove(r);
        }
    }

    private void pruneCacheLocked(long now) {
        cache.entrySet().removeIf(e -> e.getValue().expiresAtMs <= now);
    }

    private BlockGenDtos.BlockGenResult mapFailure(String requestId, Throwable cause) {
        if (cause instanceof WorkerException we) {
            return failedResult(requestId, we.code());
        }
        if (cause instanceof IllegalArgumentException) {
            return failedResult(requestId, CustomBlockErrorCode.TEXTURE_AST_INVALID);
        }
        if (cause instanceof InterruptedException) {
            return timeoutResult(requestId);
        }
        return failedResult(requestId, CustomBlockErrorCode.INTERNAL_ERROR);
    }

    static BlockGenDtos.BlockGenResult failedResult(String requestId, CustomBlockErrorCode code) {
        return BlockGenDtos.BlockGenResult.failed(requestId, code, WorkerException.messageFor(code));
    }

    static BlockGenDtos.BlockGenResult timeoutResult(String requestId) {
        return new BlockGenDtos.BlockGenResult(requestId, BlockGenDtos.BlockGenStatus.TIMEOUT,
                null, null, null, null, CustomBlockErrorCode.TIMEOUT, "timeout");
    }

    static BlockGenDtos.BlockGenResult cancelledResult(String requestId) {
        return new BlockGenDtos.BlockGenResult(requestId, BlockGenDtos.BlockGenStatus.CANCELLED,
                null, null, null, null, null, "cancelled");
    }
}
