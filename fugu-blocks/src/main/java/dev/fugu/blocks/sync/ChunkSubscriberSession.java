package dev.fugu.blocks.sync;

import dev.fugu.blocks.model.SubscriberSyncState;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockCapabilityNegotiation;
import dev.fugu.contracts.blocks.ChunkSyncAckExpectation;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.MonotonicSnapshotSeqAllocator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Per-subscriber chunk sync state machine (B-233b design 5.4), split from the shared chunk
 * state {@code (chunkGen, contentVersion, immutableBlocks)}: one subscriber's
 * suspension/future values never move the shared generation or another subscriber's seq.
 *
 * <p>Recovery (point 1) is a strictly bounded series per {@code (subscriptionEpoch, chunkGen)}:
 * at most {@value #MAX_RECOVERY_ATTEMPTS} sends within {@value #RECOVERY_WINDOW_MS} ms. Every
 * attempt — including a same-{@code contentVersion} resend — allocates a fresh, never-reused
 * {@code snapshotSeq} from the monotonic allocator and binds parts, ACK expectation, sent-frame
 * record and catch-up permission to that one attempt tuple. Late parts/ACKs from a superseded
 * attempt carry a seq at or below the attempt's predecessor ceiling and are rejected.
 */
public final class ChunkSubscriberSession {

    public static final int MAX_RECOVERY_ATTEMPTS = 3;
    public static final long RECOVERY_WINDOW_MS = 10_000L;
    public static final int MAX_SENT_FRAME_RING = 64;

    /** Subscriber identity inside the manager (exact epochs; stale epochs never match). */
    public record SessionKey(
            long connectionEpoch, long subscriptionEpoch, String viewerUuid, ChunkKey chunkKey) {

        public SessionKey {
            if (connectionEpoch < 1 || subscriptionEpoch < 1) {
                throw new IllegalArgumentException("connection/subscription epoch must be >= 1");
            }
            if (!CustomBlockContract.isValidCanonicalUuid(viewerUuid)) {
                throw new IllegalArgumentException("viewerUuid must be canonical: " + viewerUuid);
            }
            Objects.requireNonNull(chunkKey, "chunkKey");
        }
    }

    /** One in-flight recovery attempt, bound to its allocated snapshot seq. */
    public record RecoveryAttempt(
            long snapshotSeq,
            long chunkGen,
            long contentVersion,
            int totalParts,
            long highestSeqBeforeAttempt,
            long seriesStartEpochMs,
            int attemptNumberInSeries) {

        public RecoveryAttempt {
            if (snapshotSeq < 0 || chunkGen < 0 || contentVersion < 0) {
                throw new IllegalArgumentException("attempt seq/gen/version must be >= 0");
            }
            if (totalParts < 1) {
                throw new IllegalArgumentException("totalParts must be >= 1");
            }
            if (attemptNumberInSeries < 1 || attemptNumberInSeries > MAX_RECOVERY_ATTEMPTS) {
                throw new IllegalArgumentException("attemptNumberInSeries out of range");
            }
        }
    }

    /** Result of presenting a {@code chunk_sync_ack} to this session. */
    public record AckOutcome(
            boolean accepted,
            ChunkSyncAckExpectation.Decision decision,
            SubscriberSyncState stateAfter) {

        public AckOutcome {
            Objects.requireNonNull(decision, "decision");
            Objects.requireNonNull(stateAfter, "stateAfter");
            if (accepted != (decision == ChunkSyncAckExpectation.Decision.ACCEPT)) {
                throw new IllegalArgumentException("accepted must mirror the ACCEPT decision");
            }
        }
    }

    private final SessionKey key;
    private final Set<BlockCapability> negotiated;
    private MonotonicSnapshotSeqAllocator snapshotSeqAllocator;
    private final Deque<SentFrameRecord> sentFrameRing = new ArrayDeque<>();

    private SubscriberSyncState state = SubscriberSyncState.ACTIVE;
    private boolean activeSubscription = true;

    private long syncedChunkGen;
    private long baseContentVersion = -1L;
    private long appliedContentVersion = -1L;
    private long lastSentSeq = -1L;
    private long lastSentContentVersion = -1L;
    private SentFrameRecord lastSentRecord;

    private RecoveryAttempt activeRecovery;
    private ChunkSyncAckExpectation ackExpectation;
    private int recoveryAttemptsUsed;
    private long recoverySeriesStartEpochMs = -1L;

    public ChunkSubscriberSession(
            SessionKey key, Set<BlockCapability> negotiated, long syncedChunkGen) {
        this.key = Objects.requireNonNull(key, "key");
        this.negotiated = Set.copyOf(Objects.requireNonNull(negotiated, "negotiated"));
        if (syncedChunkGen < 0) {
            throw new IllegalArgumentException("syncedChunkGen must be >= 0");
        }
        this.syncedChunkGen = syncedChunkGen;
        this.snapshotSeqAllocator = new MonotonicSnapshotSeqAllocator(-1L);
    }

    /** Seeds a resumed session whose allocator must continue after {@code lastSentSeq}. */
    public static ChunkSubscriberSession resumed(
            SessionKey key, Set<BlockCapability> negotiated, long syncedChunkGen, long lastSentSeq) {
        ChunkSubscriberSession session = new ChunkSubscriberSession(key, negotiated, syncedChunkGen);
        if (lastSentSeq < -1L) {
            throw new IllegalArgumentException("lastSentSeq must be >= -1");
        }
        session.lastSentSeq = lastSentSeq;
        session.syncAllocatorTo(lastSentSeq);
        return session;
    }

    // ---------------------------------------------------------------- identity/capability

    public SessionKey key() {
        return key;
    }

    public long connectionEpoch() {
        return key.connectionEpoch();
    }

    public long subscriptionEpoch() {
        return key.subscriptionEpoch();
    }

    public String viewerUuid() {
        return key.viewerUuid();
    }

    public ChunkKey chunkKey() {
        return key.chunkKey();
    }

    public Set<BlockCapability> negotiatedCaps() {
        return negotiated;
    }

    public boolean isChunkSplitNegotiated() {
        return BlockCapabilityNegotiation.isChunkSplitNegotiated(negotiated);
    }

    public boolean isLegacySubscription() {
        return !isChunkSplitNegotiated();
    }

    public boolean isActiveSubscription() {
        return activeSubscription;
    }

    /** Invalidates this subscription (unsubscribe / superseded epoch): nothing may be sent. */
    public synchronized void invalidate() {
        activeSubscription = false;
        activeRecovery = null;
        ackExpectation = null;
    }

    // ---------------------------------------------------------------- state views

    public synchronized SubscriberSyncState state() {
        return state;
    }

    public synchronized boolean allowsNormalDeltas() {
        return activeSubscription && state.allowsNormalDeltas();
    }

    public synchronized boolean isSuspended() {
        return state.isSuspended();
    }

    public synchronized long syncedChunkGen() {
        return syncedChunkGen;
    }

    public synchronized long baseContentVersion() {
        return baseContentVersion;
    }

    public synchronized long appliedContentVersion() {
        return appliedContentVersion;
    }

    public synchronized long lastSentSeq() {
        return lastSentSeq;
    }

    public synchronized long nextSeq() {
        return lastSentSeq + 1L;
    }

    public synchronized long lastSentContentVersion() {
        return lastSentContentVersion;
    }

    public synchronized Optional<SentFrameRecord> lastSentRecord() {
        return Optional.ofNullable(lastSentRecord);
    }

    public synchronized Optional<RecoveryAttempt> activeRecovery() {
        return Optional.ofNullable(activeRecovery);
    }

    public synchronized Optional<ChunkSyncAckExpectation> ackExpectation() {
        return Optional.ofNullable(ackExpectation);
    }

    public synchronized int recoveryAttemptsUsed() {
        return recoveryAttemptsUsed;
    }

    public synchronized long allocatorCurrentSeq() {
        return snapshotSeqAllocator.current();
    }

    /** Oldest-to-newest copy of the bounded sent-frame ring (at most 64 records). */
    public synchronized List<SentFrameRecord> sentFrameRing() {
        return Collections.unmodifiableList(new ArrayList<>(sentFrameRing));
    }

    public synchronized Optional<SentFrameRecord> findSentRecord(long seq, long chunkGen) {
        for (SentFrameRecord record : sentFrameRing) {
            if (record.seq() == seq && record.chunkGen() == chunkGen) {
                return Optional.of(record);
            }
        }
        return Optional.empty();
    }

    // ---------------------------------------------------------------- seq bookkeeping

    private void syncAllocatorTo(long seq) {
        while (snapshotSeqAllocator.current() < seq) {
            snapshotSeqAllocator.allocateNext();
        }
    }

    private long allocateFreshSeq() {
        long seq = snapshotSeqAllocator.allocateNext();
        return seq;
    }

    /**
     * Records one logical sent frame. The seq must be exactly {@code lastSentSeq + 1} for this
     * session generation (recovery snapshot seqs are pre-allocated by {@link #beginRecoveryAttempt}
     * and arrive here as that next seq). The ring is capped at {@link #MAX_SENT_FRAME_RING}.
     */
    public synchronized void recordSent(SentFrameRecord record) {
        Objects.requireNonNull(record, "record");
        if (!activeSubscription) {
            throw new IllegalStateException("cannot send on an invalidated subscription");
        }
        if (record.connectionEpoch() != key.connectionEpoch()
                || record.subscriptionEpoch() != key.subscriptionEpoch()) {
            throw new IllegalArgumentException("sent record epochs do not match this session");
        }
        if (record.seq() != nextSeq()) {
            throw new IllegalArgumentException(
                    "sent seq " + record.seq() + " != expected next seq " + nextSeq()
                            + " (seq advances by exactly 1 per logical frame)");
        }
        syncAllocatorTo(record.seq());
        sentFrameRing.addLast(record);
        while (sentFrameRing.size() > MAX_SENT_FRAME_RING) {
            sentFrameRing.removeFirst();
        }
        lastSentRecord = record;
        lastSentSeq = record.seq();
        lastSentContentVersion = record.contentVersion();
        if (record.chunkGen() != syncedChunkGen) {
            syncedChunkGen = record.chunkGen();
        }
    }

    // ---------------------------------------------------------------- recovery lifecycle

    /**
     * Opens (or retries) a bounded recovery series. On a retry the previous attempt is closed
     * first and its expectation discarded, so late parts/ACKs of the old seq can never be
     * adopted. Returns the new attempt; the caller sends the parts under
     * {@code attempt.snapshotSeq()} and records exactly one {@link SentFrameRecord}.
     */
    public synchronized RecoveryAttempt beginRecoveryAttempt(
            long chunkGen, long contentVersion, int totalParts, long nowEpochMs) {
        if (!isChunkSplitNegotiated()) {
            throw new IllegalStateException(
                    "recovery attempts with chunk_sync_ack require v1_chunk_split");
        }
        if (!activeSubscription) {
            throw new IllegalStateException("subscription invalidated");
        }
        if (state == SubscriberSyncState.SYNC_SUSPENDED_CAPABILITY_REQUIRED) {
            throw new IllegalStateException("capability suspension blocks recovery attempts");
        }
        if (state == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
            // Terminal until a new subscription/epoch (or an anchor-proved new
            // chunk generation via resetSeqSpaceForNewChunkGen): an exhausted
            // series must never reset its budget here and silently re-arm.
            throw new IllegalStateException(
                    "SYNC_SUSPENDED_UNRECOVERABLE is terminal for this subscription");
        }
        if (chunkGen < 0 || contentVersion < 0 || totalParts < 1) {
            throw new IllegalArgumentException("chunkGen/contentVersion/totalParts invalid");
        }
        if (activeRecovery == null && state == SubscriberSyncState.ACTIVE) {
            recoveryAttemptsUsed = 0;
            recoverySeriesStartEpochMs = nowEpochMs;
        }
        if (recoveryAttemptsUsed >= MAX_RECOVERY_ATTEMPTS) {
            suspendUnrecoverableLocked();
            throw new IllegalStateException(
                    "recovery series exhausted (" + MAX_RECOVERY_ATTEMPTS + " attempts)");
        }
        if (nowEpochMs - recoverySeriesStartEpochMs > RECOVERY_WINDOW_MS) {
            suspendUnrecoverableLocked();
            throw new IllegalStateException(
                    "recovery series exceeded " + RECOVERY_WINDOW_MS + " ms window");
        }
        long highestBefore = snapshotSeqAllocator.current();
        long snapshotSeq = allocateFreshSeq();
        recoveryAttemptsUsed++;
        activeRecovery = new RecoveryAttempt(snapshotSeq, chunkGen, contentVersion, totalParts,
                highestBefore, recoverySeriesStartEpochMs, recoveryAttemptsUsed);
        ackExpectation = ChunkSyncAckExpectation.of(
                key.subscriptionEpoch(), chunkGen, snapshotSeq, contentVersion);
        syncedChunkGen = chunkGen;
        state = SubscriberSyncState.AWAITING_RECOVERY_ACK;
        return activeRecovery;
    }

    /**
     * Begins recovery for a *new* shared chunk generation: the seq space legitimately restarts
     * ({@code seq = 0} full reset under the new generation, per the wire rules) because the
     * generation itself separates old frames. Same-generation retries never take this path.
     */
    public synchronized RecoveryAttempt beginRecoveryForNewChunkGen(
            long newChunkGen, long contentVersion, int totalParts, long nowEpochMs) {
        if (newChunkGen < 0 || contentVersion < 0 || totalParts < 1) {
            throw new IllegalArgumentException("chunkGen/contentVersion/totalParts invalid");
        }
        resetSeqSpaceForNewChunkGen(newChunkGen);
        return beginRecoveryAttempt(newChunkGen, contentVersion, totalParts, nowEpochMs);
    }

    /**
     * Resets per-generation seq bookkeeping for an anchor-proved shared generation change.
     * The wire contract restarts seq under the new generation (old tuples stay
     * distinguishable by chunkGen; the previous expectation is discarded), so the
     * per-generation allocator is legitimately re-seeded. Same-generation retries never
     * take this path — they must allocate a fresh, never-reused seq.
     */
    public synchronized void resetSeqSpaceForNewChunkGen(long newChunkGen) {
        if (newChunkGen < 0) {
            throw new IllegalArgumentException("newChunkGen must be >= 0");
        }
        lastSentSeq = -1L;
        lastSentContentVersion = -1L;
        lastSentRecord = null;
        baseContentVersion = -1L;
        appliedContentVersion = -1L;
        syncedChunkGen = newChunkGen;
        activeRecovery = null;
        ackExpectation = null;
        recoveryAttemptsUsed = 0;
        recoverySeriesStartEpochMs = -1L;
        snapshotSeqAllocator = new MonotonicSnapshotSeqAllocator(-1L);
        state = SubscriberSyncState.ACTIVE;
    }

    /** True when {@code seq} is the current authoritative snapshot seq for this session. */
    public synchronized boolean isExpectedSnapshotSeq(long seq) {
        return ackExpectation != null && ackExpectation.expectedSeq() == seq
                && activeRecovery != null
                && seq > activeRecovery.highestSeqBeforeAttempt();
    }

    /** True when a presented seq belongs to a superseded/exhausted attempt and must be dropped. */
    public synchronized boolean isStaleSnapshotSeq(long seq) {
        if (activeRecovery != null) {
            return seq <= activeRecovery.highestSeqBeforeAttempt() || seq != activeRecovery.snapshotSeq();
        }
        return seq <= lastSentSeq;
    }

    /**
     * Point-1 ACK gate: accepts only the exact server-authoritative expectation tuple
     * (subscription epoch, chunk generation, fresh snapshot seq, content version). On accept the
     * session becomes ACTIVE and applied/base pin the acked full image; on any reject it stays
     * exactly where it was (AWAITING_RECOVERY_ACK), never silently ACTIVE.
     */
    public synchronized AckOutcome onChunkSyncAck(ChunkSyncAckExpectation.ChunkSyncAckValues ack) {
        Objects.requireNonNull(ack, "ack");
        if (!activeSubscription || !isChunkSplitNegotiated()) {
            return new AckOutcome(false,
                    ChunkSyncAckExpectation.Decision.REJECT_NO_AUTHORITATIVE_EXPECTATION, state);
        }
        if (ackExpectation == null || activeRecovery == null) {
            return new AckOutcome(false,
                    ChunkSyncAckExpectation.Decision.REJECT_NO_AUTHORITATIVE_EXPECTATION, state);
        }
        ChunkSyncAckExpectation.Decision decision = ackExpectation.evaluate(
                ack, activeRecovery.highestSeqBeforeAttempt());
        if (decision != ChunkSyncAckExpectation.Decision.ACCEPT) {
            return new AckOutcome(false, decision, state);
        }
        // The record bound at send time must be the same tuple the ACK confirms (point 1).
        if (lastSentRecord == null || !lastSentRecord.matchesExpectation(ackExpectation)) {
            return new AckOutcome(false,
                    ChunkSyncAckExpectation.Decision.REJECT_SEQ_MISMATCH, state);
        }
        appliedContentVersion = ack.appliedContentVersion();
        baseContentVersion = ack.appliedContentVersion();
        syncedChunkGen = ack.chunkGen();
        activeRecovery = null;
        ackExpectation = null;
        recoveryAttemptsUsed = 0;
        recoverySeriesStartEpochMs = -1L;
        state = SubscriberSyncState.ACTIVE;
        return new AckOutcome(true, decision, state);
    }

    /** True when another recovery send fits the 3-attempt / 10-second series budget. */
    public synchronized boolean canRetryRecovery(long nowEpochMs) {
        if (state == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
            // Terminal: a null activeRecovery after exhaustion must never
            // read as a fresh, retryable series.
            return false;
        }
        if (activeRecovery == null) {
            return recoveryAttemptsUsed < MAX_RECOVERY_ATTEMPTS;
        }
        if (recoveryAttemptsUsed >= MAX_RECOVERY_ATTEMPTS) {
            return false;
        }
        return nowEpochMs - recoverySeriesStartEpochMs <= RECOVERY_WINDOW_MS;
    }

    /** Suspends this subscriber only (shared generation and other subscribers untouched). */
    public synchronized void suspendUnrecoverable() {
        suspendUnrecoverableLocked();
    }

    private void suspendUnrecoverableLocked() {
        state = SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE;
        activeRecovery = null;
        ackExpectation = null;
        recoveryAttemptsUsed = MAX_RECOVERY_ATTEMPTS;
        recoverySeriesStartEpochMs = -1L;
    }

    public synchronized void suspendCapabilityRequired() {
        if (state == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
            // Unrecoverable suspension outranks capability suspension; it
            // stays terminal until a new subscription/epoch.
            return;
        }
        state = SubscriberSyncState.SYNC_SUSPENDED_CAPABILITY_REQUIRED;
        activeRecovery = null;
        ackExpectation = null;
    }

    /**
     * Legacy-path full-image acceptance (no ACK exists on that path): pins applied/base to the
     * sent single snapshot and keeps/returns the session to ACTIVE.
     */
    public synchronized void acceptLegacyFullImage(long chunkGen, long contentVersion) {
        if (state == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
            throw new IllegalStateException(
                    "SYNC_SUSPENDED_UNRECOVERABLE is terminal for this subscription");
        }
        syncedChunkGen = chunkGen;
        baseContentVersion = contentVersion;
        appliedContentVersion = contentVersion;
        activeRecovery = null;
        ackExpectation = null;
        state = SubscriberSyncState.ACTIVE;
    }

    /** Pins applied/base after a normally sent delta becomes the client's confirmed base. */
    public synchronized void noteDeltaSentAsClientBase(long baseContentVersion, long contentVersion) {
        this.baseContentVersion = baseContentVersion;
        this.appliedContentVersion = contentVersion;
    }
}
