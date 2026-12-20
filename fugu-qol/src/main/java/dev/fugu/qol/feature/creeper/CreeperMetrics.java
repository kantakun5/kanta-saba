package dev.fugu.qol.feature.creeper;

import java.util.concurrent.atomic.AtomicLong;

/** Q-12 /qol diag metrics counters (§4.1). */
public final class CreeperMetrics {

    public record Snapshot(
            long creeperNewChunkLoadCount,
            long creeperPopulateEventCount,
            long creeperNonMainThreadEventCount,
            long creeperSealedChunkCount) {}

    private final AtomicLong newChunkLoad = new AtomicLong();
    private final AtomicLong populate = new AtomicLong();
    private final AtomicLong nonMainThread = new AtomicLong();
    private final AtomicLong sealedChunk = new AtomicLong();

    public void incNewChunkLoad() {
        newChunkLoad.incrementAndGet();
    }

    public void incPopulate() {
        populate.incrementAndGet();
    }

    public void incNonMainThread() {
        nonMainThread.incrementAndGet();
    }

    public void incSealedChunk() {
        sealedChunk.incrementAndGet();
    }

    public Snapshot snapshot() {
        return new Snapshot(newChunkLoad.get(), populate.get(), nonMainThread.get(), sealedChunk.get());
    }
}
