package dev.fugu.qol;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;

/**
 * Chunk ticket accounting for Q-22 (§4.3 (3)): 4 chunks/tick resume queue, reference-counted plugin
 * tickets ({@code 0<->1} transitions only), and separated {@code activating_pending_async} /
 * {@code activating_ticketed} / active counts under the hard cap of {@value #MAX_TICKETS}.
 *
 * <p>Bukkit ticket issuance itself stays in the plugin (main thread); this guard is the pure
 * bookkeeping layer that decides <em>when</em> a ticket transition is legal. The invariant
 * {@code actual == distinctChunks(ACTIVE ∪ ACTIVATING_TICKETED) == active + activatingTicketed <= 24}
 * holds after every public call.
 */
public final class ChunkActivationGuard {

    public static final int MAX_TICKETS = 24;
    public static final int RESUME_PER_TICK = 4;

    public record ChunkKey(UUID worldUuid, int chunkX, int chunkZ) {}

    public record ActivationRequest(String loaderId, ChunkKey chunk, long createdMs, long runtimeGen) {}

    public enum Phase {
        PENDING_ASYNC,
        TICKETED_ACTIVATING,
        ACTIVE
    }

    private record LoaderState(ChunkKey chunk, Phase phase, long runtimeGen) {}

    private final Map<String, LoaderState> loaders = new HashMap<>();
    private final Map<ChunkKey, Integer> refCounts = new HashMap<>();
    private final Set<String> queuedLoaderIds = new HashSet<>();
    private final PriorityQueue<ActivationRequest> resumeQueue =
            new PriorityQueue<>(
                    Comparator.comparingLong(ActivationRequest::createdMs).thenComparing(ActivationRequest::loaderId));
    private int peakActiveLoaderTickets;
    private int peakActualPluginTickets;

    // ---- Set reference counting ----

    /** Increments the chunk reference count. Returns {@code true} only on the {@code 0 -> 1} transition. */
    public synchronized boolean acquireRef(ChunkKey chunk) {
        int prev = refCounts.getOrDefault(chunk, 0);
        refCounts.put(chunk, prev + 1);
        return prev == 0;
    }

    /** Decrements the chunk reference count. Returns {@code true} only on the {@code 1 -> 0} transition. */
    public synchronized boolean releaseRef(ChunkKey chunk) {
        int prev = refCounts.getOrDefault(chunk, 0);
        if (prev <= 1) {
            refCounts.remove(chunk);
            return prev == 1;
        }
        refCounts.put(chunk, prev - 1);
        return false;
    }

    public synchronized int refCount(ChunkKey chunk) {
        return refCounts.getOrDefault(chunk, 0);
    }

    // ---- resume queue (4/tick) ----

    public synchronized boolean enqueueResume(ActivationRequest request) {
        if (request == null || request.loaderId() == null || request.chunk() == null) {
            return false;
        }
        if (loaders.containsKey(request.loaderId())) {
            return false; // already tracked loaders never re-enter the resume queue
        }
        if (!queuedLoaderIds.add(request.loaderId())) {
            return false;
        }
        resumeQueue.add(request);
        return true;
    }

    private void removeFromResumeQueueLocked(String loaderId) {
        if (loaderId == null) {
            return;
        }
        queuedLoaderIds.remove(loaderId);
        resumeQueue.removeIf(request -> loaderId.equals(request.loaderId()));
    }

    /** Removes and returns at most {@value #RESUME_PER_TICK} due requests, oldest first. */
    public synchronized List<ActivationRequest> drainResumeQueue() {
        return drainResumeQueue(RESUME_PER_TICK);
    }

    public synchronized List<ActivationRequest> drainResumeQueue(int maxPerTick) {
        List<ActivationRequest> drained = new ArrayList<>();
        int limit = Math.min(RESUME_PER_TICK, Math.max(0, maxPerTick));
        while (drained.size() < limit && !resumeQueue.isEmpty()) {
            ActivationRequest request = resumeQueue.poll();
            queuedLoaderIds.remove(request.loaderId());
            drained.add(request);
        }
        return drained;
    }

    public synchronized int resumeQueueSize() {
        return resumeQueue.size();
    }

    public synchronized boolean isQueued(String loaderId) {
        return queuedLoaderIds.contains(loaderId);
    }

    // ---- loader phases ----

    /**
     * Begins the ticket-free async load for a loader. Returns {@code false} when the global cap
     * (active + ticketed + pending) is already reached or the loader is already tracked.
     */
    public synchronized boolean tryBeginPendingAsync(String loaderId, ChunkKey chunk, long runtimeGen) {
        if (loaderId == null || chunk == null || loaders.containsKey(loaderId)) {
            return false;
        }
        for (LoaderState tracked : loaders.values()) {
            if (chunk.equals(tracked.chunk())) {
                return false; // 1 chunk = 1 loader, in every phase
            }
        }
        if (activeLoaderTicketsLocked() + activatingTicketedCountLocked() + activatingPendingAsyncCountLocked() >= MAX_TICKETS) {
            return false;
        }
        loaders.put(loaderId, new LoaderState(chunk, Phase.PENDING_ASYNC, runtimeGen));
        return true;
    }

