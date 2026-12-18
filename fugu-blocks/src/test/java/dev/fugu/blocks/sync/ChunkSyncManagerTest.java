package dev.fugu.blocks.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.blocks.PlacedBlockSnapshot;
import dev.fugu.blocks.model.SubscriberSyncState;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockWireMessages;
import dev.fugu.contracts.blocks.ChunkSyncAckExpectation;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * ChunkSyncManager (design 5.4 / N01): split full image -> point-1 ACK -> point-2 delta,
 * pre-ACK delta withholding, stale attempt/ACK rejection with same-version non-reused seqs,
 * bounded 3-attempt/10-second head-missing recovery, legacy capability branch (never ACK-wait),
 * seq-equivalence vs version-ahead separation, and anchor-proved shared chunkGen propagation.
 */
class ChunkSyncManagerTest {

    private static final String WORLD_UUID = "223e4567-e89b-42d3-a456-426614174000";
    private static final String WORLD_KEY = "minecraft:overworld";
    private static final String VIEWER_A = "123e4567-e89b-42d3-a456-426614174000";
    private static final String VIEWER_B = "123e4567-e89b-42d3-a456-426614174001";
    private static final String VIEWER_C = "123e4567-e89b-42d3-a456-426614174002";
    private static final ChunkKey KEY = new ChunkKey(WORLD_KEY, 0, 0);

