package dev.fugu.blocks.net;

import dev.fugu.blocks.order.OrderRejectedException;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.sync.OutboundFrame;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockCapabilityNegotiation;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockWireChannel;
import dev.fugu.contracts.blocks.BlockWireMessages;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.StudioErrorDetail;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * {@code FBA1} receive router (B-233b design 5.2/5.4): per-connection
 * {@code client_hello} &harr; {@code server_hello} capability negotiation over
 * the orthogonal four-capability matrix, strict decoder selection by the
 * negotiated set (V2 {@code generate}/{@code edit_region}/{@code cancel} vs
 * the legacy wire, legacy single-{@code seq} vs extended
 * {@code request_chunk_resync} schemas — never payload guessing), the
 * {@code chunk_sync_ack} point-1 wiring into {@link ChunkSyncManager}, the
 * strictly separated public trio ({@code publish_block} /
 * {@code unpublish_block} / {@code set_public_price} are distinct V2 actions
 * routed as-is), quote/order/script/draft delegation, and token-refresh
 * hand-off.
 *
 * <p>Threading (P1-3): when the studio port is DB-backed, {@link #handleFrame}
 * must be invoked off the Paper main thread — the plugin's
 * PluginMessageListener dispatches every frame to the single writer executor
 * and marshals outbound sends back to the main thread through the sink. This
 * router itself performs no blocking I/O beyond delegating to that port.
 *
 * <p>Error discipline: {@code FBS1 studio_error} (existing
 * {@link CustomBlockErrorCode} + allow-listed {@link StudioErrorDetail} only)
 * is sent solely on {@code v1_studio_v2} connections; every other connection
 * gets a chat notice and never a studio frame. The single unnegotiated
 * exception is the direct {@code server_hello} reply to a valid
 * {@code client_hello}. A connection that has not completed {@code client_hello}
 * has every non-hello frame rejected.
 */
public final class BlocksWireRouter {

    /** Outbound delivery seam (Paper plugin messages in production; recording fake in tests). */
    public interface OutboundSink {
        void send(String playerUuid, BlockWireChannel channel, byte[] frame);

        void chat(String playerUuid, String message);
    }

    /** Domain delegation for studio actions that are not wire-owned here. */
    public interface StudioActionPort {
        void handleV2(String playerUuid, BlockStudioActionsV2.Action action);

        void handleLegacy(String playerUuid, BlockWireMessages.StudioActionMessage action);
    }

    public enum Kind {
        SERVER_HELLO_SENT,
        DISPATCHED_V2,
        DISPATCHED_LEGACY,
        CHUNK_ACK_ACCEPTED,
        CHUNK_ACK_REJECTED,
        RESYNC_HANDLED,
        TOKEN_DISPATCHED,
        REJECTED_NOT_HELLO,
        REJECTED_CAPABILITY,
        REJECTED_MALFORMED,
        REJECTED_DOMAIN
    }

    public record Result(Kind kind, Set<BlockCapability> negotiatedCaps, String detail) {
        public Result {
            Objects.requireNonNull(kind, "kind");
            negotiatedCaps = negotiatedCaps == null ? Set.of() : Set.copyOf(negotiatedCaps);
            detail = detail == null ? "" : detail;
        }
    }

    /**
     * Immutable negotiation pair (N-5): {@code helloComplete} and the negotiated
     * capability set are published as one snapshot, never as two fields. The
     * writer lane writes through {@link ConnectionState#publishNegotiation};
     * the Paper main thread ({@code tryActivate}) reads through the router
     * accessors. A plain pair of fields (even {@code volatile}) could be seen
     * torn — new caps beside stale hello state, or vice versa — so the pair
     * lives in a single {@link AtomicReference} slot and every multi-field
     * read takes that one snapshot.
     */
    public record NegotiationSnapshot(boolean helloComplete, Set<BlockCapability> negotiatedCaps) {
        public NegotiationSnapshot {
            negotiatedCaps = negotiatedCaps == null ? Set.of() : Set.copyOf(negotiatedCaps);
        }
    }

    private static final class ConnectionState {
        final long connectionEpoch;
        private final AtomicReference<NegotiationSnapshot> current =
                new AtomicReference<>(new NegotiationSnapshot(false, Set.of()));

        ConnectionState(long connectionEpoch) {
            this.connectionEpoch = connectionEpoch;
        }

        NegotiationSnapshot snapshot() {
            return current.get();
        }

        boolean helloComplete() {
            return current.get().helloComplete();
        }

        Set<BlockCapability> negotiated() {
            return current.get().negotiatedCaps();
        }

        /** Atomically publishes the (helloComplete, caps) pair; no torn intermediate state is observable. */
        void publishNegotiation(Set<BlockCapability> negotiatedCaps) {
            current.set(new NegotiationSnapshot(true, negotiatedCaps));
        }
    }

    private final Set<BlockCapability> serverCapabilities;
    private final ChunkSyncManager chunkSyncManager;
    private final OutboundSink sink;
    private final StudioActionPort studioPort;
    private final BlocksTokenGrantDispatcher tokenDispatcher;
    private final LongSupplier nowEpochMs;
    private final AtomicLong epochSequence = new AtomicLong(0L);
    private final Map<String, ConnectionState> connections = new ConcurrentHashMap<>();

    public BlocksWireRouter(
            Set<BlockCapability> serverCapabilities, ChunkSyncManager chunkSyncManager,
            OutboundSink sink, StudioActionPort studioPort,
            BlocksTokenGrantDispatcher tokenDispatcher, LongSupplier nowEpochMs) {
        this.serverCapabilities = Set.copyOf(Objects.requireNonNull(serverCapabilities, "serverCapabilities"));
        this.chunkSyncManager = Objects.requireNonNull(chunkSyncManager, "chunkSyncManager");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.studioPort = studioPort;
        this.tokenDispatcher = tokenDispatcher;
        this.nowEpochMs = Objects.requireNonNull(nowEpochMs, "nowEpochMs");
    }

    /** Opens a fresh connection identity (capabilities reset to unnegotiated {@code v1_base}). */
    public long openConnection(String playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        long epoch = epochSequence.incrementAndGet();
        connections.put(playerUuid, new ConnectionState(epoch));
        return epoch;
    }

    public void closeConnection(String playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        ConnectionState removed = connections.remove(playerUuid);
        if (removed != null) {
            chunkSyncManager.invalidateSubscriptionsForViewer(playerUuid, removed.connectionEpoch);
        }
    }

    public Optional<Long> connectionEpoch(String playerUuid) {
        ConnectionState state = connections.get(playerUuid);
        return state == null ? Optional.empty() : Optional.of(state.connectionEpoch);
    }

    public Set<BlockCapability> negotiatedCaps(String playerUuid) {
        return negotiationSnapshot(playerUuid).negotiatedCaps();
    }

    public boolean helloComplete(String playerUuid) {
        return negotiationSnapshot(playerUuid).helloComplete();
    }

    /**
     * One consistent (helloComplete, caps) pair read with a single atomic
     * snapshot load — main-thread activation must use this pair (never two
     * separate getter calls) so a re-hello racing activation cannot be
     * observed torn.
     */
    public NegotiationSnapshot negotiationSnapshot(String playerUuid) {
        ConnectionState state = connections.get(playerUuid);
        return state == null ? new NegotiationSnapshot(false, Set.of()) : state.snapshot();
    }

    public Set<BlockCapability> serverCapabilities() {
        return serverCapabilities;
    }

    /**
     * Handles one inbound {@code FBA1} frame. Malformed and unauthorized
     * frames never throw out of this method; they are answered (studio_error
     * or chat, per negotiation) and reported through the returned {@link Result}.
     */
    @SuppressWarnings("unchecked")
    public Result handleFrame(String playerUuid, byte[] frame) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        ConnectionState state = connections.computeIfAbsent(
                playerUuid, ignored -> new ConnectionState(epochSequence.incrementAndGet()));
        Map<String, Object> peek;
        try {
            peek = BlockWireProtocol.decodeFrame(BlockWireChannel.STUDIO_C2S, frame);
        } catch (RuntimeException ex) {
            sendError(state, playerUuid, "wire-error", CustomBlockErrorCode.WIRE_INVALID_JSON, null);
            return new Result(Kind.REJECTED_MALFORMED, state.negotiated(), String.valueOf(ex.getMessage()));
        }
        Object actionRaw = peek.get("action");
        Object requestRaw = peek.get("requestId");
        String action = actionRaw instanceof String s ? s : null;
        String requestId = requestRaw instanceof String s && !s.isBlank() && s.length() <= 64
                ? s : "wire-error";
        if (action == null) {
            sendError(state, playerUuid, requestId, CustomBlockErrorCode.INVALID_ARGUMENT, null);
            return new Result(Kind.REJECTED_MALFORMED, state.negotiated(), "missing action");
        }

        // Pre-hello gate: client_hello is the only admissible first frame.
        if (!state.helloComplete() && !BlockStudioActionsV2.ACTION_CLIENT_HELLO.equals(action)) {
            sink.chat(playerUuid, "ブロック通信の初期化（client_hello）が未完了です");
            return new Result(Kind.REJECTED_NOT_HELLO, state.negotiated(), "action=" + action);
        }

        // client_hello -> server_hello (sole unnegotiated exception), also on re-hello.
        if (BlockStudioActionsV2.ACTION_CLIENT_HELLO.equals(action)) {
            try {
                BlockStudioActionsV2.Action decoded = BlockStudioActionsV2.decodeActionV2(
                        frame, EnumSet.of(BlockCapability.V1_BASE));
                if (!(decoded instanceof BlockStudioActionsV2.ClientHelloAction hello)) {
                    throw new IllegalArgumentException("client_hello decode mismatch");
                }
                Set<BlockCapability> negotiated = BlockCapabilityNegotiation.negotiate(
                        hello.caps(), serverCapabilities);
                if (state.helloComplete()) {
                    // Re-hello (capability update/downgrade): existing chunk
                    // subscriptions were assembled under the stale capability
                    // snapshot. Invalidate them all for this connection so
                    // frames are only ever re-issued after a fresh
                    // subscription under the new negotiated set.
                    chunkSyncManager.invalidateSubscriptionsForViewer(
                            playerUuid, state.connectionEpoch);
                }
                state.publishNegotiation(negotiated);
                byte[] reply = BlockWireMessagesV2.encodeServerHello(new BlockWireMessagesV2.ServerHelloMessage(
                        hello.requestId(), state.connectionEpoch, BlockWireProtocol.WIRE_VERSION, negotiated));
                sink.send(playerUuid, BlockWireChannel.STUDIO_S2C, reply);
                return new Result(Kind.SERVER_HELLO_SENT, negotiated, "caps=" + negotiated);
            } catch (RuntimeException ex) {
                sendError(state, playerUuid, requestId, CustomBlockErrorCode.INVALID_ARGUMENT, null);
                return new Result(Kind.REJECTED_MALFORMED, state.negotiated(), String.valueOf(ex.getMessage()));
            }
        }

        // One snapshot load drives every capability decision for this frame.
        Set<BlockCapability> negotiatedCaps = state.snapshot().negotiatedCaps();
        boolean studio = BlockCapabilityNegotiation.isStudioV2Negotiated(negotiatedCaps);
        boolean generationTrio = BlockStudioActionsV2.GENERATION_EXTENDED_ACTION_NAMES.contains(action);
        boolean v2Only = BlockStudioActionsV2.NEW_ACTION_NAMES.contains(action);

        // Strict decoder selection by negotiated capability, never by payload sniffing.
        if (generationTrio && !studio) {
            return handleLegacy(state, playerUuid, frame, requestId);
        }
        if (v2Only || (generationTrio && studio)) {
            if (!BlockStudioActionsV2.isAllowedOnConnection(action, negotiatedCaps)) {
                sendError(state, playerUuid, requestId, CustomBlockErrorCode.FORBIDDEN,
                        StudioErrorDetail.OPERATION_CLOSED_FAIL_CLOSED.name());
                return new Result(Kind.REJECTED_CAPABILITY, negotiatedCaps, "action=" + action);
            }
            return handleV2(state, playerUuid, frame, requestId);
        }
        if (BlockWireMessages.ALLOWED_STUDIO_ACTIONS.contains(action)) {
            return handleLegacy(state, playerUuid, frame, requestId);
        }
        sendError(state, playerUuid, requestId, CustomBlockErrorCode.INVALID_ARGUMENT, null);
        return new Result(Kind.REJECTED_MALFORMED, state.negotiated(), "unknown action=" + action);
    }

    private Result handleV2(ConnectionState state, String playerUuid, byte[] frame, String requestId) {
        BlockStudioActionsV2.Action action;
        try {
            action = BlockStudioActionsV2.decodeActionV2(frame, state.negotiated());
        } catch (RuntimeException ex) {
            sendError(state, playerUuid, requestId, CustomBlockErrorCode.INVALID_ARGUMENT, null);
            return new Result(Kind.REJECTED_MALFORMED, state.negotiated(), String.valueOf(ex.getMessage()));
        }
        try {
            if (action instanceof BlockStudioActionsV2.ChunkSyncAckAction ack) {
                ChunkSyncManager.AckHandleResult ackResult = chunkSyncManager.onChunkSyncAck(
                        state.connectionEpoch, playerUuid, ack);
                if (ackResult.accepted()) {
                    return new Result(Kind.CHUNK_ACK_ACCEPTED, state.negotiated(), ackResult.detail());
                }
                sendError(state, playerUuid, ack.requestId(),
                        CustomBlockErrorCode.WIRE_RESYNC_REQUIRED, null);
                return new Result(Kind.CHUNK_ACK_REJECTED, state.negotiated(), ackResult.detail());
            }
            if (action instanceof BlockStudioActionsV2.LegacyRequestChunkResyncAction legacy) {
                ChunkSyncManager.ResyncOutcome outcome = chunkSyncManager.handleLegacyResync(
                        state.connectionEpoch, playerUuid, legacy, nowEpochMs.getAsLong());
                return resyncResult(state, playerUuid, legacy.requestId(), outcome);
            }
            if (action instanceof BlockStudioActionsV2.ExtendedRequestChunkResyncAction extended) {
                ChunkSyncManager.ResyncOutcome outcome = chunkSyncManager.handleExtendedResync(
                        state.connectionEpoch, playerUuid, extended, nowEpochMs.getAsLong());
                return resyncResult(state, playerUuid, extended.requestId(), outcome);
            }
            if (action instanceof BlockStudioActionsV2.RequestTokenRefreshAction refresh) {
                if (tokenDispatcher == null) {
                    sendError(state, playerUuid, refresh.requestId(), CustomBlockErrorCode.FORBIDDEN,
                            StudioErrorDetail.OPERATION_CLOSED_FAIL_CLOSED.name());
                    return new Result(Kind.REJECTED_DOMAIN, state.negotiated(), "token dispatcher not wired");
                }
                BlocksTokenGrantDispatcher.DispatchResult dispatched = tokenDispatcher.dispatchRefresh(
                        playerUuid, state.connectionEpoch, state.negotiated(), refresh);
                if (dispatched.sent()) {
                    return new Result(Kind.TOKEN_DISPATCHED, state.negotiated(),
                            "grants=" + dispatched.issuedCount());
                }
                CustomBlockErrorCode error = dispatched.errorCode() == null
                        ? CustomBlockErrorCode.FORBIDDEN : dispatched.errorCode();
                sendError(state, playerUuid, refresh.requestId(), error, null);
                return new Result(Kind.REJECTED_DOMAIN, state.negotiated(),
                        "token rejection=" + dispatched.rejection());
            }
            if (studioPort == null) {
                sendError(state, playerUuid, action.requestId(), CustomBlockErrorCode.FORBIDDEN,
                        StudioErrorDetail.OPERATION_CLOSED_FAIL_CLOSED.name());
                return new Result(Kind.REJECTED_DOMAIN, state.negotiated(), "studio port not wired");
            }
            studioPort.handleV2(playerUuid, action);
            return new Result(Kind.DISPATCHED_V2, state.negotiated(), "action=" + action.action());
        } catch (OrderRejectedException ex) {
            sendError(state, playerUuid, action.requestId(), ex.errorCode(), ex.detail());
            return new Result(Kind.REJECTED_DOMAIN, state.negotiated(),
                    ex.errorCode() + (ex.detail() == null ? "" : ":" + ex.detail()));
        } catch (RuntimeException ex) {
            sendError(state, playerUuid, action.requestId(), CustomBlockErrorCode.INTERNAL_ERROR, null);
            return new Result(Kind.REJECTED_DOMAIN, state.negotiated(), String.valueOf(ex.getMessage()));
        }
    }

    private Result handleLegacy(ConnectionState state, String playerUuid, byte[] frame, String requestId) {
        BlockWireMessages.StudioActionMessage action;
        try {
            action = BlockWireMessages.decodeStudioAction(frame);
        } catch (RuntimeException ex) {
            sendError(state, playerUuid, requestId, CustomBlockErrorCode.INVALID_ARGUMENT, null);
            return new Result(Kind.REJECTED_MALFORMED, state.negotiated(), String.valueOf(ex.getMessage()));
        }
        if (studioPort == null) {
            sendError(state, playerUuid, action.requestId(), CustomBlockErrorCode.FORBIDDEN,
                    StudioErrorDetail.OPERATION_CLOSED_FAIL_CLOSED.name());
            return new Result(Kind.REJECTED_DOMAIN, state.negotiated(), "studio port not wired");
        }
        try {
            studioPort.handleLegacy(playerUuid, action);
            return new Result(Kind.DISPATCHED_LEGACY, state.negotiated(), "action=" + action.action());
        } catch (OrderRejectedException ex) {
            sendError(state, playerUuid, action.requestId(), ex.errorCode(), ex.detail());
            return new Result(Kind.REJECTED_DOMAIN, state.negotiated(),
                    ex.errorCode() + (ex.detail() == null ? "" : ":" + ex.detail()));
        } catch (RuntimeException ex) {
            sendError(state, playerUuid, action.requestId(), CustomBlockErrorCode.INTERNAL_ERROR, null);
            return new Result(Kind.REJECTED_DOMAIN, state.negotiated(), String.valueOf(ex.getMessage()));
        }
    }

    private Result resyncResult(
            ConnectionState state, String playerUuid, String requestId,
            ChunkSyncManager.ResyncOutcome outcome) {
        sendChunkFrames(playerUuid, outcome.frames());
        return switch (outcome.kind()) {
            case SUSPENDED_CAPABILITY_REQUIRED -> {
                sendError(state, playerUuid, requestId, CustomBlockErrorCode.WIRE_RESYNC_REQUIRED,
                        StudioErrorDetail.CAPABILITY_REQUIRED.name());
                yield new Result(Kind.RESYNC_HANDLED, state.negotiated(), "kind=" + outcome.kind());
            }
            case SUSPENDED_UNRECOVERABLE -> {
                sendError(state, playerUuid, requestId, CustomBlockErrorCode.WIRE_RESYNC_REQUIRED,
                        StudioErrorDetail.SYNC_SUSPENDED_UNRECOVERABLE.name());
                yield new Result(Kind.RESYNC_HANDLED, state.negotiated(), "kind=" + outcome.kind());
            }
            case REJECTED_STALE_SUBSCRIPTION, REJECTED_UNKNOWN_SESSION -> {
                sendError(state, playerUuid, requestId, CustomBlockErrorCode.WIRE_RESYNC_REQUIRED, null);
                yield new Result(Kind.RESYNC_HANDLED, state.negotiated(), "kind=" + outcome.kind());
            }
            default -> new Result(Kind.RESYNC_HANDLED, state.negotiated(), "kind=" + outcome.kind());
        };
    }

    /** Encodes and sends chunk frames on their capability-correct channels. */
    public void sendChunkFrames(String playerUuid, List<OutboundFrame> frames) {
        Objects.requireNonNull(frames, "frames");
        for (OutboundFrame frame : frames) {
            if (frame instanceof OutboundFrame.SnapshotPart part) {
                sink.send(playerUuid, BlockWireChannel.CHUNK_S2C,
                        BlockWireMessagesV2.encodeChunkSnapshotPart(part.message()));
            } else if (frame instanceof OutboundFrame.LegacySnapshot snapshot) {
                sink.send(playerUuid, BlockWireChannel.CHUNK_S2C,
                        BlockWireMessages.encodeChunkSnapshot(snapshot.message()));
            } else if (frame instanceof OutboundFrame.ExtendedDelta delta) {
                sink.send(playerUuid, BlockWireChannel.DELTA_S2C,
                        BlockWireMessagesV2.encodeExtendedChunkDelta(delta.message()));
            } else if (frame instanceof OutboundFrame.LegacyDelta delta) {
                sink.send(playerUuid, BlockWireChannel.DELTA_S2C,
                        BlockWireMessages.encodeChunkDelta(delta.message()));
            }
        }
    }

    /**
     * Sends a domain error on the capability-correct surface only:
     * {@code studio_error} requires {@code v1_studio_v2}; otherwise chat.
     * A non-allow-listed detail pairing is dropped to a bare error code.
     */
    public void sendError(
            String playerUuid, String requestId, CustomBlockErrorCode error, String detail) {
        sendError(connections.get(playerUuid), playerUuid, requestId, error, detail);
    }

    private void sendError(
            ConnectionState state, String playerUuid, String requestId,
            CustomBlockErrorCode error, String detail) {
        Set<BlockCapability> negotiated = state == null ? Set.of() : state.negotiated();
        if (BlockCapabilityNegotiation.allowsStudioError(negotiated)) {
            String safeDetail = StudioErrorDetail.isAllowedPair(error, detail) ? detail : null;
            sink.send(playerUuid, BlockWireChannel.STUDIO_S2C,
                    BlockWireMessagesV2.encodeStudioError(
                            new BlockWireMessagesV2.StudioErrorMessage(requestId, error, safeDetail)));
        } else {
            sink.chat(playerUuid, "ブロック操作エラー: " + error.name()
                    + (detail == null ? "" : " (" + detail + ")"));
        }
    }

    /** All connection epochs currently known (diagnostics/tests). */
    public List<Long> connectionEpochs() {
        List<Long> epochs = new ArrayList<>();
        for (ConnectionState state : connections.values()) {
            epochs.add(state.connectionEpoch);
        }
        return List.copyOf(epochs);
    }
}
