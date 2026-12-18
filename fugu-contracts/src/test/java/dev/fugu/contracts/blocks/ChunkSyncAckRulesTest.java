package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class ChunkSyncAckRulesTest {

    private static ChunkSyncAckExpectation.ChunkSyncAckValues ack(long epoch, long gen, long seq, long version) {
        return new ChunkSyncAckExpectation.ChunkSyncAckValues(epoch, gen, seq, version);
    }

    @Test
    void allocatorIsStrictlyMonotonicAndNeverReuses() {
        MonotonicSnapshotSeqAllocator allocator = new MonotonicSnapshotSeqAllocator(-1L);
        assertEquals(-1L, allocator.current());
        assertEquals(0L, allocator.allocateNext());
        assertEquals(1L, allocator.allocateNext());
        assertEquals(2L, allocator.allocateNext());
        assertFalse(allocator.isUnissued(2L));
        assertFalse(allocator.isUnissued(0L));
        assertTrue(allocator.isUnissued(3L));
        assertTrue(MonotonicSnapshotSeqAllocator.isStrictlyNewer(3L, 2L));
        assertFalse(MonotonicSnapshotSeqAllocator.isStrictlyNewer(2L, 2L));
    }

    @Test
    void allocatorSeedsFromLastSentAndFailsClosedAtExhaustion() {
        MonotonicSnapshotSeqAllocator seeded = MonotonicSnapshotSeqAllocator.seededAtLastSent(41L);
        assertEquals(42L, seeded.allocateNext());
        MonotonicSnapshotSeqAllocator exhausted = new MonotonicSnapshotSeqAllocator(Long.MAX_VALUE);
        assertThrows(IllegalStateException.class, exhausted::allocateNext);
        assertThrows(IllegalArgumentException.class, () -> new MonotonicSnapshotSeqAllocator(-2L));
    }

    @Test
    void exactTupleMatchAccepts() {
        ChunkSyncAckExpectation expected = ChunkSyncAckExpectation.of(3L, 7L, 12L, 40L);
        assertEquals(ChunkSyncAckExpectation.Decision.ACCEPT, expected.evaluate(ack(3, 7, 12, 40)));
        assertEquals(ChunkSyncAckExpectation.Decision.ACCEPT, expected.evaluate(ack(3, 7, 12, 40), 11L));
    }

    @Test
    void everyFieldMismatchIsRejectedIndividually() {
        ChunkSyncAckExpectation expected = ChunkSyncAckExpectation.of(3L, 7L, 12L, 40L);
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_SUBSCRIPTION_EPOCH,
                expected.evaluate(ack(4, 7, 12, 40)));
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_CHUNK_GEN,
                expected.evaluate(ack(3, 8, 12, 40)));
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_SEQ_MISMATCH,
                expected.evaluate(ack(3, 7, 13, 40)));
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_CONTENT_VERSION_MISMATCH,
                expected.evaluate(ack(3, 7, 12, 41)));
    }

    @Test
    void staleAttemptAckIsRejectedEvenWhenTupleMatchesItsOwnAttempt() {
        // Attempt 1 was bound to seq 5 / v40. A retry (same contentVersion!) is now bound
        // to seq 6, so seq 5 has been issued before: the old ACK must not revive anything.
        ChunkSyncAckExpectation staleExpectation = ChunkSyncAckExpectation.of(3L, 7L, 5L, 40L);
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_SEQ_REUSED_OR_STALE,
                staleExpectation.evaluate(ack(3, 7, 5, 40), 6L));
        // The current retry expectation accepts only its own fresh seq.
        ChunkSyncAckExpectation current = ChunkSyncAckExpectation.of(3L, 7L, 6L, 40L);
        assertEquals(ChunkSyncAckExpectation.Decision.ACCEPT, current.evaluate(ack(3, 7, 6, 40), 5L));
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_SEQ_MISMATCH,
                current.evaluate(ack(3, 7, 5, 40), 4L));
    }

    @Test
    void noAuthoritativeExpectationMeansNoAcceptance() {
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_NO_AUTHORITATIVE_EXPECTATION,
                ChunkSyncAckExpectation.evaluateOptional(Optional.empty(), ack(1, 0, 0, 0)));
        ChunkSyncAckExpectation expected = ChunkSyncAckExpectation.of(1L, 0L, 0L, 0L);
        assertEquals(ChunkSyncAckExpectation.Decision.ACCEPT,
                ChunkSyncAckExpectation.evaluateOptional(Optional.of(expected), ack(1, 0, 0, 0)));
    }

    @Test
    void expectationAndValuesValidateRanges() {
        assertThrows(IllegalArgumentException.class, () -> ChunkSyncAckExpectation.of(0L, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> ChunkSyncAckExpectation.of(1L, -1L, 0L, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> new ChunkSyncAckExpectation.ChunkSyncAckValues(1L, 0L, -1L, 0L));
    }
}
