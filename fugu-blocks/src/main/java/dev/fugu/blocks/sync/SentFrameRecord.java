package dev.fugu.blocks.sync;

import dev.fugu.contracts.blocks.ChunkSyncAckExpectation;
import java.util.Objects;

/**
 * One entry of the per-subscriber sent-frame ring (B-233b design 5.4): the identical record
 * bound when a logical frame was sent. Resync equality is always the whole tuple
 * {@code (connectionEpoch, subscriptionEpoch, chunkGen, seq, baseContentVersion,
 * contentVersion, frameKind)} against a single record — never a mix of fields from different
 * frames (same-seq version-ahead and old-generation seqs are strictly different cases).
 */
public record SentFrameRecord(
        long connectionEpoch,
        long subscriptionEpoch,
        long chunkGen,
        long seq,
        long baseContentVersion,
        long contentVersion,
        FrameKind frameKind) {

    public enum FrameKind {
        /** Legacy single {@code FBC1 chunk_snapshot} (no v1_chunk_split). */
        SNAPSHOT_SINGLE("chunk_snapshot"),
        /** Split {@code FBC1 chunk_snapshot_part} logical image (one seq for all parts). */
        SNAPSHOT_PART("chunk_snapshot_part"),
        /** {@code FBD1 chunk_delta} (legacy or extended, per negotiation). */
        DELTA("chunk_delta");

        private final String wireName;

        FrameKind(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }
    }

    public SentFrameRecord {
        if (connectionEpoch < 1) {
            throw new IllegalArgumentException("connectionEpoch must be >= 1");
        }
        if (subscriptionEpoch < 1) {
            throw new IllegalArgumentException("subscriptionEpoch must be >= 1");
        }
        if (chunkGen < 0 || seq < 0 || baseContentVersion < 0 || contentVersion < 0) {
            throw new IllegalArgumentException(
                    "chunkGen/seq/baseContentVersion/contentVersion must be >= 0");
        }
        Objects.requireNonNull(frameKind, "frameKind");
    }

    /** Full-tuple equality against the record this subscriber actually sent. */
    public boolean matchesTuple(SentFrameRecord other) {
        return other != null
                && connectionEpoch == other.connectionEpoch
                && subscriptionEpoch == other.subscriptionEpoch
                && chunkGen == other.chunkGen
                && seq == other.seq
                && baseContentVersion == other.baseContentVersion
                && contentVersion == other.contentVersion
                && frameKind == other.frameKind;
    }

    /** True when a client-reported {@code (appliedSeq, appliedContentVersion)} equals this record. */
    public boolean matchesApplied(long appliedSeq, long appliedContentVersion) {
        return seq == appliedSeq && contentVersion == appliedContentVersion;
    }

    /** True when this record is the exact frame a server-authoritative ACK expectation binds. */
    public boolean matchesExpectation(ChunkSyncAckExpectation expectation) {
        Objects.requireNonNull(expectation, "expectation");
        return subscriptionEpoch == expectation.subscriptionEpoch()
                && chunkGen == expectation.chunkGen()
                && seq == expectation.expectedSeq()
                && contentVersion == expectation.expectedContentVersion();
    }

    public ChunkSyncAckExpectation toExpectation() {
        return ChunkSyncAckExpectation.of(subscriptionEpoch, chunkGen, seq, contentVersion);
    }
}
