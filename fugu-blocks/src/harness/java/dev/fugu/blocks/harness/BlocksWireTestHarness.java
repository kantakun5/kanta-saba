package dev.fugu.blocks.harness;

import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import dev.fugu.contracts.blocks.ChunkSyncAckExpectation;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lane V independent Blocks wire harness (B-233b design 5.2/5.4 + 6.2, N01).
 *
 * <p>Speaks the Blocks side of the wire as an independent client: {@code FBA1
 * client_hello} with the orthogonal capability matrix, receives {@code FBC1
 * chunk_snapshot_part} sequences, and sends the confirmation-point-1 {@code FBA1
 * chunk_sync_ack} bound to the exact {@code (subscriptionEpoch, chunkGen,
 * snapshotSeq, contentVersion)} tuple of the fully applied snapshot — before any
 * delta is applied. Negative controls (head-less parts discarded, stale/old-attempt
 * ACK must not produce an ACTIVE delta) are first-class scenario steps, never
 * optional extras after a PASS.
 *
 * <p>Codec calls go through the real {@code fugu-contracts} types
 * ({@link BlockStudioActionsV2}, {@link BlockWireMessagesV2},
 * {@link ChunkSyncAckExpectation}); this class adds only transport and scenario
 * logic. Transport is length-prefixed frames over a loopback socket or stdio.
 * The harness refuses non-loopback hosts and the shared ports (8787, 28895,
 * slot ports) so it can never be pointed at shared infrastructure by accident.
 * Live Paper wiring (Companion/plugin-message bridge) is a separately approved
 * step; this harness being green offline is not claimed as a live PASS.
 */
public final class BlocksWireTestHarness {

    /** Ack-relevant tuple of one snapshot attempt (design 5.4 confirmation point 1). */
    public record AttemptTuple(long subscriptionEpoch, long chunkGen, long snapshotSeq,
                               long contentVersion) {}

    /** One reassembled snapshot: parts in index order, head first by construction. */
    public record AssembledSnapshot(AttemptTuple tuple, int partCount, long blockCount) {}

    /** Transport of length-prefixed wire payloads. */
    public interface FrameTransport extends AutoCloseable {
        void send(byte[] frame) throws IOException;

        /** @return next frame, or {@code null}/timeout-exception when none arrives in window. */
        byte[] receive(int timeoutMillis) throws IOException;

        @Override void close();
    }

    /** Loopback TCP transport (explicit run port from layer-2 manifest only). */
    public static final class SocketTransport implements FrameTransport {
        private final Socket socket;
        private final DataInputStream in;
        private final DataOutputStream out;

        public SocketTransport(String host, int port) throws IOException {
            if (!"127.0.0.1".equals(host) && !"localhost".equals(host)) {
                throw new IllegalArgumentException("harness transport is loopback-only, refused host: " + host);
            }
            if (port == 8787 || port == 28895 || port == 25565
                    || (port >= 1123 && port <= 1125) || (port >= 25575 && port <= 25577)) {
                throw new IllegalArgumentException("refusing shared/server port: " + port);
            }
            this.socket = new Socket(InetAddress.getByName("127.0.0.1"), port);
            this.socket.setSoTimeout(1000);
            this.in = new DataInputStream(socket.getInputStream());
            this.out = new DataOutputStream(socket.getOutputStream());
        }

        @Override public void send(byte[] frame) throws IOException {
            synchronized (out) {
                out.writeInt(frame.length);
                out.write(frame);
                out.flush();
            }
        }

        @Override public byte[] receive(int timeoutMillis) throws IOException {
            socket.setSoTimeout(Math.max(1, timeoutMillis));
            try {
                int len = in.readInt();
                if (len < 0 || len > 1_048_576) {
                    throw new IOException("frame length out of bounds: " + len);
                }
                byte[] buf = new byte[len];
                in.readFully(buf);
                return buf;
            } catch (SocketTimeoutException timeout) {
                return null;
            }
        }

