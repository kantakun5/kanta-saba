package dev.fugu.contracts.blocks;

/**
 * Chunk-generation / sequence resync rules for FBC1/FBD1 handling. Old generations and
 * duplicate or out-of-order sequences are discarded; a sequence gap or a generation change
 * without a full snapshot forces a resync instead of applying a partial delta.
 *
 * <p>Within one {@code chunkGen}, {@code seq} is strictly monotonic and must never reset:
 * a same-generation full snapshot may only rebuild idempotently ({@code seq == current}) or
 * catch up ({@code seq > current}); a lower {@code seq} is a stale delayed snapshot and is
 * rejected ({@code REJECT_STALE_SEQ}). To reset {@code seq} — or on chunk reload / palette
 * epoch change — the sender must always increment {@code chunkGen}, after which a full
 * snapshot with a restarted {@code seq} (e.g. 0) is accepted.
 */
public final class BlockWireSyncRules {
    private BlockWireSyncRules() {}

    public enum Decision {
        ACCEPT,
        REJECT_STALE_CHUNK_GEN,
        REJECT_STALE_SEQ,
        REQUIRE_FULL_RESYNC,
        REQUIRE_RESYNC_GAP
    }

    /** Client-side known state for one chunk. */
    public record SyncState(long chunkGen, long seq, boolean initialized) {
        public SyncState {
            if (chunkGen < 0 || seq < 0) {
                throw new IllegalArgumentException("chunkGen/seq must be >= 0");
            }
        }

        public static SyncState uninitialized() {
            return new SyncState(0L, 0L, false);
        }
    }

    public static Decision evaluate(
            SyncState current, long incomingChunkGen, long incomingSeq, boolean fullReset) {
        if (current == null) {
            throw new IllegalArgumentException("current sync state must not be null");
        }
        if (incomingChunkGen < 0 || incomingSeq < 0) {
            throw new IllegalArgumentException("incoming chunkGen/seq must be >= 0");
        }
        if (!current.initialized()) {
            return fullReset ? Decision.ACCEPT : Decision.REQUIRE_FULL_RESYNC;
        }
        if (incomingChunkGen < current.chunkGen()) {
            return Decision.REJECT_STALE_CHUNK_GEN;
        }
        if (incomingChunkGen > current.chunkGen()) {
            return fullReset ? Decision.ACCEPT : Decision.REQUIRE_FULL_RESYNC;
        }
        // Same generation: seq never resets within a chunkGen (see class Javadoc). A full
        // snapshot may rebuild at the same seq or catch up past it, but a lower seq would
        // roll the client back to a delayed snapshot and is rejected as stale.
        if (fullReset) {
            return incomingSeq < current.seq() ? Decision.REJECT_STALE_SEQ : Decision.ACCEPT;
        }
        if (incomingSeq <= current.seq()) {
            return Decision.REJECT_STALE_SEQ;
        }
        if (incomingSeq == current.seq() + 1) {
            return Decision.ACCEPT;
        }
        return Decision.REQUIRE_RESYNC_GAP;
    }

    /** Delta frames never carry a palette reset; they must have fullReset=false. */
    public static Decision evaluateDelta(
            SyncState current, long incomingChunkGen, long incomingSeq) {
        return evaluate(current, incomingChunkGen, incomingSeq, false);
    }

    public static Decision evaluateChunkSnapshot(
            SyncState current, long incomingChunkGen, long incomingSeq, boolean fullReset) {
        return evaluate(current, incomingChunkGen, incomingSeq, fullReset);
    }

    /** A token response expiring at {@code expiresEpochSec} is stale at/after that second. */
    public static boolean isTokenExpired(long expiresEpochSec, long nowEpochSec) {
        return nowEpochSec >= expiresEpochSec;
    }

    /** A response for an older draft revision than the current one must be discarded. */
    public static boolean isStaleDraftResponse(long responseDraftRev, long currentDraftRev) {
        return responseDraftRev < currentDraftRev;
    }

    public static boolean isStaleChunkGen(long incomingChunkGen, long currentChunkGen) {
        return incomingChunkGen < currentChunkGen;
    }

    public static long nextExpectedSeq(SyncState current) {
        if (current == null) {
            throw new IllegalArgumentException("current sync state must not be null");
        }
        return current.seq() + 1;
    }
}
