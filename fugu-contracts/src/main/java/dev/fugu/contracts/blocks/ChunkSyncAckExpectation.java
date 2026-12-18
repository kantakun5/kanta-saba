package dev.fugu.contracts.blocks;

import java.util.Objects;
import java.util.Optional;

/**
 * Server-authoritative expectation for one {@code FBA1 chunk_sync_ack} (B-233b design
 * 5.2/5.4, R3/N01): the exact {@code (subscriptionEpoch, chunkGen, snapshotSeq,
 * contentVersion)} tuple the current recovery attempt was bound to when its
 * {@code FBC1 chunk_snapshot_part} sequence was sent.
 *
 * <p>Rules enforced here (pure contract logic; the caller owns the live sync state):
 * <ul>
 *   <li>Without an authoritative expectation there is no ACK acceptance at all —
 *       a same-subscription retry must never be adopted on a client's word alone
 *       (no unapproved wire additions, no guessing from late frames).</li>
 *   <li>Every successful retry re-sends the same {@code contentVersion} under a brand-new,
 *       never-reused {@code snapshotSeq}; an ACK carrying a previous attempt's seq is a
 *       stale ACK and is rejected even when version/gen match.</li>
 *   <li>All four fields must match exactly; any mismatch leaves the subscriber in
 *       {@code AWAITING_RECOVERY_ACK} (stopped), never {@code ACTIVE}.</li>
 * </ul>
 */
public record ChunkSyncAckExpectation(
        long subscriptionEpoch, long chunkGen, long expectedSeq, long expectedContentVersion) {

    public enum Decision {
        ACCEPT,
        REJECT_NO_AUTHORITATIVE_EXPECTATION,
        REJECT_SUBSCRIPTION_EPOCH,
        REJECT_CHUNK_GEN,
        REJECT_SEQ_REUSED_OR_STALE,
        REJECT_SEQ_MISMATCH,
        REJECT_CONTENT_VERSION_MISMATCH
    }

    public ChunkSyncAckExpectation {
        if (subscriptionEpoch < 1) {
            throw new IllegalArgumentException("subscriptionEpoch must be >= 1");
        }
        if (chunkGen < 0 || expectedSeq < 0 || expectedContentVersion < 0) {
            throw new IllegalArgumentException("chunkGen/expectedSeq/expectedContentVersion must be >= 0");
        }
    }

    public static ChunkSyncAckExpectation of(
            long subscriptionEpoch, long chunkGen, long snapshotSeq, long contentVersion) {
        return new ChunkSyncAckExpectation(subscriptionEpoch, chunkGen, snapshotSeq, contentVersion);
    }

    /** Exact tuple match (no seq-reuse history available). */
    public Decision evaluate(ChunkSyncAckValues ack) {
        return evaluate(ack, -1L);
    }

    /**
     * Exact tuple match plus the R3 non-reuse rule: {@code expectedSeq} (hence the ACK's
     * applied seq) must be strictly greater than every seq issued before this attempt
     * ({@code highestPreviouslyIssuedSeq}, or {@code -1} when nothing was issued before).
     */
    public Decision evaluate(ChunkSyncAckValues ack, long highestPreviouslyIssuedSeq) {
        Objects.requireNonNull(ack, "ack");
        if (ack.subscriptionEpoch() != subscriptionEpoch) {
            return Decision.REJECT_SUBSCRIPTION_EPOCH;
        }
        if (ack.chunkGen() != chunkGen) {
            return Decision.REJECT_CHUNK_GEN;
        }
        if (expectedSeq <= highestPreviouslyIssuedSeq) {
            return Decision.REJECT_SEQ_REUSED_OR_STALE;
        }
        if (ack.appliedSeq() != expectedSeq) {
            return Decision.REJECT_SEQ_MISMATCH;
        }
        if (ack.appliedContentVersion() != expectedContentVersion) {
            return Decision.REJECT_CONTENT_VERSION_MISMATCH;
        }
        return Decision.ACCEPT;
    }

    /** No authoritative expectation means no acceptance — the R3 fail-closed rule. */
    public static Decision evaluateOptional(Optional<ChunkSyncAckExpectation> expected, ChunkSyncAckValues ack) {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(ack, "ack");
        if (expected.isEmpty()) {
            return Decision.REJECT_NO_AUTHORITATIVE_EXPECTATION;
        }
        return expected.get().evaluate(ack);
    }

    /**
     * The ACK-relevant values of a {@code chunk_sync_ack} action, decoupled from the wire
     * record so sync-state code can build expectations without importing action types.
     */
    public record ChunkSyncAckValues(
            long subscriptionEpoch, long chunkGen, long appliedSeq, long appliedContentVersion) {
        public ChunkSyncAckValues {
            if (subscriptionEpoch < 1) {
                throw new IllegalArgumentException("subscriptionEpoch must be >= 1");
            }
            if (chunkGen < 0 || appliedSeq < 0 || appliedContentVersion < 0) {
                throw new IllegalArgumentException("chunkGen/appliedSeq/appliedContentVersion must be >= 0");
            }
        }
    }
}
