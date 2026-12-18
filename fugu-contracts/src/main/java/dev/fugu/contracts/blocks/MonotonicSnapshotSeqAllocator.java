package dev.fugu.contracts.blocks;

/**
 * Strictly monotonic, never-reused snapshot sequence allocator for chunk-split recovery
 * attempts within one subscription (B-233b design 5.4, R3/N01).
 *
 * <p>Every recovery attempt — including re-sends of the same {@code contentVersion} —
 * must be bound to a fresh {@code snapshotSeq} from this allocator. Late parts or ACKs
 * from an older attempt therefore carry a seq that is {@code <= current()} and are
 * rejected by {@link ChunkSyncAckExpectation}. When the sequence space is exhausted
 * ({@code Long.MAX_VALUE} issued) allocation fails closed: the caller must stop the
 * subscription (or resubscribe under a new epoch), never wrap around or reuse a seq.
 *
 * <p>Seed with the highest seq already issued for the subscription (its
 * {@code lastSentSeq} at adoption time), or {@code -1} when nothing was issued yet.
 */
public final class MonotonicSnapshotSeqAllocator {
    private long lastIssuedSeq;

    public MonotonicSnapshotSeqAllocator(long lastIssuedSeq) {
        if (lastIssuedSeq < -1L) {
            throw new IllegalArgumentException("lastIssuedSeq must be >= -1: " + lastIssuedSeq);
        }
        this.lastIssuedSeq = lastIssuedSeq;
    }

    public static MonotonicSnapshotSeqAllocator seededAtLastSent(long lastSentSeq) {
        return new MonotonicSnapshotSeqAllocator(lastSentSeq);
    }

    /** Allocates the next fresh seq. Throws when the sequence space is exhausted. */
    public synchronized long allocateNext() {
        if (lastIssuedSeq == Long.MAX_VALUE) {
            throw new IllegalStateException(
                    "snapshot seq space exhausted; stop or resubscribe, never reuse");
        }
        lastIssuedSeq += 1L;
        return lastIssuedSeq;
    }

    /** Highest seq issued so far ({@code -1} before the first allocation). */
    public synchronized long current() {
        return lastIssuedSeq;
    }

    /** True when {@code seq} has never been issued by this allocator. */
    public synchronized boolean isUnissued(long seq) {
        return seq > lastIssuedSeq;
    }

    /** True when a candidate seq is strictly newer than a previously issued seq. */
    public static boolean isStrictlyNewer(long candidateSeq, long previouslyIssuedSeq) {
        return candidateSeq > previouslyIssuedSeq;
    }
}
