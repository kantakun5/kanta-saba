package dev.fugu.blocks.sync;

import dev.fugu.api.blocks.PlacedBlockSnapshot;
import dev.fugu.blocks.model.SubscriberSyncState;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockWireMessages;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.ChunkSyncAckExpectation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Server-authoritative chunk subscription sync (B-233b design 5.4, R3/N01): shared chunk
 * state stays at {@code (chunkGen, contentVersion, immutableBlocks)} while each subscriber
 * runs its own seq/ACK machine ({@link ChunkSubscriberSession}).
 *
 * <p>The two confirmation points are strictly separate: <b>point 1</b> —
 * {@link #onChunkSyncAck} accepts only the exact authoritative expectation for the current
 * attempt, moving that subscriber {@code AWAITING_RECOVERY_ACK -> ACTIVE}; <b>point 2</b> —
 * {@link #sendDelta} emits only deltas the server issues <em>after</em> that acceptance.
 * Deltas presented while awaiting are withheld and dropped, never queued for later reuse;
 * after acceptance the server re-issues under a fresh seq. A capability-less (legacy)
 * subscription is never placed in ACK-wait: it takes the single full snapshot or an explicit
 * {@code SYNC_SUSPENDED_CAPABILITY_REQUIRED}.
 */
public final class ChunkSyncManager {

    /** Shared authoritative chunk state (one per chunk key, moved only by the server). */
    public record SharedChunk(
            ChunkKey key,
            long chunkGen,
            long contentVersion,
            long mirrorGen,
            List<PlacedBlockSnapshot> blocks) {

        public SharedChunk {
            Objects.requireNonNull(key, "key");
            if (chunkGen < 0 || contentVersion < 0 || mirrorGen < 0) {
                throw new IllegalArgumentException("chunkGen/contentVersion/mirrorGen must be >= 0");
            }
            blocks = List.copyOf(Objects.requireNonNull(blocks, "blocks"));
            if (blocks.size() > BlockWireProtocol.MAX_CHUNK_BLOCKS * 64) {
                throw new IllegalArgumentException("shared chunk block list implausibly large");
            }
        }
    }

    /** Supplies combinable catch-up changes for resync case 1, or {@code null} when not combinable. */
    @FunctionalInterface
    public interface CatchUpDeltaProvider {
        List<BlockWireMessages.DeltaEntry> deltaBetween(long baseContentVersion, long targetContentVersion);
    }

    public record AckHandleResult(
            boolean accepted,
            ChunkSyncAckExpectation.Decision decision,
            SubscriberSyncState stateAfter,
            String detail) {

        public AckHandleResult {
            Objects.requireNonNull(decision, "decision");
            Objects.requireNonNull(detail, "detail");
        }
    }

    public record DeltaSendResult(List<OutboundFrame> frames, boolean sent, String reason) {

        public DeltaSendResult {
            frames = List.copyOf(Objects.requireNonNull(frames, "frames"));
            Objects.requireNonNull(reason, "reason");
            if (sent && frames.isEmpty()) {
                throw new IllegalArgumentException("a sent delta must carry at least one frame");
            }
        }

        public static DeltaSendResult sent(List<OutboundFrame> frames) {
            return new DeltaSendResult(frames, true, "sent");
        }

        public static DeltaSendResult withheld(String reason) {
            return new DeltaSendResult(List.of(), false, reason);
        }
    }

    public enum ResyncOutcomeKind {
        FULL_IMAGE_SPLIT,
        FULL_IMAGE_LEGACY,
        DELTA_SENT,
        ALREADY_CURRENT,
        COALESCED,
        SUSPENDED_UNRECOVERABLE,
        SUSPENDED_CAPABILITY_REQUIRED,
        REJECTED_STALE_SUBSCRIPTION,
        REJECTED_UNKNOWN_SESSION
    }

    public record ResyncOutcome(
            ResyncOutcomeKind kind, List<OutboundFrame> frames, SubscriberSyncState stateAfter) {

        public ResyncOutcome {
            Objects.requireNonNull(kind, "kind");
            frames = List.copyOf(Objects.requireNonNull(frames, "frames"));
        }
    }

    public record SharedGenPropagation(
            ChunkSubscriberSession.SessionKey sessionKey,
            SubscriberSyncState stateAfter,
            List<OutboundFrame> frames,
            boolean capabilitySuspended) {

        public SharedGenPropagation {
            Objects.requireNonNull(sessionKey, "sessionKey");
            frames = List.copyOf(Objects.requireNonNull(frames, "frames"));
        }
    }

    private final Map<ChunkKey, SharedChunk> sharedChunks = new LinkedHashMap<>();
    private final Map<ChunkSubscriberSession.SessionKey, ChunkSubscriberSession> sessions =
            new LinkedHashMap<>();
    private final CatchUpDeltaProvider catchUpProvider;

    public ChunkSyncManager() {
        this(null);
    }

    public ChunkSyncManager(CatchUpDeltaProvider catchUpProvider) {
        this.catchUpProvider = catchUpProvider;
    }

    // ---------------------------------------------------------------- shared state

    /**
     * Initial registration of a shared chunk. Re-registration is accepted
     * only when byte-identical (idempotent no-op): a chunk-generation or
     * content-version rollback, a generation change, or any other overwrite
     * is rejected — generation changes must go through the anchor-proved
     * propagation path ({@link #applySharedChunkGenAfterAnchorProved}) and
     * content changes through {@link #applyServerChunkChange}, so unproved
     * state can never silently replace proved state.
     */
    public synchronized void registerSharedChunk(SharedChunk shared) {
        Objects.requireNonNull(shared, "shared");
        SharedChunk existing = sharedChunks.get(shared.key());
        if (existing != null) {
            if (shared.equals(existing)) {
                return;
            }
            throw new IllegalArgumentException(
                    "shared chunk re-registration rejected (rollback/unproved overwrite): existing gen="
                            + existing.chunkGen() + " version=" + existing.contentVersion()
                            + " candidate gen=" + shared.chunkGen()
                            + " version=" + shared.contentVersion() + " key=" + shared.key()
                            + " (use applyServerChunkChange / anchor-proved propagation)");
        }
        sharedChunks.put(shared.key(), shared);
    }

    public synchronized void registerSharedChunk(
            ChunkKey key, long chunkGen, long contentVersion, long mirrorGen,
            List<PlacedBlockSnapshot> blocks) {
        registerSharedChunk(new SharedChunk(key, chunkGen, contentVersion, mirrorGen, blocks));
    }

    public synchronized Optional<SharedChunk> sharedChunk(ChunkKey key) {
        return Optional.ofNullable(sharedChunks.get(key));
    }

    public synchronized SharedChunk requireSharedChunk(ChunkKey key) {
        SharedChunk shared = sharedChunks.get(key);
        if (shared == null) {
            throw new IllegalStateException("no shared chunk registered: " + key);
        }
        return shared;
    }

    /** One server-authoritative atomic commit: content version +1, same chunk generation. */
    public synchronized SharedChunk applyServerChunkChange(ChunkKey key, List<PlacedBlockSnapshot> newBlocks) {
        SharedChunk current = requireSharedChunk(key);
        SharedChunk next = new SharedChunk(key, current.chunkGen(), current.contentVersion() + 1,
                current.mirrorGen(), newBlocks);
        sharedChunks.put(key, next);
        return next;
    }

    // ---------------------------------------------------------------- subscriptions

    public synchronized ChunkSubscriberSession subscribe(
            long connectionEpoch, long subscriptionEpoch, String viewerUuid, ChunkKey key,
            Set<BlockCapability> negotiatedCaps) {
        SharedChunk shared = requireSharedChunk(key);
        var sessionKey = new ChunkSubscriberSession.SessionKey(
                connectionEpoch, subscriptionEpoch, viewerUuid, key);
        if (sessions.containsKey(sessionKey)) {
            throw new IllegalStateException("subscription already exists: " + sessionKey);
        }
        ChunkSubscriberSession session =
                new ChunkSubscriberSession(sessionKey, negotiatedCaps, shared.chunkGen());
        sessions.put(sessionKey, session);
        return session;
    }

    /** Removes and invalidates a subscription; late frames/ACKs for its epochs find nothing. */
    public synchronized void unsubscribe(ChunkSubscriberSession.SessionKey key) {
        ChunkSubscriberSession removed = sessions.remove(key);
        if (removed != null) {
            removed.invalidate();
        }
    }

    public synchronized Optional<ChunkSubscriberSession> session(
            ChunkSubscriberSession.SessionKey key) {
        ChunkSubscriberSession session = sessions.get(key);
        return session != null && session.isActiveSubscription() ? Optional.of(session) : Optional.empty();
    }

    public synchronized List<ChunkSubscriberSession> sessionsFor(ChunkKey key) {
        List<ChunkSubscriberSession> out = new ArrayList<>();
        for (ChunkSubscriberSession session : sessions.values()) {
            if (session.chunkKey().equals(key) && session.isActiveSubscription()) {
                out.add(session);
            }
        }
        return List.copyOf(out);
    }

    /** All active subscriptions of one viewer (any connection epoch). */
    public synchronized List<ChunkSubscriberSession> sessionsForViewer(String viewerUuid) {
        Objects.requireNonNull(viewerUuid, "viewerUuid");
        List<ChunkSubscriberSession> out = new ArrayList<>();
        for (ChunkSubscriberSession session : sessions.values()) {
            if (session.viewerUuid().equals(viewerUuid) && session.isActiveSubscription()) {
                out.add(session);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Invalidates every subscription of one viewer on one connection epoch
     * (capability re-hello / connection close): server frames must never be
     * assembled again under the stale capability snapshot, and held session
     * objects refuse further sends.
     *
     * @return how many subscriptions were invalidated
     */
    public synchronized int invalidateSubscriptionsForViewer(String viewerUuid, long connectionEpoch) {
        Objects.requireNonNull(viewerUuid, "viewerUuid");
        List<ChunkSubscriberSession.SessionKey> doomed = new ArrayList<>();
        for (ChunkSubscriberSession session : sessions.values()) {
            if (session.viewerUuid().equals(viewerUuid) && session.connectionEpoch() == connectionEpoch) {
                doomed.add(session.key());
            }
        }
        for (ChunkSubscriberSession.SessionKey key : doomed) {
            unsubscribe(key);
        }
        return doomed.size();
    }

    private ChunkSubscriberSession findSession(long connectionEpoch, String viewerUuid, ChunkKey key) {
        ChunkSubscriberSession found = null;
        for (ChunkSubscriberSession session : sessions.values()) {
            if (session.connectionEpoch() == connectionEpoch
                    && session.viewerUuid().equals(viewerUuid)
                    && session.chunkKey().equals(key)
                    && session.isActiveSubscription()) {
                found = session; // latest matching subscription wins
            }
        }
        return found;
    }

    // ---------------------------------------------------------------- full images (point 1)

    /**
     * Sends the current full image to one subscriber by capability: split subscribers always
     * receive {@code chunk_snapshot_part} frames and enter {@code AWAITING_RECOVERY_ACK};
     * legacy subscribers receive the single {@code chunk_snapshot} and stay ACTIVE (or suspend
     * with {@code SYNC_SUSPENDED_CAPABILITY_REQUIRED} when it cannot fit one frame).
     */
    public synchronized List<OutboundFrame> sendFullImage(
            ChunkSubscriberSession.SessionKey key, long nowEpochMs) {
        ChunkSubscriberSession session = session(key)
                .orElseThrow(() -> new IllegalStateException("unknown/invalidated session: " + key));
        if (session.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
            return List.of();
        }
        SharedChunk shared = requireSharedChunk(key.chunkKey());
        if (session.isChunkSplitNegotiated()) {
            return sendSplitFullImage(session, shared, nowEpochMs, false);
        }
        return sendLegacyFullImage(session, shared);
    }

    private List<OutboundFrame> sendLegacyFullImage(ChunkSubscriberSession session, SharedChunk shared) {
        PaletteBuild build = buildPalette(shared.blocks());
        long seq = session.nextSeq();
        BlockWireMessages.ChunkSnapshotMessage message;
        try {
            message = new BlockWireMessages.ChunkSnapshotMessage(
                    shared.key().worldKey(), shared.key().chunkX(), shared.key().chunkZ(),
                    shared.chunkGen(), seq, true, build.palette(), build.entries());
            BlockWireMessages.encodeChunkSnapshot(message); // enforces the 65,536 B single-frame cap
        } catch (IllegalArgumentException ex) {
            session.suspendCapabilityRequired();
            return List.of();
        }
        SentFrameRecord record = new SentFrameRecord(session.connectionEpoch(),
                session.subscriptionEpoch(), shared.chunkGen(), seq,
                shared.contentVersion(), shared.contentVersion(),
                SentFrameRecord.FrameKind.SNAPSHOT_SINGLE);
        session.recordSent(record);
        session.acceptLegacyFullImage(shared.chunkGen(), shared.contentVersion());
        return List.of(new OutboundFrame.LegacySnapshot(message, record));
    }

    private List<OutboundFrame> sendSplitFullImage(
            ChunkSubscriberSession session, SharedChunk shared, long nowEpochMs, boolean newChunkGen) {
        List<List<PlacedBlockSnapshot>> parts = partition(shared.blocks());
        int totalParts = parts.size();
        if (totalParts > BlockWireMessagesV2.MAX_SNAPSHOT_PARTS) {
            session.suspendUnrecoverable();
            return List.of();
        }
        ChunkSubscriberSession.RecoveryAttempt attempt;
        try {
            attempt = newChunkGen
                    ? session.beginRecoveryForNewChunkGen(
                            shared.chunkGen(), shared.contentVersion(), totalParts, nowEpochMs)
                    : session.beginRecoveryAttempt(
                            shared.chunkGen(), shared.contentVersion(), totalParts, nowEpochMs);
        } catch (IllegalStateException exhausted) {
            // Series budget exhausted inside the session (it suspended itself where required).
            return List.of();
        }
        long seq = attempt.snapshotSeq();
        List<OutboundFrame> frames = new ArrayList<>(totalParts);
        SentFrameRecord record = new SentFrameRecord(session.connectionEpoch(),
                session.subscriptionEpoch(), shared.chunkGen(), seq,
                shared.contentVersion(), shared.contentVersion(),
                SentFrameRecord.FrameKind.SNAPSHOT_PART);
        for (int i = 0; i < totalParts; i++) {
            PaletteBuild build = buildPalette(parts.get(i));
            BlockWireMessagesV2.ChunkSnapshotPartMessage message =
                    new BlockWireMessagesV2.ChunkSnapshotPartMessage(
                            shared.key().worldKey(), shared.key().chunkX(), shared.key().chunkZ(),
                            shared.chunkGen(), seq, shared.contentVersion(),
                            session.subscriptionEpoch(), i == 0, i, totalParts,
                            build.palette(), build.entries());
            try {
                BlockWireMessagesV2.encodeChunkSnapshotPart(message); // <= 65,536 B per part
            } catch (IllegalArgumentException ex) {
                session.suspendUnrecoverable();
                return List.of();
            }
            frames.add(new OutboundFrame.SnapshotPart(message, record));
        }
        session.recordSent(record);
        return List.copyOf(frames);
    }

    private static List<List<PlacedBlockSnapshot>> partition(List<PlacedBlockSnapshot> blocks) {
        if (blocks.isEmpty()) {
            return List.of(List.of());
        }
        List<List<PlacedBlockSnapshot>> parts = new ArrayList<>();
        for (int from = 0; from < blocks.size(); from += BlockWireProtocol.MAX_CHUNK_BLOCKS) {
            int to = Math.min(blocks.size(), from + BlockWireProtocol.MAX_CHUNK_BLOCKS);
            parts.add(blocks.subList(from, to));
        }
        return parts;
    }

    private record PaletteBuild(
            List<String> palette, List<BlockWireMessages.ChunkBlockEntry> entries) {
    }

    private static PaletteBuild buildPalette(List<PlacedBlockSnapshot> blocks) {
        Map<String, Integer> paletteIndex = new LinkedHashMap<>();
        List<BlockWireMessages.ChunkBlockEntry> entries = new ArrayList<>(blocks.size());
        for (PlacedBlockSnapshot block : blocks) {
            Integer index = paletteIndex.get(block.blockDefId());
            if (index == null) {
                index = paletteIndex.size();
                paletteIndex.put(block.blockDefId(), index);
            }
            entries.add(new BlockWireMessages.ChunkBlockEntry(
                    block.x(), block.y(), block.z(), index, block.revision(), block.stateIndex()));
        }
        return new PaletteBuild(new ArrayList<>(paletteIndex.keySet()), entries);
    }

    // ---------------------------------------------------------------- point 1 ACK / point 2 deltas

    /** Point-1 gate: only the current attempt's exact authoritative tuple may activate. */
    public synchronized AckHandleResult onChunkSyncAck(
            ChunkSubscriberSession.SessionKey key, ChunkSyncAckExpectation.ChunkSyncAckValues ack) {
        Objects.requireNonNull(ack, "ack");
        ChunkSubscriberSession session = sessions.get(key);
        if (session == null || !session.isActiveSubscription()) {
            return new AckHandleResult(false,
                    ChunkSyncAckExpectation.Decision.REJECT_NO_AUTHORITATIVE_EXPECTATION, null,
                    "unknown or invalidated subscription (stale epoch)");
        }
        if (!session.isChunkSplitNegotiated()) {
            return new AckHandleResult(false,
                    ChunkSyncAckExpectation.Decision.REJECT_NO_AUTHORITATIVE_EXPECTATION,
                    session.state(), "legacy subscription never waits for chunk_sync_ack");
        }
        ChunkSubscriberSession.AckOutcome outcome = session.onChunkSyncAck(ack);
        return new AckHandleResult(outcome.accepted(), outcome.decision(), outcome.stateAfter(),
                outcome.accepted()
                        ? "point-1 ACK accepted; point-2 deltas may now be issued"
                        : "ACK rejected (" + outcome.decision() + "); subscriber remains stopped");
    }

    /** Convenience overload taking the wire {@code FBA1 chunk_sync_ack} action record. */
    public synchronized AckHandleResult onChunkSyncAck(
            long connectionEpoch, String viewerUuid,
            dev.fugu.contracts.blocks.BlockStudioActionsV2.ChunkSyncAckAction ack) {
        Objects.requireNonNull(ack, "ack");
        var key = new ChunkSubscriberSession.SessionKey(connectionEpoch, ack.subscriptionEpoch(),
                viewerUuid, new ChunkKey(ack.worldKey(), ack.chunkX(), ack.chunkZ()));
        return onChunkSyncAck(key, ack.toValues());
    }

    /**
     * Point-2 gate: sends a delta only to an ACTIVE subscriber whose applied base equals
     * {@code baseContentVersion}. While the subscriber awaits its point-1 ACK (or is
     * suspended) the delta is withheld and dropped — it is never queued, and a post-ACK
     * catch-up must be re-issued by the server under a fresh seq.
     */
    public synchronized DeltaSendResult sendDelta(
            ChunkSubscriberSession.SessionKey key, List<BlockWireMessages.DeltaEntry> changes,
            long baseContentVersion) {
        Objects.requireNonNull(changes, "changes");
        ChunkSubscriberSession session = sessions.get(key);
        if (session == null || !session.isActiveSubscription()) {
            return DeltaSendResult.withheld("unknown/invalidated subscription");
        }
        if (!session.allowsNormalDeltas()) {
            return DeltaSendResult.withheld(
                    "deltas are not sent while " + session.state() + " (point-2 gate)");
        }
        SharedChunk shared = requireSharedChunk(key.chunkKey());
        if (shared.contentVersion() <= baseContentVersion) {
            return DeltaSendResult.withheld("no newer content version to send");
        }
        if (session.appliedContentVersion() != baseContentVersion) {
            return DeltaSendResult.withheld(
                    "base mismatch: session applied=" + session.appliedContentVersion()
                            + " base=" + baseContentVersion + " (full image required)");
        }
        long seq = session.nextSeq();
        SentFrameRecord record = new SentFrameRecord(session.connectionEpoch(),
                session.subscriptionEpoch(), shared.chunkGen(), seq,
                baseContentVersion, shared.contentVersion(), SentFrameRecord.FrameKind.DELTA);
        if (session.isChunkSplitNegotiated()) {
            BlockWireMessagesV2.ExtendedChunkDeltaMessage message =
                    new BlockWireMessagesV2.ExtendedChunkDeltaMessage(
                            shared.key().worldKey(), shared.key().chunkX(), shared.key().chunkZ(),
                            shared.chunkGen(), seq, false, session.subscriptionEpoch(),
                            baseContentVersion, shared.contentVersion(), changes);
            try {
                BlockWireMessagesV2.encodeExtendedChunkDelta(message); // <= 4,096 B
            } catch (IllegalArgumentException ex) {
                return DeltaSendResult.withheld("extended delta exceeds 4,096 B: " + ex.getMessage());
            }
            session.recordSent(record);
            session.noteDeltaSentAsClientBase(baseContentVersion, shared.contentVersion());
            return DeltaSendResult.sent(List.of(new OutboundFrame.ExtendedDelta(message, record)));
        }
        BlockWireMessages.ChunkDeltaMessage message = new BlockWireMessages.ChunkDeltaMessage(
                shared.key().worldKey(), shared.key().chunkX(), shared.key().chunkZ(),
                shared.chunkGen(), seq, false, changes);
        try {
            BlockWireMessages.encodeChunkDelta(message); // <= 4,096 B
        } catch (IllegalArgumentException ex) {
            return DeltaSendResult.withheld("legacy delta exceeds 4,096 B: " + ex.getMessage());
        }
        session.recordSent(record);
        session.noteDeltaSentAsClientBase(baseContentVersion, shared.contentVersion());
        return DeltaSendResult.sent(List.of(new OutboundFrame.LegacyDelta(message, record)));
    }

    /**
     * Sends {@code changes} when combinable (at most 32 changes, at most 4,096 B encoded);
     * otherwise falls back to a fresh full image under the capability rules.
     */
    public synchronized DeltaSendResult sendCatchUpDeltaOrFullImage(
            ChunkSubscriberSession.SessionKey key, List<BlockWireMessages.DeltaEntry> changes,
            long baseContentVersion, long nowEpochMs) {
        ChunkSubscriberSession session = sessions.get(key);
        if (session == null || !session.isActiveSubscription()) {
            return DeltaSendResult.withheld("unknown/invalidated subscription");
        }
        if (!session.allowsNormalDeltas()) {
            return DeltaSendResult.withheld("deltas withheld while " + session.state());
        }
        if (changes != null && changes.size() <= BlockWireProtocol.MAX_DELTA_CHANGES) {
            DeltaSendResult delta = sendDelta(key, changes, baseContentVersion);
            if (delta.sent()) {
                return delta;
            }
            if (delta.reason().contains("base mismatch")) {
                return DeltaSendResult.withheld(delta.reason());
            }
        }
        List<OutboundFrame> full = sendFullImage(key, nowEpochMs);
        return full.isEmpty()
                ? DeltaSendResult.withheld("delta not combinable and full image unavailable")
                : new DeltaSendResult(full, true, "full-image fallback");
    }

    /** A duplicate resync during an in-flight recovery coalesces: no new seq is allocated. */
    public synchronized ResyncOutcome handleDuplicateResyncWhileAwaiting(
            ChunkSubscriberSession.SessionKey key) {
        ChunkSubscriberSession session = sessions.get(key);
        if (session == null || !session.isActiveSubscription()) {
            return new ResyncOutcome(ResyncOutcomeKind.REJECTED_UNKNOWN_SESSION, List.of(), null);
        }
        if (session.state() == SubscriberSyncState.AWAITING_RECOVERY_ACK
                && session.activeRecovery().isPresent()) {
            return new ResyncOutcome(ResyncOutcomeKind.COALESCED, List.of(), session.state());
        }
        return new ResyncOutcome(ResyncOutcomeKind.ALREADY_CURRENT, List.of(), session.state());
    }

    // ---------------------------------------------------------------- resync requests

    /**
     * Legacy (capability-less) resync: future generation suspends only the requester; an old
     * generation or a non-future same-generation seq recovers via the single full snapshot
     * (capability suspension when oversized). ACKs are never involved on this path, and the
     * shared chunk generation never moves because of one client's report.
     */
    public synchronized ResyncOutcome handleLegacyResync(
            long connectionEpoch, String viewerUuid,
            dev.fugu.contracts.blocks.BlockStudioActionsV2.LegacyRequestChunkResyncAction req,
            long nowEpochMs) {
        Objects.requireNonNull(req, "req");
        ChunkKey key = new ChunkKey(req.worldKey(), req.chunkX(), req.chunkZ());
        ChunkSubscriberSession session = findSession(connectionEpoch, viewerUuid, key);
        if (session == null) {
            return new ResyncOutcome(ResyncOutcomeKind.REJECTED_UNKNOWN_SESSION, List.of(), null);
        }
        SharedChunk shared = requireSharedChunk(key);
        if (req.chunkGen() > shared.chunkGen()) {
            session.suspendUnrecoverable();
            return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                    List.of(), session.state());
        }
        if (req.chunkGen() == shared.chunkGen() && req.seq() > session.lastSentSeq()) {
            session.suspendUnrecoverable();
            return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                    List.of(), session.state());
        }
        if (session.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
            // Terminal suspension: an empty frame list here is the unrecoverable
            // state itself, never a capability suspension.
            return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                    List.of(), session.state());
        }
        List<OutboundFrame> frames = sendFullImage(session.key(), nowEpochMs);
        ResyncOutcomeKind kind;
        if (!frames.isEmpty()) {
            kind = ResyncOutcomeKind.FULL_IMAGE_LEGACY;
        } else if (session.state() == SubscriberSyncState.SYNC_SUSPENDED_CAPABILITY_REQUIRED) {
            kind = ResyncOutcomeKind.SUSPENDED_CAPABILITY_REQUIRED;
        } else {
            // Empty for any other reason means the session itself ended
            // unrecoverable (split exhaustion path) — classify from the
            // actual session state, not by assumption.
            kind = ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE;
        }
        return new ResyncOutcome(kind, frames, session.state());
    }

    /**
     * Extended (v1_chunk_split) resync with the full generation/seq/version separation of
     * design 5.4: stale subscription epochs are dropped untouched; future generations and
     * future seq/version values suspend only the requester; an old generation branches
     * straight to the current generation's split full image; {@code baseMissing} retries the
     * bounded recovery series; a determined base branches on the single sent-record tuple.
     */
    public synchronized ResyncOutcome handleExtendedResync(
            long connectionEpoch, String viewerUuid,
            dev.fugu.contracts.blocks.BlockStudioActionsV2.ExtendedRequestChunkResyncAction req,
            long nowEpochMs) {
        Objects.requireNonNull(req, "req");
        ChunkKey key = new ChunkKey(req.worldKey(), req.chunkX(), req.chunkZ());
        ChunkSubscriberSession session = findSession(connectionEpoch, viewerUuid, key);
        if (session == null) {
            return new ResyncOutcome(ResyncOutcomeKind.REJECTED_UNKNOWN_SESSION, List.of(), null);
        }
        if (req.subscriptionEpoch() != session.subscriptionEpoch()) {
            return new ResyncOutcome(ResyncOutcomeKind.REJECTED_STALE_SUBSCRIPTION,
                    List.of(), session.state());
        }
        if (session.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
            // Terminal suspension must never be masked as ALREADY_CURRENT (or any
            // other branch below): the session only recovers via a new subscription.
            return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                    List.of(), session.state());
        }
        SharedChunk shared = requireSharedChunk(key);
        if (req.chunkGen() > shared.chunkGen()) {
            session.suspendUnrecoverable();
            return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                    List.of(), session.state());
        }
        if (req.chunkGen() < shared.chunkGen()) {
            // Old-generation seqs are never compared against current-generation lastSentSeq.
            return fullImageOutcome(session, shared, nowEpochMs);
        }
        // Same current generation from here on.
        if (req.baseMissing()) {
            if (session.state() == SubscriberSyncState.SYNC_SUSPENDED_UNRECOVERABLE) {
                return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                        List.of(), session.state());
            }
            if (!session.canRetryRecovery(nowEpochMs)) {
                session.suspendUnrecoverable();
                return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                        List.of(), session.state());
            }
            return fullImageOutcome(session, shared, nowEpochMs);
        }
        long appliedSeq = req.appliedSeq();
        long appliedVersion = req.appliedContentVersion();
        Optional<SentFrameRecord> last = session.lastSentRecord();
        if (last.isPresent() && appliedSeq == last.get().seq()
                && appliedVersion == last.get().contentVersion()) {
            if (appliedVersion == shared.contentVersion()) {
                return new ResyncOutcome(ResyncOutcomeKind.ALREADY_CURRENT,
                        List.of(), session.state());
            }
            List<BlockWireMessages.DeltaEntry> catchUp = catchUpProvider == null
                    ? null
                    : catchUpProvider.deltaBetween(appliedVersion, shared.contentVersion());
            if (catchUp != null && catchUp.size() <= BlockWireProtocol.MAX_DELTA_CHANGES
                    && session.state() == SubscriberSyncState.ACTIVE) {
                DeltaSendResult delta = sendDelta(session.key(), catchUp, appliedVersion);
                if (delta.sent()) {
                    return new ResyncOutcome(ResyncOutcomeKind.DELTA_SENT, delta.frames(), session.state());
                }
            }
            return fullImageOutcome(session, shared, nowEpochMs);
        }
        if (last.isPresent() && appliedSeq == last.get().seq()) {
            // Same seq, version mismatch: version-ahead is a contradiction (suspend only the
            // requester); version-behind is a tuple mismatch recoverable by a full image.
            if (appliedVersion > shared.contentVersion()) {
                session.suspendUnrecoverable();
                return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                        List.of(), session.state());
            }
            return fullImageOutcome(session, shared, nowEpochMs);
        }
        if (last.isPresent() && appliedSeq < last.get().seq()
                && appliedVersion <= shared.contentVersion()) {
            return fullImageOutcome(session, shared, nowEpochMs);
        }
        if (last.isEmpty()) {
            if (appliedVersion > shared.contentVersion() || appliedSeq > session.lastSentSeq()) {
                session.suspendUnrecoverable();
                return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                        List.of(), session.state());
            }
            return fullImageOutcome(session, shared, nowEpochMs);
        }
        // appliedSeq > lastSentSeq, or a future version: stop only this subscriber.
        session.suspendUnrecoverable();
        return new ResyncOutcome(ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE,
                List.of(), session.state());
    }

    private ResyncOutcome fullImageOutcome(
            ChunkSubscriberSession session, SharedChunk shared, long nowEpochMs) {
        List<OutboundFrame> frames = sendFullImage(session.key(), nowEpochMs);
        ResyncOutcomeKind kind;
        if (frames.isEmpty()) {
            kind = session.state() == SubscriberSyncState.SYNC_SUSPENDED_CAPABILITY_REQUIRED
                    ? ResyncOutcomeKind.SUSPENDED_CAPABILITY_REQUIRED
                    : ResyncOutcomeKind.SUSPENDED_UNRECOVERABLE;
        } else {
            kind = session.isChunkSplitNegotiated()
                    ? ResyncOutcomeKind.FULL_IMAGE_SPLIT
                    : ResyncOutcomeKind.FULL_IMAGE_LEGACY;
        }
        return new ResyncOutcome(kind, frames, session.state());
    }

    // ---------------------------------------------------------------- shared generation propagation

    /**
     * Applies an anchor-proved shared {@code chunkGen} change to every subscriber by capability:
     * split subscribers receive the new generation's split parts and enter
     * {@code AWAITING_RECOVERY_ACK}; legacy subscribers receive the single snapshot and stay
     * ACTIVE, or suspend with {@code SYNC_SUSPENDED_CAPABILITY_REQUIRED} when oversized —
     * never ACK-wait. Callers must invoke this only after the anchor commit sync proved the
     * change; one subscriber's resync report can never move the shared generation.
     */
    public synchronized List<SharedGenPropagation> applySharedChunkGenAfterAnchorProved(
            ChunkKey key, long newChunkGen, long newContentVersion, long newMirrorGen,
            List<PlacedBlockSnapshot> newBlocks, long nowEpochMs) {
        SharedChunk current = requireSharedChunk(key);
        if (newChunkGen <= current.chunkGen()) {
            throw new IllegalArgumentException(
                    "shared gen propagation requires newChunkGen > current ("
                            + current.chunkGen() + "): " + newChunkGen);
        }
        SharedChunk next = new SharedChunk(key, newChunkGen, newContentVersion, newMirrorGen, newBlocks);
        sharedChunks.put(key, next);
        List<SharedGenPropagation> results = new ArrayList<>();
        for (ChunkSubscriberSession session : sessionsFor(key)) {
            List<OutboundFrame> frames;
            boolean capabilitySuspended = false;
            if (session.isChunkSplitNegotiated()) {
                frames = sendSplitFullImage(session, next, nowEpochMs, true);
            } else {
                session.resetSeqSpaceForNewChunkGen(newChunkGen);
                frames = sendLegacyFullImage(session, next);
                capabilitySuspended =
                        session.state() == SubscriberSyncState.SYNC_SUSPENDED_CAPABILITY_REQUIRED;
            }
            results.add(new SharedGenPropagation(
                    session.key(), session.state(), frames, capabilitySuspended));
        }
        return List.copyOf(results);
    }
}