        @Override public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // close path only
            }
        }
    }

    /** Stdio transport for subprocess bridges (length-prefixed, same framing). */
    public static final class StdioTransport implements FrameTransport {
        private final DataInputStream in;
        private final DataOutputStream out;

        public StdioTransport(InputStream rawIn, OutputStream rawOut) {
            this.in = new DataInputStream(rawIn);
            this.out = new DataOutputStream(rawOut);
        }

        @Override public void send(byte[] frame) throws IOException {
            synchronized (out) {
                out.writeInt(frame.length);
                out.write(frame);
                out.flush();
            }
        }

        @Override public byte[] receive(int timeoutMillis) throws IOException {
            // Stream stdio has no read timeout; callers use it only where a
            // frame is expected. Documented limitation, never silently faked.
            int len = in.readInt();
            if (len < 0 || len > 1_048_576) {
                throw new IOException("frame length out of bounds: " + len);
            }
            byte[] buf = new byte[len];
            in.readFully(buf);
            return buf;
        }

        @Override public void close() {
            // Deliberately does not close System streams.
        }
    }

    @FunctionalInterface
    public interface TransportFactory {
        FrameTransport open() throws IOException;
    }

    private final TransportFactory factory;
    private final List<String> log = new ArrayList<>();
    private int discardedHeadlessParts;
    private int discardedStaleParts;

    public BlocksWireTestHarness(TransportFactory factory) {
        this.factory = factory;
    }

    public List<String> logLines() {
        return List.copyOf(log);
    }

    public int discardedHeadlessParts() {
        return discardedHeadlessParts;
    }

    public int discardedStaleParts() {
        return discardedStaleParts;
    }

    /** Sends {@code client_hello} and returns the negotiated capability set. */
    public Set<BlockCapability> hello(FrameTransport transport, Set<BlockCapability> caps,
                                      String requestId) throws IOException {
        byte[] frame = BlockStudioActionsV2.encode(
                new BlockStudioActionsV2.ClientHelloAction(requestId, caps));
        transport.send(frame);
        byte[] reply = transport.receive(5000);
        if (reply == null) {
            throw new IOException("no server_hello within timeout");
        }
        BlockWireMessagesV2.ServerHelloMessage hello =
                BlockWireMessagesV2.decodeServerHello(reply);
        log.add(String.format(Locale.ROOT, "HARNESS_HELLO caps_requested=%s negotiated=%s epoch=%d",
                caps, hello.negotiatedCaps(), hello.connectionEpoch()));
        return hello.negotiatedCaps();
    }

    /**
     * P1-PREFLIGHT orthogonality probe (design 6.2 engineering 0): each
     * capability combination negotiates only a subset of what was requested,
     * and no {@code FBC1} frame is pushed unsolicited on a fresh connection.
     */
    public boolean runPreflightOrthogonality() throws IOException {
        List<Set<BlockCapability>> combos = List.of(
                EnumSet.allOf(BlockCapability.class),
                EnumSet.of(BlockCapability.V1_BASE),
                EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2),
                EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_TOKEN_GRANT),
                EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_CHUNK_SPLIT));
        boolean ok = true;
        int idx = 0;
        for (Set<BlockCapability> caps : combos) {
            idx++;
            try (FrameTransport transport = factory.open()) {
                Set<BlockCapability> negotiated =
                        hello(transport, caps, "harness-preflight-" + idx);
                if (!caps.containsAll(negotiated)) {
                    log.add("HARNESS_PREFLIGHT_FAIL negotiated-not-subset combo=" + idx);
                    ok = false;
                    continue;
                }
                if (!negotiated.contains(BlockCapability.V1_BASE)) {
                    log.add("HARNESS_PREFLIGHT_FAIL v1_base-missing combo=" + idx);
                    ok = false;
                    continue;
                }
                byte[] stray = transport.receive(300);
                if (stray != null && kindOf(stray).equals("chunk_snapshot_part")) {
                    log.add("HARNESS_PREFLIGHT_FAIL unsolicited-fbc1 combo=" + idx);
                    ok = false;
                    continue;
                }
                log.add("HARNESS_PREFLIGHT_OK combo=" + idx + " negotiated=" + negotiated);
            }
        }
        return ok;
    }

    /**
     * Receives one snapshot attempt. Parts arriving before the head
     * ({@code partIndex == 0}) are discarded and counted; parts of any other
     * attempt tuple are discarded as stale. Returns only a complete,
     * head-first assembly.
     */
    public AssembledSnapshot receiveSnapshot(FrameTransport transport,
                                             Set<BlockCapability> negotiated,
                                             int timeoutMillis) throws IOException {
        Map<Integer, BlockWireMessagesV2.ChunkSnapshotPartMessage> parts = new LinkedHashMap<>();
        AttemptTuple tuple = null;
        int totalParts = -1;
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            byte[] frame = transport.receive(1000);
            if (frame == null) {
                continue;
            }
            if (!kindOf(frame).equals("chunk_snapshot_part")) {
                log.add("HARNESS_UNEXPECTED_FRAME kind=" + kindOf(frame) + " (ignored in snapshot wait)");
                continue;
            }
            BlockWireMessagesV2.ChunkSnapshotPartMessage part =
                    BlockWireMessagesV2.decodeChunkSnapshotPart(frame, negotiated);
            if (part.partIndex() == 0) {
                lastWorldKey = part.worldKey();
                lastChunkX = part.chunkX();
                lastChunkZ = part.chunkZ();
            }
            AttemptTuple here = new AttemptTuple(part.subscriptionEpoch(), part.chunkGen(),
                    part.seq(), part.contentVersion());
            if (tuple == null) {
                tuple = here;
                totalParts = part.totalParts();
            }
            if (!here.equals(tuple)) {
                discardedStaleParts++;
                log.add("HARNESS_DISCARD_STALE_PART tuple=" + here + " current=" + tuple);
                continue;
            }
            if (part.partIndex() != 0 && !parts.containsKey(0)) {
                discardedHeadlessParts++;
                log.add("HARNESS_DISCARD_HEADLESS_PART partIndex=" + part.partIndex());
                continue;
            }
            if (part.totalParts() != totalParts) {
                throw new IOException("totalParts changed mid-attempt: " + totalParts
                        + " -> " + part.totalParts());
            }
            parts.put(part.partIndex(), part);
            if (parts.size() == totalParts) {
                long blocks = parts.values().stream().mapToLong(p -> p.blocks().size()).sum();
                log.add(String.format(Locale.ROOT,
                        "HARNESS_SNAPSHOT_COMPLETE tuple=%s parts=%d blocks=%d",
                        tuple, totalParts, blocks));
                return new AssembledSnapshot(tuple, totalParts, blocks);
            }
        }
        throw new IOException("snapshot incomplete before timeout: parts=" + parts.keySet()
                + " tuple=" + tuple);
    }

    /**
     * Confirmation point 1 (N01): after the full snapshot is applied and before
     * any delta, send {@code chunk_sync_ack} for exactly this attempt.
     *
     * <p>Sending the ACK is never a PASS by itself (patrol P-3). The scenario
     * passes only on real post-acceptance evidence received from the server:
     * a newly issued {@code FBD1 chunk_delta} whose {@code seq} is fresh
     * ({@code > snapshotSeq}) and whose {@code baseContentVersion} is pinned to
     * the ACKed snapshot {@code contentVersion} (the point-2 gate issues such
     * a delta only to an {@code ACTIVE} subscriber whose applied base equals
     * the ACKed image), with matching epoch/gen/world/chunk coordinates.
     *
     * <p>The previous attempt's ACK is always sent first as a mandatory
     * negative control: {@code staleSeq} must be {@code >= 0} (callers obtain
     * {@code snapshotSeq >= 1} via a recovery retry, so
     * {@code staleSeq = snapshotSeq - 1}); {@code staleSeq < 0} fails
     * immediately and never skips the control. Passing it requires explicit
     * server evidence that the stale ACK did not activate the subscriber — a
     * {@code studio_error} rejection bound to the stale request id (the
     * router's {@code WIRE_RESYNC_REQUIRED} reply) or a re-issued snapshot part
     * for the still-current attempt — and no {@code chunk_delta} for this
     * chunk in the window. Mere silence/timeout alone is a FAIL, never proof
     * of non-ACTIVE.
     */
    public boolean runChunkAckScenario(FrameTransport transport,
                                       Set<BlockCapability> negotiated,
                                       AssembledSnapshot snapshot,
                                       long staleSeq,
                                       long highestPreviouslyIssuedSeq) throws IOException {
        // Fail-closed (re-patrol P-3): the stale-ACK negative control is
        // mandatory and must never be skipped. staleSeq < 0 (e.g. a seq-0
        // snapshot with no predecessor attempt to be stale against) fails
        // immediately with an explicit error instead of passing on the
        // correct ACK alone; callers must obtain snapshotSeq >= 1 via a
        // recovery retry so staleSeq = snapshotSeq - 1 >= 0 is always sent
        // and verifyStaleAckRejected is always executed and verified.
        if (staleSeq < 0) {
            log.add("HARNESS_CHUNK_ACK_FAIL stale-seq-negative staleSeq=" + staleSeq
                    + " snapshotSeq=" + snapshot.tuple().snapshotSeq()
                    + " (stale ACK negative control must never be skipped;"
                    + " obtain snapshotSeq>=1 via a recovery retry first)");
            return false;
        }
        if (!negotiated.contains(BlockCapability.V1_CHUNK_SPLIT)) {
            log.add("HARNESS_CHUNK_ACK_FAIL v1_chunk_split not negotiated");
            return false;
        }
        AttemptTuple t = snapshot.tuple();
        if (staleSeq == t.snapshotSeq()) {
            log.add("HARNESS_CHUNK_ACK_FAIL stale-seq-equals-current staleSeq=" + staleSeq
                    + " snapshotSeq=" + t.snapshotSeq()
                    + " (stale ACK negative control requires a strictly previous seq)");
            return false;
        }
        // Self-check with the authoritative expectation evaluator before sending:
        // the correct ACK must ACCEPT, and a stale-seq ACK must not.
        ChunkSyncAckExpectation expectation = ChunkSyncAckExpectation.of(
                t.subscriptionEpoch(), t.chunkGen(), t.snapshotSeq(), t.contentVersion());
        var correctValues = new ChunkSyncAckExpectation.ChunkSyncAckValues(
                t.subscriptionEpoch(), t.chunkGen(), t.snapshotSeq(), t.contentVersion());
        if (expectation.evaluate(correctValues, highestPreviouslyIssuedSeq)
                != ChunkSyncAckExpectation.Decision.ACCEPT) {
            log.add("HARNESS_CHUNK_ACK_FAIL local-expectation-rejects-correct-ack tuple=" + t);
            return false;
        }
        var staleValues = new ChunkSyncAckExpectation.ChunkSyncAckValues(
                t.subscriptionEpoch(), t.chunkGen(), staleSeq, t.contentVersion());
        ChunkSyncAckExpectation.Decision staleDecision =
                expectation.evaluate(staleValues, highestPreviouslyIssuedSeq);
        log.add("HARNESS_STALE_ACK_LOCAL_DECISION decision=" + staleDecision
                + " staleSeq=" + staleSeq);
        if (staleDecision == ChunkSyncAckExpectation.Decision.ACCEPT) {
            log.add("HARNESS_CHUNK_ACK_FAIL negative-control-invalid local-expectation-accepts-stale-ack");
            return false;
        }
        if (!verifyStaleAckRejected(transport, negotiated, t, staleSeq)) {
            return false;
        }
        sendAck(transport, t, t.snapshotSeq(), "harness-chunk-ack");
        log.add("HARNESS_CHUNK_ACK_SENT_POINT1 tuple=" + t + " (send alone is not acceptance)");
        return verifyPostAckDeltaEvidence(transport, negotiated, t);
    }

    /**
     * Negative control: after a stale ACK, requires explicit rejection /
     * current-attempt continuation evidence and no same-chunk delta. Silence
     * (a bare timeout with no delta) does NOT pass: without a rejection frame
     * bound to the stale request id, there is no proof the server stayed out
     * of {@code ACTIVE}.
     */
    private boolean verifyStaleAckRejected(FrameTransport transport,
                                           Set<BlockCapability> negotiated,
                                           AttemptTuple t, long staleSeq) throws IOException {
        String staleRequestId = "harness-stale-ack";
        sendAck(transport, t, staleSeq, staleRequestId);
        boolean rejectionSeen = false;
        boolean continuationSeen = false;
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline) {
            byte[] frame = transport.receive(500);
            if (frame == null) {
                continue;
            }
            String kind = kindOf(frame);
            switch (kind) {
                case "chunk_delta" -> {
                    BlockWireMessagesV2.ExtendedChunkDeltaMessage delta;
                    try {
                        delta = BlockWireMessagesV2.decodeExtendedChunkDelta(frame, negotiated);
                    } catch (RuntimeException undecodable) {
                        log.add("HARNESS_CHUNK_ACK_FAIL stale-ack-produced-undecodable-delta: "
                                + undecodable.getMessage());
                        return false;
                    }
                    if (isSameChunk(delta)) {
                        log.add("HARNESS_CHUNK_ACK_FAIL stale-ack-produced-delta"
                                + " seq=" + delta.seq()
                                + " (server transitioned towards ACTIVE on a stale ACK)");
                        return false;
                    }
                    log.add("HARNESS_IGNORE_OTHER_CHUNK_DELTA_AFTER_STALE_ACK chunk="
                            + delta.worldKey() + ":" + delta.chunkX() + "," + delta.chunkZ());
                }
                case "studio_error" -> {
                    try {
                        var error = BlockWireMessagesV2.decodeStudioError(frame, negotiated);
                        if (staleRequestId.equals(error.requestId())) {
                            rejectionSeen = true;
                            log.add("HARNESS_STALE_ACK_REJECTION_OBSERVED requestId="
                                    + error.requestId() + " error=" + error.error());
                        } else {
                            log.add("HARNESS_IGNORE_STUDIO_ERROR_AFTER_STALE_ACK requestId="
                                    + error.requestId() + " error=" + error.error());
                        }
                    } catch (RuntimeException undecodable) {
                        log.add("HARNESS_IGNORE_UNDECODABLE_STUDIO_ERROR_AFTER_STALE_ACK: "
                                + undecodable.getMessage());
                    }
                }
                case "chunk_snapshot_part" -> {
                    try {
                        var part = BlockWireMessagesV2.decodeChunkSnapshotPart(frame, negotiated);
                        AttemptTuple here = new AttemptTuple(part.subscriptionEpoch(),
                                part.chunkGen(), part.seq(), part.contentVersion());
                        if (here.equals(t)) {
                            continuationSeen = true;
                            log.add("HARNESS_STALE_ACK_CONTINUATION_OBSERVED"
                                    + " current-attempt snapshot part re-issued tuple=" + here);
                        } else {
                            log.add("HARNESS_IGNORE_OTHER_SNAPSHOT_PART_AFTER_STALE_ACK tuple=" + here);
                        }
                    } catch (RuntimeException undecodable) {
                        log.add("HARNESS_IGNORE_UNDECODABLE_SNAPSHOT_PART_AFTER_STALE_ACK: "
                                + undecodable.getMessage());
                    }
                }
                default -> log.add("HARNESS_IGNORE_FRAME_AFTER_STALE_ACK kind=" + kind);
            }
        }
        if (!rejectionSeen && !continuationSeen) {
            log.add("HARNESS_CHUNK_ACK_FAIL stale-ack-no-explicit-rejection-evidence"
                    + " (silence/timeout alone does not prove the server stayed non-ACTIVE)");
            return false;
        }
        log.add("HARNESS_STALE_ACK_NOT_ACCEPTED_OBSERVED rejection=" + rejectionSeen
                + " continuation=" + continuationSeen + " sameChunkDelta=none");
        return true;
    }

    /**
     * Point-1 acceptance evidence: waits for the server to newly issue an
     * {@code FBD1} delta after the correct ACK and strictly binds it to the
     * ACKed attempt ({@code baseContentVersion == snapshot contentVersion},
     * fresh {@code seq > snapshotSeq}, matching epoch/gen/world/chunk). A
     * {@code studio_error} rejecting the correct ACK, a same-chunk delta with
     * mismatched binding, or no delta within the window all FAIL.
     */
    private boolean verifyPostAckDeltaEvidence(FrameTransport transport,
                                               Set<BlockCapability> negotiated,
                                               AttemptTuple t) throws IOException {
        String ackRequestId = "harness-chunk-ack";
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            byte[] frame = transport.receive(500);
            if (frame == null) {
                continue;
            }
            String kind = kindOf(frame);
            switch (kind) {
                case "chunk_delta" -> {
                    BlockWireMessagesV2.ExtendedChunkDeltaMessage delta;
                    try {
                        delta = BlockWireMessagesV2.decodeExtendedChunkDelta(frame, negotiated);
                    } catch (RuntimeException undecodable) {
                        log.add("HARNESS_CHUNK_ACK_FAIL post-ack-undecodable-delta: "
                                + undecodable.getMessage());
                        return false;
                    }
                    if (!isSameChunk(delta)) {
                        log.add("HARNESS_IGNORE_OTHER_CHUNK_DELTA_AFTER_ACK chunk="
                                + delta.worldKey() + ":" + delta.chunkX() + "," + delta.chunkZ());
                        continue;
                    }
                    if (delta.subscriptionEpoch() != t.subscriptionEpoch()
                            || delta.chunkGen() != t.chunkGen()) {
                        log.add("HARNESS_CHUNK_ACK_FAIL post-ack-delta-epoch-gen-mismatch deltaEpoch="
                                + delta.subscriptionEpoch() + " expected=" + t.subscriptionEpoch()
                                + " deltaGen=" + delta.chunkGen() + " expected=" + t.chunkGen());
                        return false;
                    }
                    if (delta.baseContentVersion() != t.contentVersion()) {
                        log.add("HARNESS_CHUNK_ACK_FAIL post-ack-delta-base-mismatch base="
                                + delta.baseContentVersion()
                                + " expected(acked snapshot contentVersion)=" + t.contentVersion());
                        return false;
                    }
                    if (delta.seq() <= t.snapshotSeq()) {
                        log.add("HARNESS_CHUNK_ACK_FAIL post-ack-delta-seq-not-fresh seq="
                                + delta.seq() + " snapshotSeq=" + t.snapshotSeq());
                        return false;
                    }
                    log.add(String.format(Locale.ROOT,
                            "HARNESS_CHUNK_ACK_ACCEPTED_OBSERVED deltaSeq=%d baseContentVersion=%d"
                                    + " contentVersion=%d snapshotSeq=%d ackedContentVersion=%d",
                            delta.seq(), delta.baseContentVersion(), delta.contentVersion(),
                            t.snapshotSeq(), t.contentVersion()));
                    return true;
                }
                case "studio_error" -> {
                    try {
                        var error = BlockWireMessagesV2.decodeStudioError(frame, negotiated);
                        if (ackRequestId.equals(error.requestId())) {
                            log.add("HARNESS_CHUNK_ACK_FAIL server-rejected-correct-ack error="
                                    + error.error());
                            return false;
                        }
                        log.add("HARNESS_IGNORE_STUDIO_ERROR_AFTER_ACK requestId="
                                + error.requestId() + " error=" + error.error());
                    } catch (RuntimeException undecodable) {
                        log.add("HARNESS_IGNORE_UNDECODABLE_STUDIO_ERROR_AFTER_ACK: "
                                + undecodable.getMessage());
                    }
                }
                default -> log.add("HARNESS_IGNORE_FRAME_AFTER_ACK kind=" + kind);
            }
        }
        log.add("HARNESS_CHUNK_ACK_FAIL no-post-ack-delta-evidence within window"
                + " (ACK send alone is not point-1 acceptance)");
        return false;
    }

    private boolean isSameChunk(BlockWireMessagesV2.ExtendedChunkDeltaMessage delta) {
        return delta.worldKey().equals(lastWorldKey)
                && delta.chunkX() == lastChunkX
                && delta.chunkZ() == lastChunkZ;
    }

    private void sendAck(FrameTransport transport, AttemptTuple t, long appliedSeq,
                         String requestId) throws IOException {
        // World/chunk coordinates come from the received parts; the harness
        // re-sends the ACK for the chunk it actually applied. Coordinates are
        // bound in main() via the last snapshot's first part (see below).
        byte[] frame = BlockStudioActionsV2.encode(new BlockStudioActionsV2.ChunkSyncAckAction(
                requestId, lastWorldKey, lastChunkX, lastChunkZ,
                t.subscriptionEpoch(), t.chunkGen(), appliedSeq, t.contentVersion()));
        transport.send(frame);
    }

    // Coordinates of the most recently decoded snapshot head (set in receiveSnapshot).
    private String lastWorldKey = "minecraft:overworld";
    private int lastChunkX;
    private int lastChunkZ;

    static String kindOf(byte[] frame) {
        String text = new String(frame, StandardCharsets.UTF_8);
        int i = text.indexOf("\"kind\"");
        if (i < 0) {
            return "unknown";
        }
        int colon = text.indexOf(':', i);
        int q1 = text.indexOf('"', colon);
        int q2 = q1 < 0 ? -1 : text.indexOf('"', q1 + 1);
        return (q1 >= 0 && q2 > q1) ? text.substring(q1 + 1, q2) : "unknown";
    }

    public static void main(String[] args) throws Exception {
        String scenario = "preflight";
        String host = "127.0.0.1";
        int port = -1;
        String transportKind = "socket";
        boolean ok = true;
        try {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--scenario" -> scenario = args[++i];
                    case "--host" -> host = args[++i];
                    case "--port" -> port = Integer.parseInt(args[++i]);
                    case "--transport" -> transportKind = args[++i];
                    case "--help", "-h" -> {
                        System.out.println("usage: BlocksWireTestHarness "
                                + "[--scenario preflight|chunk-ack] [--transport socket|stdio] "
                                + "[--host 127.0.0.1] [--port N]");
                        return;
                    }
                    default -> throw new IllegalArgumentException("unknown arg: " + args[i]);
                }
            }
        } catch (Exception e) {
            System.err.println("HARNESS_USAGE_FAIL " + e.getMessage());
            System.exit(2);
        }
        TransportFactory factory;
        if (transportKind.equals("stdio")) {
            factory = () -> new StdioTransport(System.in, System.out);
        } else if (transportKind.equals("socket") && port > 0) {
            String h = host;
            int p = port;
            factory = () -> new SocketTransport(h, p);
        } else {
            System.err.println("HARNESS_USAGE_FAIL socket transport requires --port");
            System.exit(2);
            return;
        }
        BlocksWireTestHarness harness = new BlocksWireTestHarness(factory);
        try {
            switch (scenario) {
                case "preflight" -> ok = harness.runPreflightOrthogonality();
                case "chunk-ack" -> {
                    try (FrameTransport transport = factory.open()) {
                        Set<BlockCapability> negotiated = harness.hello(transport,
                                EnumSet.allOf(BlockCapability.class), "harness-chunk-hello");
                        AssembledSnapshot snapshot =
                                harness.receiveSnapshot(transport, negotiated, 30_000);
                        // Recovery retry (re-patrol P-3): a first attempt at
                        // snapshotSeq 0 has no predecessor, so no stale seq
                        // (>= 0) could ever be sent and the mandatory stale-ACK
                        // negative control would be skipped. Request a fresh
                        // recovery attempt (bounded: at most 3 snapshot
                        // attempts in total, mirroring the server recovery
                        // series) until snapshotSeq >= 1, so that
                        // staleSeq = snapshotSeq - 1 >= 0 is always sent and
                        // verifyStaleAckRejected is always executed/verified.
                        int snapshotAttempts = 1;
                        while (snapshot.tuple().snapshotSeq() < 1 && snapshotAttempts < 3) {
                            snapshotAttempts++;
                            AttemptTuple prev = snapshot.tuple();
                            harness.log.add("HARNESS_SNAPSHOT_RECOVERY_RETRY attempt="
                                    + snapshotAttempts + " prevSnapshotSeq=" + prev.snapshotSeq()
                                    + " (snapshotSeq<1 leaves no stale seq;"
                                    + " requesting a fresh recovery attempt with snapshotSeq>=1)");
                            byte[] resync = BlockStudioActionsV2.encode(
                                    new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                                            "harness-recovery-retry-" + snapshotAttempts,
                                            harness.lastWorldKey, harness.lastChunkX,
                                            harness.lastChunkZ, prev.chunkGen(),
                                            prev.subscriptionEpoch(), true,
                                            prev.contentVersion(), null, null));
                            transport.send(resync);
                            snapshot = harness.receiveSnapshot(transport, negotiated, 10_000);
                        }
                        if (snapshot.tuple().snapshotSeq() < 1) {
                            harness.log.add("HARNESS_CHUNK_ACK_FAIL snapshot-seq<1"
                                    + " after-recovery-retry snapshotSeq="
                                    + snapshot.tuple().snapshotSeq()
                                    + " (stale ACK negative control cannot be sent;"
                                    + " refusing to pass without it)");
                            ok = false;
                        } else {
                            long stale = snapshot.tuple().snapshotSeq() - 1;
                            long highestPrev = stale;
                            ok = harness.runChunkAckScenario(transport, negotiated, snapshot,
                                    stale, highestPrev);
                        }
                    }
                }
                default -> {
                    System.err.println("HARNESS_USAGE_FAIL unknown scenario: " + scenario);
                    System.exit(2);
                }
            }
        } catch (Exception e) {
            harness.log.add("HARNESS_SCENARIO_EXCEPTION " + e.getClass().getSimpleName()
                    + ": " + e.getMessage());
            ok = false;
        }
        harness.logLines().forEach(System.out::println);
        System.out.println("HARNESS_RESULT scenario=" + scenario + " verdict=" + (ok ? "PASS" : "FAIL")
                + " discardedHeadless=" + harness.discardedHeadlessParts()
                + " discardedStale=" + harness.discardedStaleParts());
        System.exit(ok ? 0 : 1);
    }
}