    private static final Set<BlockCapability> SPLIT =
            EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_CHUNK_SPLIT);
    private static final Set<BlockCapability> LEGACY = EnumSet.of(BlockCapability.V1_BASE);

    private static PlacedBlockSnapshot placed(int x, int y, int z, String defId) {
        return new PlacedBlockSnapshot(WORLD_UUID, WORLD_KEY,
                Math.floorDiv(x, 16), Math.floorDiv(z, 16), 5L, x, y, z, defId, 1L,
                "minecraft:stone", 0);
    }

    private static ChunkSyncManager managerWith(ChunkKey key, long gen, long version,
            List<PlacedBlockSnapshot> blocks) {
        ChunkSyncManager manager = new ChunkSyncManager();
        manager.registerSharedChunk(key, gen, version, 3L, blocks);
        return manager;
    }

    private static ChunkSyncAckExpectation.ChunkSyncAckValues ack(
            long sub, long gen, long seq, long version) {
        return new ChunkSyncAckExpectation.ChunkSyncAckValues(sub, gen, seq, version);
    }

    private static BlockWireMessages.DeltaEntry delta(int x, int y, int z, String defId) {
        return new BlockWireMessages.DeltaEntry(x, y, z, defId, 1L, 0);
    }

    @Test
    void splitFullImagePoint1AckThenPoint2Delta() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession session = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);

        List<OutboundFrame> frames = manager.sendFullImage(session.key(), 1_000L);
        assertEquals(1, frames.size());
        assertTrue(frames.get(0) instanceof OutboundFrame.SnapshotPart);
        assertEquals(0L, frames.get(0).seq());
        assertEquals(5L, frames.get(0).chunkGen());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, session.state());
        assertEquals(SentFrameRecord.FrameKind.SNAPSHOT_PART, session.lastSentRecord().orElseThrow().frameKind());
        assertFalse(session.allowsNormalDeltas());

        // Wrong-seq ACK: rejected, stays AWAITING (never silently ACTIVE).
        var wrong = manager.onChunkSyncAck(session.key(), ack(11L, 5L, 5L, 10L));
        assertFalse(wrong.accepted());
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_SEQ_MISMATCH, wrong.decision());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, session.state());

        // Point 1: exact authoritative tuple activates; applied/base pin the full image v10.
        var accepted = manager.onChunkSyncAck(session.key(), ack(11L, 5L, 0L, 10L));
        assertTrue(accepted.accepted());
        assertEquals(SubscriberSyncState.ACTIVE, session.state());
        assertEquals(10L, session.appliedContentVersion());
        assertEquals(10L, session.baseContentVersion());

        // Point 2: only a delta issued after acceptance is sent, seq advances by exactly 1.
        manager.applyServerChunkChange(KEY, List.of(placed(1, 64, 1, "def1"), placed(2, 64, 2, "def1")));
        var sent = manager.sendDelta(session.key(), List.of(delta(2, 64, 2, "def1")), 10L);
        assertTrue(sent.sent());
        assertTrue(sent.frames().get(0) instanceof OutboundFrame.ExtendedDelta);
        assertEquals(1L, sent.frames().get(0).seq());
        SentFrameRecord record = session.lastSentRecord().orElseThrow();
        assertEquals(10L, record.baseContentVersion());
        assertEquals(11L, record.contentVersion());
        assertEquals(SentFrameRecord.FrameKind.DELTA, record.frameKind());
        assertEquals(2, session.sentFrameRing().size());
    }

    @Test
    void deltaBeforeAckIsWithheldAndNeverReused() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession session = manager.subscribe(1L, 11L, VIEWER_B, KEY, SPLIT);
        manager.sendFullImage(session.key(), 1_000L);

        manager.applyServerChunkChange(KEY, List.of(placed(1, 64, 1, "def1"), placed(2, 64, 2, "def1")));
        var withheld = manager.sendDelta(session.key(), List.of(delta(2, 64, 2, "def1")), 10L);
        assertFalse(withheld.sent(), "point-2 gate: no delta while AWAITING_RECOVERY_ACK");
        assertTrue(withheld.frames().isEmpty());
        assertEquals(1, session.sentFrameRing().size(),
                "the withheld delta was never sent, hence never entered the ring for later reuse");

        var accepted = manager.onChunkSyncAck(session.key(), ack(11L, 5L, 0L, 10L));
        assertTrue(accepted.accepted());
        // After point 1, the server re-issues the catch-up under a fresh seq (never a queued replay).
        var sent = manager.sendDelta(session.key(), List.of(delta(2, 64, 2, "def1")), 10L);
        assertTrue(sent.sent());
        assertEquals(1L, sent.frames().get(0).seq());
        assertEquals(2, session.sentFrameRing().size());
        assertEquals(SentFrameRecord.FrameKind.DELTA, session.sentFrameRing().get(1).frameKind());
    }

    @Test
    void sameVersionRetryAllocatesFreshSeqAndStaleAckRejected() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession session = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        var first = manager.sendFullImage(session.key(), 1_000L);
        assertEquals(0L, first.get(0).seq());

        // Head part (partIndex 0) lost: baseMissing resync closes attempt 0, allocates seq 1
        // for the SAME contentVersion (non-reuse), expectation rebinds to the new attempt.
        var retry = manager.handleExtendedResync(1L, VIEWER_A,
                new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                        "req-1", WORLD_KEY, 0, 0, 5L, 11L, true, 10L, null, null),
                2_000L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.FULL_IMAGE_SPLIT, retry.kind());
        assertEquals(1L, retry.frames().get(0).seq());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, session.state());
        assertFalse(session.isExpectedSnapshotSeq(0L), "stale head seq 0 must be rejected");
        assertTrue(session.isStaleSnapshotSeq(0L));
        assertTrue(session.isExpectedSnapshotSeq(1L));

        // Late ACK for the superseded attempt: rejected even though gen/version match.
        var staleAck = manager.onChunkSyncAck(session.key(), ack(11L, 5L, 0L, 10L));
        assertFalse(staleAck.accepted());
        assertEquals(ChunkSyncAckExpectation.Decision.REJECT_SEQ_MISMATCH, staleAck.decision());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, session.state());

        var goodAck = manager.onChunkSyncAck(session.key(), ack(11L, 5L, 1L, 10L));
        assertTrue(goodAck.accepted());
        assertEquals(SubscriberSyncState.ACTIVE, session.state());
    }

    @Test
    void headMissingRecoveryBoundedToThreeAttemptsAndTenSeconds() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession session = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        manager.sendFullImage(session.key(), 1_000L); // attempt 1 of 3
        var second = manager.handleExtendedResync(1L, VIEWER_A, baseMissing(11L), 2_000L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.FULL_IMAGE_SPLIT, second.kind());
        assertEquals(1L, second.frames().get(0).seq());
        var third = manager.handleExtendedResync(1L, VIEWER_A, baseMissing(11L), 3_000L);
        assertEquals(2L, third.frames().get(0).seq());
        var exhausted = manager.handleExtendedResync(1L, VIEWER_A, baseMissing(11L), 4_000L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE, exhausted.kind());
        assertTrue(exhausted.frames().isEmpty());
        assertEquals(SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE, session.state());
        assertTrue(manager.sendFullImage(session.key(), 4_500L).isEmpty(),
                "unrecoverable suspension never auto-retries (resubscribe/new gen only)");

        // 10-second window: a second subscriber series started at t=0 expires at t=10001.
        ChunkSubscriberSession sessionB = manager.subscribe(1L, 12L, VIEWER_B, KEY, SPLIT);
        manager.sendFullImage(sessionB.key(), 0L);
        var expired = manager.handleExtendedResync(1L, VIEWER_B, baseMissing(12L), 10_001L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE, expired.kind());
        assertEquals(SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE, sessionB.state());
    }

    private static BlockStudioActionsV2.ExtendedRequestChunkResyncAction baseMissing(long sub) {
        return new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                "req-bm", WORLD_KEY, 0, 0, 5L, sub, true, null, null, null);
    }

    @Test
    void legacySubscriptionNeverWaitsForAckAndOversizeSuspendsCapability() {
        // Small legacy chunk: single snapshot -> ACTIVE immediately, no ACK concept.
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession legacy = manager.subscribe(1L, 21L, VIEWER_A, KEY, LEGACY);
        var frames = manager.sendFullImage(legacy.key(), 1_000L);
        assertEquals(1, frames.size());
        assertTrue(frames.get(0) instanceof OutboundFrame.LegacySnapshot);
        assertEquals(SubscriberSyncState.ACTIVE, legacy.state(), "legacy path never enters ACK-wait");
        assertEquals(0L, legacy.lastSentSeq());
        // An ACK presented on a legacy subscription is meaningless and changes nothing.
        var ackResult = manager.onChunkSyncAck(legacy.key(), ack(21L, 5L, 0L, 10L));
        assertFalse(ackResult.accepted());
        assertEquals(SubscriberSyncState.ACTIVE, legacy.state());

        manager.applyServerChunkChange(KEY, List.of(placed(1, 64, 1, "def1"), placed(2, 64, 2, "def1")));
        var delta = manager.sendDelta(legacy.key(), List.of(delta(2, 64, 2, "def1")), 10L);
        assertTrue(delta.sent());
        assertTrue(delta.frames().get(0) instanceof OutboundFrame.LegacyDelta);
        assertEquals(1L, delta.frames().get(0).seq());

        // Old-generation legacy resync: single snapshot of the CURRENT generation (seq continues).
        var oldGen = manager.handleLegacyResync(1L, VIEWER_A,
                new BlockStudioActionsV2.LegacyRequestChunkResyncAction(
                        "req-old", WORLD_KEY, 0, 0, 4L, 0L),
                2_000L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.FULL_IMAGE_LEGACY, oldGen.kind());
        assertEquals(5L, oldGen.frames().get(0).chunkGen());
        assertEquals(2L, oldGen.frames().get(0).seq());

        // Oversized legacy image (800 distinct defs cannot fit one 65,536 B frame):
        // explicit capability suspension, never split frames, never ACK-wait.
        ChunkKey bigKey = new ChunkKey(WORLD_KEY, 2, 0);
        List<PlacedBlockSnapshot> many = new ArrayList<>();
        int n = 0;
        outer:
        for (int y = -64; y <= 319 && n < 800; y++) {
            for (int x = 32; x < 48 && n < 800; x++) {
                for (int z = 0; z < 16 && n < 800; z++) {
                    many.add(placed(x, y, z, String.format("def-%04d", n)));
                    n++;
                }
            }
        }
        ChunkSyncManager bigManager = managerWith(bigKey, 2L, 3L, many);
        ChunkSubscriberSession bigLegacy = bigManager.subscribe(1L, 31L, VIEWER_B, bigKey, LEGACY);
        var bigFrames = bigManager.sendFullImage(bigLegacy.key(), 1_000L);
        assertTrue(bigFrames.isEmpty());
        assertEquals(SubscriberSyncState.SYNC_SUSPENDED_CAPABILITY_REQUIRED, bigLegacy.state());
        assertTrue(bigLegacy.sentFrameRing().isEmpty());
        // The same oversized chunk is fine for a split subscriber (parts, ACK-wait).
        ChunkSubscriberSession bigSplit = bigManager.subscribe(1L, 32L, VIEWER_C, bigKey, SPLIT);
        var splitFrames = bigManager.sendFullImage(bigSplit.key(), 1_000L);
        assertFalse(splitFrames.isEmpty());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, bigSplit.state());
    }

    @Test
    void sharedChunkGenAfterAnchorPropagatesByCapabilityAndIsolatesSubscribers() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession split = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        ChunkSubscriberSession legacy = manager.subscribe(1L, 12L, VIEWER_B, KEY, LEGACY);
        manager.sendFullImage(split.key(), 1_000L);
        manager.sendFullImage(legacy.key(), 1_000L);
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, split.state());
        assertEquals(SubscriberSyncState.ACTIVE, legacy.state());

        // One subscriber's future-generation report suspends ONLY that subscriber;
        // the shared generation and the other subscriber are untouched.
        var future = manager.handleExtendedResync(1L, VIEWER_A,
                new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                        "req-future", WORLD_KEY, 0, 0, 99L, 11L, false, null, 10L, 0L),
                1_100L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE, future.kind());
        assertEquals(5L, manager.requireSharedChunk(KEY).chunkGen());
        assertEquals(SubscriberSyncState.ACTIVE, legacy.state());

        // Anchor-proved shared gen change: split -> new-gen parts + ACK-wait (seq restarts 0);
        // legacy -> single snapshot, stays ACTIVE, never ACK-wait.
        var propagated = manager.applySharedChunkGenAfterAnchorProved(
                KEY, 6L, 11L, 4L, List.of(placed(1, 64, 1, "def1"), placed(3, 64, 3, "def1")), 2_000L);
        assertEquals(2, propagated.size());
        assertEquals(6L, manager.requireSharedChunk(KEY).chunkGen());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, split.state());
        assertEquals(0L, split.lastSentSeq());
        assertEquals(6L, split.lastSentRecord().orElseThrow().chunkGen());
        assertEquals(SubscriberSyncState.ACTIVE, legacy.state());
        assertEquals(0L, legacy.lastSentSeq());
        assertEquals(6L, legacy.lastSentRecord().orElseThrow().chunkGen());
        assertFalse(propagated.stream().anyMatch(p -> p.capabilitySuspended()));

        // The split subscriber recovers on the point-1 ACK for the new generation.
        var acked = manager.onChunkSyncAck(split.key(), ack(11L, 6L, 0L, 11L));
        assertTrue(acked.accepted());
        assertEquals(SubscriberSyncState.ACTIVE, split.state());
    }

    @Test
    void seqEquivalenceVsVersionAheadAndStaleSubscriptionEpoch() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession a = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        manager.sendFullImage(a.key(), 1_000L);
        manager.onChunkSyncAck(a.key(), ack(11L, 5L, 0L, 10L));

        // Single-record equality (appliedSeq==lastSentSeq && appliedVersion==lastSentVersion)
        // at the current version: already current, nothing sent, stays ACTIVE.
        var current = manager.handleExtendedResync(1L, VIEWER_A,
                determined(11L, 0L, 10L), 1_100L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.ALREADY_CURRENT, current.kind());
        assertTrue(current.frames().isEmpty());
        assertEquals(SubscriberSyncState.ACTIVE, a.state());

        // Same seq but version-ahead (11 > current 10): contradiction, suspends only B.
        ChunkSubscriberSession b = manager.subscribe(1L, 12L, VIEWER_B, KEY, SPLIT);
        manager.sendFullImage(b.key(), 1_000L);
        manager.onChunkSyncAck(b.key(), ack(12L, 5L, 0L, 10L));
        var ahead = manager.handleExtendedResync(1L, VIEWER_B, determined(12L, 0L, 11L), 1_100L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE, ahead.kind());
        assertEquals(SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE, b.state());
        assertEquals(SubscriberSyncState.ACTIVE, a.state(), "other subscribers are untouched");
        assertEquals(5L, manager.requireSharedChunk(KEY).chunkGen());

        // Stale subscription epoch: dropped without touching the live session.
        ChunkSubscriberSession c = manager.subscribe(1L, 13L, VIEWER_C, KEY, SPLIT);
        manager.sendFullImage(c.key(), 1_000L);
        var stale = manager.handleExtendedResync(1L, VIEWER_C, determined(999L, 0L, 10L), 1_100L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.REJECTED_STALE_SUBSCRIPTION, stale.kind());
        assertTrue(stale.frames().isEmpty());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, c.state());
        assertEquals(0L, c.lastSentSeq());
    }

    private static BlockStudioActionsV2.ExtendedRequestChunkResyncAction determined(
            long sub, long appliedSeq, long appliedVersion) {
        return new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                "req-det", WORLD_KEY, 0, 0, 5L, sub, false, null, appliedVersion, appliedSeq);
    }

    @Test
    void duplicateResyncWhileAwaitingCoalescesWithoutNewSeq() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession session = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        manager.sendFullImage(session.key(), 1_000L);
        long seqBefore = session.allocatorCurrentSeq();
        var coalesced = manager.handleDuplicateResyncWhileAwaiting(session.key());
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.COALESCED, coalesced.kind());
        assertTrue(coalesced.frames().isEmpty());
        assertEquals(seqBefore, session.allocatorCurrentSeq(),
                "coalescing must not allocate a second snapshot seq");
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, session.state());
    }

    @Test
    void nonCombinableDeltaFallsBackToFullImage() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession session = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        manager.sendFullImage(session.key(), 1_000L);
        manager.onChunkSyncAck(session.key(), ack(11L, 5L, 0L, 10L));

        manager.applyServerChunkChange(KEY, List.of(placed(1, 64, 1, "def1")));
        List<BlockWireMessages.DeltaEntry> tooMany = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            tooMany.add(delta(i % 16, 64, i / 16, "def1"));
        }
        var fallback = manager.sendCatchUpDeltaOrFullImage(session.key(), tooMany, 10L, 2_000L);
        assertTrue(fallback.sent());
        assertTrue(fallback.frames().get(0) instanceof OutboundFrame.SnapshotPart,
                "33 changes cannot combine into one FBD1 (<=32): full image instead");
        assertEquals(1L, fallback.frames().get(0).seq());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, session.state());
    }

    // ------------------------------------------------- Fix-3 additions

    @Test
    void suspendedUnrecoverableIsTerminalUntilNewSubscription() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession session = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        manager.sendFullImage(session.key(), 1_000L);
        session.suspendUnrecoverable();
        assertEquals(SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE, session.state());
        assertFalse(session.canRetryRecovery(2_000L),
                "null activeRecovery after exhaustion must not read as a fresh series");
        assertThrows(IllegalStateException.class,
                () -> session.beginRecoveryAttempt(5L, 10L, 1, 2_000L));
        assertThrows(IllegalStateException.class,
                () -> session.acceptLegacyFullImage(5L, 10L));
        assertEquals(SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE, session.state(),
                "terminal state survives every rejected retry path");
        assertTrue(manager.sendFullImage(session.key(), 3_000L).isEmpty());
    }

    @Test
    void extendedResyncOnSuspendedSessionIsNotAlreadyCurrent() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession session = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        manager.sendFullImage(session.key(), 1_000L);
        manager.onChunkSyncAck(session.key(), ack(11L, 5L, 0L, 10L));
        session.suspendUnrecoverable();
        // Stale subscription epochs are still rejected before the suspension check.
        var stale = manager.handleExtendedResync(1L, VIEWER_A, determined(999L, 0L, 10L), 1_100L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.REJECTED_STALE_SUBSCRIPTION, stale.kind());
        // Matching last-sent tuple at the current version would short-circuit to
        // ALREADY_CURRENT, but terminal suspension must win over that shortcut.
        var suspended = manager.handleExtendedResync(1L, VIEWER_A, determined(11L, 0L, 10L), 1_100L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE, suspended.kind());
        assertTrue(suspended.frames().isEmpty());
        assertEquals(SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE, suspended.stateAfter());
        assertEquals(SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE, session.state());
    }

    @Test
    void registerSharedChunkRejectsRollbackAndUnprovedOverwrite() {
        ChunkSyncManager manager = new ChunkSyncManager();
        manager.registerSharedChunk(KEY, 5L, 10L, 3L, List.of(placed(1, 64, 1, "def1")));
        // Identical re-registration is an idempotent no-op.
        manager.registerSharedChunk(KEY, 5L, 10L, 3L, List.of(placed(1, 64, 1, "def1")));
        // Generation rollback.
        assertThrows(IllegalArgumentException.class,
                () -> manager.registerSharedChunk(KEY, 4L, 10L, 3L, List.of(placed(1, 64, 1, "def1"))));
        // Generation change without anchor proof.
        assertThrows(IllegalArgumentException.class,
                () -> manager.registerSharedChunk(KEY, 6L, 10L, 3L, List.of(placed(1, 64, 1, "def1"))));
        // Content-version rollback.
        assertThrows(IllegalArgumentException.class,
                () -> manager.registerSharedChunk(KEY, 5L, 9L, 3L, List.of(placed(1, 64, 1, "def1"))));
        // Same version, different content: unproved overwrite.
        assertThrows(IllegalArgumentException.class,
                () -> manager.registerSharedChunk(KEY, 5L, 10L, 3L, List.of(placed(2, 64, 2, "def1"))));
        // Even a monotonic version advance must use the proved server-change path.
        assertThrows(IllegalArgumentException.class,
                () -> manager.registerSharedChunk(KEY, 5L, 11L, 3L, List.of(placed(2, 64, 2, "def1"))));
        assertEquals(10L, manager.requireSharedChunk(KEY).contentVersion());
        manager.applyServerChunkChange(KEY, List.of(placed(2, 64, 2, "def1")));
        assertEquals(11L, manager.requireSharedChunk(KEY).contentVersion());
    }

    @Test
    void legacyResyncOnUnrecoverableSessionIsNotCapabilityRequired() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession legacy = manager.subscribe(1L, 21L, VIEWER_A, KEY, LEGACY);
        manager.sendFullImage(legacy.key(), 1_000L);
        // Same-generation future seq suspends only this subscriber as unrecoverable.
        var future = manager.handleLegacyResync(1L, VIEWER_A,
                new BlockStudioActionsV2.LegacyRequestChunkResyncAction(
                        "req-future", WORLD_KEY, 0, 0, 5L, 99L),
                1_100L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE, future.kind());
        // A later legacy resync must classify from the actual (unrecoverable)
        // session state, not unconditionally as CAPABILITY_REQUIRED.
        var again = manager.handleLegacyResync(1L, VIEWER_A,
                new BlockStudioActionsV2.LegacyRequestChunkResyncAction(
                        "req-old", WORLD_KEY, 0, 0, 4L, 0L),
                1_200L);
        assertEquals(ChunkSyncManager.ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE, again.kind());
        assertTrue(again.frames().isEmpty());
    }

    @Test
    void emptyChunkSubscribesAndSendsEmptyCompleteSnapshot() {
        ChunkSyncManager manager = managerWith(KEY, 0L, 0L, List.of());
        ChunkSubscriberSession split = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        var splitFrames = manager.sendFullImage(split.key(), 1_000L);
        assertEquals(1, splitFrames.size());
        var part = (OutboundFrame.SnapshotPart) splitFrames.get(0);
        assertTrue(part.message().palette().isEmpty());
        assertTrue(part.message().blocks().isEmpty());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, split.state());

        ChunkSubscriberSession legacy = manager.subscribe(1L, 12L, VIEWER_B, KEY, LEGACY);
        var legacyFrames = manager.sendFullImage(legacy.key(), 1_000L);
        assertEquals(1, legacyFrames.size());
        var snapshot = (OutboundFrame.LegacySnapshot) legacyFrames.get(0);
        assertTrue(snapshot.message().palette().isEmpty());
        assertTrue(snapshot.message().blocks().isEmpty());
        assertEquals(SubscriberSyncState.ACTIVE, legacy.state());
    }

    @Test
    void invalidateSubscriptionsForViewerOnlyAffectsThatViewerEpoch() {
        ChunkSyncManager manager = managerWith(KEY, 5L, 10L, List.of(placed(1, 64, 1, "def1")));
        ChunkSubscriberSession a = manager.subscribe(1L, 11L, VIEWER_A, KEY, SPLIT);
        ChunkSubscriberSession b = manager.subscribe(1L, 12L, VIEWER_B, KEY, SPLIT);
        int invalidated = manager.invalidateSubscriptionsForViewer(VIEWER_A, 1L);
        assertEquals(1, invalidated);
        assertFalse(a.isActiveSubscription());
        assertTrue(manager.session(a.key()).isEmpty());
        assertTrue(b.isActiveSubscription());
        assertTrue(manager.session(b.key()).isPresent());
        assertEquals(1, manager.sessionsForViewer(VIEWER_B).size());
        assertEquals(0, manager.sessionsForViewer(VIEWER_A).size());
    }
}