    /**
     * Marks the async load finished and the plugin ticket issued. Acquires the chunk reference;
     * returns {@code true} only when this call performed the {@code 0 -> 1} transition (the caller
     * issues/keeps the Bukkit ticket exactly then).
     */
    public synchronized boolean markTicketIssued(String loaderId) {
        LoaderState state = loaders.get(loaderId);
        if (state == null || state.phase() != Phase.PENDING_ASYNC) {
            return false;
        }
        boolean transition = acquireRef(state.chunk());
        loaders.put(loaderId, new LoaderState(state.chunk(), Phase.TICKETED_ACTIVATING, state.runtimeGen()));
        observePeaksLocked();
        return transition;
    }

    /** Promotes a ticketed loader to ACTIVE after the strict CAS/main-thread re-verification passed. */
    public synchronized boolean markActive(String loaderId) {
        LoaderState state = loaders.get(loaderId);
        if (state == null || state.phase() != Phase.TICKETED_ACTIVATING) {
            return false;
        }
        loaders.put(loaderId, new LoaderState(state.chunk(), Phase.ACTIVE, state.runtimeGen()));
        observePeaksLocked();
        return true;
    }

    /**
     * Retires a loader from any phase. Returns {@code true} when the chunk reference dropped
     * {@code 1 -> 0} (the caller removes the Bukkit ticket exactly then).
     */
    public synchronized boolean retire(String loaderId) {
        removeFromResumeQueueLocked(loaderId);
        LoaderState state = loaders.remove(loaderId);
        if (state == null) {
            return false;
        }
        if (state.phase() == Phase.PENDING_ASYNC) {
            return false;
        }
        return releaseRef(state.chunk());
    }

    public synchronized boolean cancelPending(String loaderId) {
        removeFromResumeQueueLocked(loaderId);
        LoaderState state = loaders.get(loaderId);
        if (state == null || state.phase() != Phase.PENDING_ASYNC) {
            return false;
        }
        loaders.remove(loaderId);
        return true;
    }

    public synchronized Phase phaseOf(String loaderId) {
        LoaderState state = loaders.get(loaderId);
        return state == null ? null : state.phase();
    }

    // ---- counts / invariant ----

    private int activeLoaderTicketsLocked() {
        int count = 0;
        for (LoaderState state : loaders.values()) {
            if (state.phase() == Phase.ACTIVE) {
                count++;
            }
        }
        return count;
    }

    private int activatingTicketedCountLocked() {
        int count = 0;
        for (LoaderState state : loaders.values()) {
            if (state.phase() == Phase.TICKETED_ACTIVATING) {
                count++;
            }
        }
        return count;
    }

    private int activatingPendingAsyncCountLocked() {
        int count = 0;
        for (LoaderState state : loaders.values()) {
            if (state.phase() == Phase.PENDING_ASYNC) {
                count++;
            }
        }
        return count;
    }

    private int distinctTicketedChunksLocked() {
        Set<ChunkKey> chunks = new HashSet<>();
        for (LoaderState state : loaders.values()) {
            if (state.phase() == Phase.ACTIVE || state.phase() == Phase.TICKETED_ACTIVATING) {
                chunks.add(state.chunk());
            }
        }
        return chunks.size();
    }

    private void observePeaksLocked() {
        peakActiveLoaderTickets = Math.max(peakActiveLoaderTickets, activeLoaderTicketsLocked());
        peakActualPluginTickets = Math.max(peakActualPluginTickets, actualPluginTicketsLocked());
    }

    private int actualPluginTicketsLocked() {
        return distinctTicketedChunksLocked();
    }

    public synchronized int activeLoaderTickets() {
        return activeLoaderTicketsLocked();
    }

    public synchronized int activatingTicketedCount() {
        return activatingTicketedCountLocked();
    }

    public synchronized int activatingPendingAsyncCount() {
        return activatingPendingAsyncCountLocked();
    }

    /** {@code distinctChunkCount(ACTIVE ∪ ACTIVATING_TICKETED)} — equals {@code active + activatingTicketed} under the 1-loader-per-chunk DB rule. */
    public synchronized int actualPluginTickets() {
        return actualPluginTicketsLocked();
    }

    public synchronized int peakActiveLoaderTickets() {
        return peakActiveLoaderTickets;
    }

    public synchronized int peakActualPluginTickets() {
        return peakActualPluginTickets;
    }

    public synchronized boolean invariantHolds() {
        int actual = actualPluginTicketsLocked();
        int active = activeLoaderTicketsLocked();
        int ticketed = activatingTicketedCountLocked();
        int pendingAsync = activatingPendingAsyncCountLocked();
        return actual <= MAX_TICKETS
                && actual == active + ticketed
                && actual == distinctTicketedChunksLocked()
                && active + ticketed <= MAX_TICKETS
                && active + ticketed + pendingAsync <= MAX_TICKETS;
    }

    public synchronized int trackedLoaderCount() {
        return loaders.size();
    }
}
