package dev.fugu.blocks.harness.p2client;

import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.BlockWireMessages;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * B-233b P2 lane V independent live wire client (Minecraft 26.2 / protocol 776).
 *
 * <p>Handshake -&gt; Login -&gt; CONFIGURATION (client information, channel
 * registration, FuguCore {@code fugu:hello_s2c} challenge/response, known-packs
 * echo, keepalive/ping/cookie) -&gt; PLAY (channel registration,
 * {@code FBA1 client_hello}, {@code FBS1 server_hello}), then mode-specific
 * behaviour: {@code hold}, {@code n01-legacy} (legacy single chunk snapshots,
 * never ACKs) or {@code n01-split} (head discard, stale/correct ACK, point-2
 * delta, new-generation snapshot, future-report rejection, recovery exhaustion
 * and resubscribe recovery across three connections).
 *
 * <p>Loopback {@code 127.0.0.1} only; shared/reserved ports are refused.
 * Compression packets are an error (threshold -1 is assumed). Ready/report
 * JSON is UTF-8 without BOM via temp file + atomic rename; a report is always
 * attempted, even on failure. No secrets are handled or emitted (token-grant
 * frames are recorded by count/scope only, never by token value).
 */
public final class P2LiveWireClient {

    private static final int PROTOCOL_VERSION = 776;
    private static final int MAX_PACKET_BYTES = 32 * 1024 * 1024;
    private static final int HELLO_MAGIC = 0x46554755;
    private static final String FALLBACK_CONTRACT_ID = "cc-s0-s3-v1";
    private static final String SCHEMA = "b233b-p2-wire-client/v1";
    private static final String MODE_HOLD = "hold";
    private static final String MODE_SPLIT = "n01-split";
    private static final String MODE_LEGACY = "n01-legacy";
    private static final long PHASE_TIMEOUT_MS = 30_000L;
    private static final long SNAPSHOT_STAGE_TIMEOUT_MS = 45_000L;
    private static final long ERROR_WAIT_TIMEOUT_MS = 10_000L;
    private static final long DELTA_WAIT_TIMEOUT_MS = 30_000L;
    private static final long INITIAL_AWAIT_OBSERVE_WINDOW_MS = 5_000L;
    private static final long RECONNECT_GRACE_MS = 5_000L;
    private static final long RECONNECT_DELAY_MS = 700L;
    private static final int MAX_FRAME_RECORDS = 5_000;

    private final String mode;
    private final String host;
    private final int port;
    private final String username;
    private final Path readyFile;
    private final Path releaseFile;
    private final Path reportFile;
    private final long deadlineMs;
    private final long deadlineNanos;

    private final List<String> errors = new ArrayList<>();
    private final List<Conn> connections = new ArrayList<>();
    private boolean readyWritten;
    private boolean releaseSeen;

    private final List<Map<String, Object>> sentActions = new ArrayList<>();
    private final List<Map<String, Object>> studioErrors = new ArrayList<>();
    private final List<Map<String, Object>> receivedFrames = new ArrayList<>();
    private final List<Map<String, Object>> completedSnapshotsReport = new ArrayList<>();
    private final List<Map<String, Object>> legacySnapshotsReport = new ArrayList<>();
    private final List<Map<String, Object>> legacyDeltasReport = new ArrayList<>();
    private final TreeSet<Long> legacyDistinctChunkGens = new TreeSet<>();
    private int receivedSplitFrames;

    // ----- n01-split scenario state -----
    private boolean headlessDiscarded;
    private Long discardedPartIndex;
    private SnapshotTuple headlessAttempt;
    private boolean discardedAttemptPart0FrameObserved;
    private final List<Long> discardedAttemptPartsSeen = new ArrayList<>();
    private final List<Long> discardedAttemptDroppedParts = new ArrayList<>();
    private long discardedAttemptFirstSeenNanos;
    private String targetSelection;
    private SnapshotTuple firstAttempt;
    private String firstResyncRequestId;
    private boolean firstResyncSent;
    private SnapshotTuple freshAttempt;
    private String staleAckRequestId;
    private boolean staleAckSent;
    private boolean staleAckRejected;
    private Map<String, Object> staleAckError;
    private long staleAckSentNanos;
    private String correctAckRequestId;
    private boolean correctAckSent;
    private long correctAckSentNanos;
    private DeltaRecord deltaAfterAckRecord;
    private boolean deltaAfterAckObserved;
    private boolean deltaValidated;
    private boolean deltaBeforeCorrectAckObserved;
    private SnapshotTuple newGenAttempt;
    private boolean newGenSnapshotReceived;
    private String newGenAckRequestId;
    private boolean newGenAckSent;
    private String oldGenResyncRequestId;
    private boolean oldGenResyncSent;
    private SnapshotTuple oldGenRecoveryAttempt;
    private boolean oldGenFreshSeqReceived;
    private String oldGenAckRequestId;
    private boolean oldGenAckSent;
    private long oldGenSendAtNanos;
    private long oldGenAckAtNanos;
    private String futureResyncRequestId;
    private boolean futureResyncSent;
    private boolean futureReportRejected;
    private boolean futureResyncSuspendedObserved;
    private Map<String, Object> futureResyncError;
    private SnapshotTuple reconnect1Attempt;
    private String reconnect1AckRequestId;
    private boolean reconnect1AckSent;
    private final List<String> recoveryResyncRequestIds = new ArrayList<>();
    private final List<SnapshotTuple> recoveryFreshSnapshots = new ArrayList<>();
    private long recoveryFirstSendNanos;
    private long recoveryLastSendNanos;
    private long recoveryWindowElapsedMs = -1L;
    private boolean recoveryExhausted;
    private Map<String, Object> recoverySuspendedError;
    private SnapshotTuple reconnect2Attempt;
    private String reconnect2AckRequestId;
    private boolean reconnect2AckSent;
    private boolean recoveredAfterResubscribe;

    private P2LiveWireClient(String mode, String host, int port, String username,
            Path readyFile, Path releaseFile, Path reportFile, long deadlineMs) {
        this.mode = mode;
        this.host = host;
        this.port = port;
        this.username = username;
        this.readyFile = readyFile;
        this.releaseFile = releaseFile;
        this.reportFile = reportFile;
        this.deadlineMs = deadlineMs;
        this.deadlineNanos = System.nanoTime() + Math.max(0L, deadlineMs) * 1_000_000L;
    }

    public static void main(String[] args) {
        P2LiveWireClient client = null;
        int exit = 1;
        try {
            ParsedArgs parsed = parseArgs(args);
            client = new P2LiveWireClient(parsed.mode(), parsed.host(), parsed.port(),
                    parsed.username(), parsed.readyFile(), parsed.releaseFile(),
                    parsed.reportFile(), parsed.deadlineMs());
            client.runAll();
            exit = client.computeCompleted() ? 0 : 1;
        } catch (Throwable ex) {
            if (client == null) {
                client = lenientClient(args);
            }
            client.addError(ex.getClass().getSimpleName() + ": " + ex.getMessage());
            exit = 1;
        } finally {
            if (client != null) {
                client.closeCurrentQuietly();
                if (!client.readyWritten && client.readyFile != null) {
                    try {
                        client.writeReady();
                    } catch (Throwable ignored) {
                        // Report below still records the failure state.
                    }
                }
                if (client.reportFile != null) {
                    try {
                        client.writeReport(client.computeCompleted() && exit == 0);
                    } catch (Throwable writeEx) {
                        System.err.println("P2LiveWireClient: failed to write report: " + writeEx);
                        exit = 1;
                    }
                }
            }
        }
        System.exit(exit);
    }

    // ------------------------------------------------------------------ modes

    private void runAll() {
        try {
            switch (mode) {
                case MODE_HOLD -> runHoldMode();
                case MODE_LEGACY -> runLegacyMode();
                case MODE_SPLIT -> runSplitMode();
                default -> addError("unknown mode: " + mode);
            }
        } catch (RuntimeException ex) {
            addError(ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    private void runHoldMode() {
        Conn conn = newConnection(EnumSet.allOf(BlockCapability.class), "p2-hold-hello-1");
        if (!connectAndHello(conn)) {
            return;
        }
        holdUntilRelease(conn, "hold");
    }

    private void runLegacyMode() {
        Conn conn = newConnection(EnumSet.of(BlockCapability.V1_BASE), "p2-legacy-hello-1");
        if (!connectAndHello(conn)) {
            return;
        }
        holdUntilRelease(conn, "n01-legacy");
    }

    private void runSplitMode() {
        Conn first = newConnection(EnumSet.allOf(BlockCapability.class), "p2-split-hello-1");
        if (!connectAndHello(first) || !runSplitConnection1(first)) {
            return;
        }
        closeConnection(first);
        if (!sleepBeforeReconnect()) {
            return;
        }
        Conn second = newConnection(EnumSet.allOf(BlockCapability.class), "p2-split-hello-2");
        if (!connectAndHello(second) || !runSplitConnection2(second)) {
            return;
        }
        closeConnection(second);
        if (!sleepBeforeReconnect()) {
            return;
        }
        Conn third = newConnection(EnumSet.allOf(BlockCapability.class), "p2-split-hello-3");
        if (!connectAndHello(third) || !runSplitConnection3(third)) {
            return;
        }
        holdUntilRelease(third, "n01-split-final");
    }

    private boolean sleepBeforeReconnect() {
        long end = System.nanoTime() + RECONNECT_DELAY_MS * 1_000_000L;
        while (System.nanoTime() < end) {
            if (System.nanoTime() > deadlineNanos) {
                addError("timeout: deadline exceeded before reconnect");
                return false;
            }
            sleepQuietly(50L);
        }
        return true;
    }

    /** Holds the PLAY connection (answering keepalive/ping) until release file or deadline. */
    private void holdUntilRelease(Conn conn, String stageDesc) {
        while (true) {
            if (releaseFile != null && Files.exists(releaseFile)) {
                releaseSeen = true;
                return;
            }
            if (System.nanoTime() > deadlineNanos) {
                addError("timeout: deadline exceeded while holding connection (" + stageDesc + ")");
                return;
            }
            if (conn.disconnectReceived || conn.dead) {
                return;
            }
            if (!pollAndHandlePlay(conn, 150L, stageDesc)) {
                return;
            }
        }
    }

    // ------------------------------------------------------------- split flow

    private boolean runSplitConnection1(Conn conn) {
        String stage = "WAIT_FIRST_COMPLETE";
        long stageEntered = System.nanoTime();
        long futureSendAtNanos = 0L;
        while (true) {
            if (conn.disconnectReceived || conn.dead) {
                return false;
            }
            if (!pollAndHandlePlay(conn, 100L, "n01-split conn1 " + stage)) {
                return false;
            }
            long now = System.nanoTime();
            if (now > deadlineNanos) {
                addError("timeout: deadline exceeded during n01-split stage " + stage);
                return false;
            }
            switch (stage) {
                case "WAIT_FIRST_COMPLETE" -> {
                    SnapshotTuple discarded = takeHeadlessAttempt(now);
                    if (discarded != null
                            && now - stageEntered >= INITIAL_AWAIT_OBSERVE_WINDOW_MS * 1_000_000L) {
                        // The first attempt's leading part (partIndex == 0) was
                        // intentionally dropped on receipt and never assembled or
                        // applied. The server-side wire session stays in
                        // AWAITING_RECOVERY_ACK during the observe window so the
                        // probe can prove its point-2 delta withholding on the real
                        // wire subscription before we request a fresh
                        // same-contentVersion recovery.
                        firstAttempt = discarded;
                        targetSelection = "first-headless-discarded";
                        firstResyncRequestId = "p2-n01-resync-basemissing-1";
                        try {
                            sendExtendedResync(conn, firstResyncRequestId, discarded, true,
                                    Long.valueOf(discarded.contentVersion), null, null);
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send baseMissing resync: " + describe(ex));
                            return false;
                        }
                        firstResyncSent = true;
                        stage = "WAIT_FRESH";
                        stageEntered = now;
                    } else if (now - stageEntered > SNAPSHOT_STAGE_TIMEOUT_MS * 1_000_000L) {
                        addError("timeout: no headless chunk_snapshot_part attempt observed within await window");
                        return false;
                    }
                }
                case "WAIT_FRESH" -> {
                    SnapshotTuple fresh = findFreshAttempt(conn);
                    if (fresh != null) {
                        freshAttempt = fresh;
                        staleAckRequestId = "p2-stale-ack-1";
                        try {
                            sendChunkAck(conn, staleAckRequestId, firstAttempt,
                                    firstAttempt.seq, firstAttempt.contentVersion);
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send stale ack: " + describe(ex));
                            return false;
                        }
                        staleAckSent = true;
                        staleAckSentNanos = System.nanoTime();
                        stage = "WAIT_STALE_ACK_ERROR";
                        stageEntered = now;
                    } else if (now - stageEntered > SNAPSHOT_STAGE_TIMEOUT_MS * 1_000_000L) {
                        addError("timeout: no fresh same-contentVersion attempt after baseMissing resync");
                        return false;
                    }
                }
                case "WAIT_STALE_ACK_ERROR" -> {
                    if (hasTargetDeltaSince(conn, staleAckSentNanos)) {
                        deltaBeforeCorrectAckObserved = true;
                        addError("received chunk_delta for target chunk before correct ack (stale ack must not activate)");
                        return false;
                    }
                    Map<String, Object> err = findStudioError(staleAckRequestId);
                    if (err != null) {
                        staleAckError = err;
                        if (!"WIRE_RESYNC_REQUIRED".equals(err.get("error"))) {
                            addError("unexpected stale-ack studio_error: " + err.get("error"));
                            return false;
                        }
                        staleAckRejected = true;
                        correctAckRequestId = "p2-correct-ack-1";
                        try {
                            sendChunkAck(conn, correctAckRequestId, freshAttempt,
                                    freshAttempt.seq, freshAttempt.contentVersion);
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send correct ack: " + describe(ex));
                            return false;
                        }
                        correctAckSent = true;
                        correctAckSentNanos = System.nanoTime();
                        stage = "WAIT_DELTA";
                        stageEntered = now;
                    } else if (now - stageEntered > ERROR_WAIT_TIMEOUT_MS * 1_000_000L) {
                        addError("timeout: no studio_error rejection for stale ack");
                        return false;
                    }
                }
                case "WAIT_DELTA" -> {
                    // Evaluate the FIRST target-chunk delta received after the correct
                    // point-1 ACK. Never skip an invalid earlier delta because a valid
                    // one happens to be buffered in the same poll.
                    DeltaRecord firstAfterAck = null;
                    for (DeltaRecord delta : conn.deltas) {
                        if (!sameTargetChunk(delta) || delta.receivedNanos < correctAckSentNanos) {
                            continue;
                        }
                        if (firstAfterAck == null || delta.receivedNanos < firstAfterAck.receivedNanos) {
                            firstAfterAck = delta;
                        }
                    }
                    if (firstAfterAck != null) {
                        deltaAfterAckRecord = firstAfterAck;
                        deltaAfterAckObserved = true;
                        List<String> reasons = deltaValidationReasons(firstAfterAck, freshAttempt);
                        deltaValidated = reasons.isEmpty();
                        if (!deltaValidated) {
                            addError("post-ack chunk_delta validation failed: "
                                    + String.join("; ", reasons));
                            return false;
                        }
                        stage = "WAIT_NEWGEN";
                        stageEntered = now;
                    } else if (now - stageEntered > DELTA_WAIT_TIMEOUT_MS * 1_000_000L) {
                        addError("timeout: no post-ack chunk_delta received");
                        return false;
                    }
                }
                case "WAIT_NEWGEN" -> {
                    SnapshotTuple nextGen = findNewGenerationAttempt(conn);
                    if (nextGen != null) {
                        newGenAttempt = nextGen;
                        newGenSnapshotReceived = true;
                        newGenAckRequestId = "p2-newgen-ack-1";
                        try {
                            sendChunkAck(conn, newGenAckRequestId, nextGen,
                                    nextGen.seq, nextGen.contentVersion);
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send new-generation ack: " + describe(ex));
                            return false;
                        }
                        newGenAckSent = true;
                        oldGenSendAtNanos = now + 600_000_000L;
                        stage = "WAIT_OLDGEN_SEND";
                        stageEntered = now;
                    } else if (now - stageEntered > SNAPSHOT_STAGE_TIMEOUT_MS * 1_000_000L) {
                        addError("timeout: no new-generation complete snapshot received");
                        return false;
                    }
                }
                case "WAIT_OLDGEN_SEND" -> {
                    if (now >= oldGenSendAtNanos) {
                        // Old-generation report: chunkGen 0 while the shared
                        // generation is already 1. appliedSeq is deliberately
                        // beyond the current-generation lastSentSeq (newGen
                        // seq 0): the old-generation branch must ignore the
                        // seq/version values and branch straight to the
                        // current generation's split full image (fresh seq)
                        // without suspending. If that branch were missing, the
                        // same-generation future-seq rule would suspend instead.
                        oldGenResyncRequestId = "p2-oldgen-resync-1";
                        try {
                            sendExtendedResync(conn, oldGenResyncRequestId, firstAttempt, false,
                                    null, Long.valueOf(newGenAttempt.contentVersion),
                                    Long.valueOf(newGenAttempt.seq + 100L));
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send old-generation resync: " + describe(ex));
                            return false;
                        }
                        oldGenResyncSent = true;
                        stage = "WAIT_OLDGEN_SNAPSHOT";
                        stageEntered = now;
                    }
                }
                case "WAIT_OLDGEN_SNAPSHOT" -> {
                    Map<String, Object> err = findStudioError(oldGenResyncRequestId);
                    if (err != null) {
                        addError("unexpected old-generation resync studio_error: error="
                                + err.get("error") + " detail=" + err.get("detail"));
                        return false;
                    }
                    SnapshotTuple recovered = findOldGenRecoveryAttempt(conn);
                    if (recovered != null) {
                        oldGenRecoveryAttempt = recovered;
                        oldGenFreshSeqReceived = true;
                        oldGenAckAtNanos = now + 700_000_000L;
                        stage = "WAIT_OLDGEN_ACK";
                        stageEntered = now;
                    } else if (now - stageEntered > SNAPSHOT_STAGE_TIMEOUT_MS * 1_000_000L) {
                        addError("timeout: no current-generation recovery snapshot after old-generation resync");
                        return false;
                    }
                }
                case "WAIT_OLDGEN_ACK" -> {
                    if (now >= oldGenAckAtNanos) {
                        oldGenAckRequestId = "p2-oldgen-ack-1";
                        try {
                            sendChunkAck(conn, oldGenAckRequestId, oldGenRecoveryAttempt,
                                    oldGenRecoveryAttempt.seq, oldGenRecoveryAttempt.contentVersion);
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send old-generation recovery ack: " + describe(ex));
                            return false;
                        }
                        oldGenAckSent = true;
                        futureSendAtNanos = now + 1_200_000_000L;
                        stage = "WAIT_FUTURE_SEND";
                        stageEntered = now;
                    }
                }
                case "WAIT_FUTURE_SEND" -> {
                    if (now >= futureSendAtNanos) {
                        futureResyncRequestId = "p2-future-resync-1";
                        try {
                            sendExtendedResync(conn, futureResyncRequestId, newGenAttempt, false,
                                    null, Long.valueOf(newGenAttempt.contentVersion),
                                    Long.valueOf(newGenAttempt.seq + 1000L));
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send future-report resync: " + describe(ex));
                            return false;
                        }
                        futureResyncSent = true;
                        stage = "WAIT_FUTURE_ERROR";
                        stageEntered = now;
                    }
                }
                case "WAIT_FUTURE_ERROR" -> {
                    Map<String, Object> err = findStudioError(futureResyncRequestId);
                    if (err != null) {
                        futureResyncError = err;
                        if ("WIRE_RESYNC_REQUIRED".equals(err.get("error"))
                                && "SYNC_SUSPENDED_UNRECOVERABLE".equals(err.get("detail"))) {
                            futureReportRejected = true;
                            futureResyncSuspendedObserved = true;
                            return true;
                        }
                        addError("unexpected future-report studio_error: error=" + err.get("error")
                                + " detail=" + err.get("detail"));
                        return false;
                    } else if (now - stageEntered > ERROR_WAIT_TIMEOUT_MS * 1_000_000L) {
                        addError("timeout: no SYNC_SUSPENDED_UNRECOVERABLE rejection for future report");
                        return false;
                    }
                }
                default -> {
                    addError("internal unknown split stage: " + stage);
                    return false;
                }
            }
        }
    }

    private boolean runSplitConnection2(Conn conn) {
        String stage = "SELECT_SNAPSHOT";
        long stageEntered = System.nanoTime();
        long nextRecoverySendAtNanos = 0L;
        while (true) {
            if (conn.disconnectReceived || conn.dead) {
                return false;
            }
            if (!pollAndHandlePlay(conn, 100L, "n01-split conn2 " + stage)) {
                return false;
            }
            long now = System.nanoTime();
            if (now > deadlineNanos) {
                addError("timeout: deadline exceeded during reconnect1 stage " + stage);
                return false;
            }
            switch (stage) {
                case "SELECT_SNAPSHOT" -> {
                    SnapshotTuple selected = selectReconnectSnapshot(conn, now);
                    if (selected != null) {
                        reconnect1Attempt = selected;
                        reconnect1AckRequestId = "p2-reconnect1-ack-1";
                        try {
                            sendChunkAck(conn, reconnect1AckRequestId, selected,
                                    selected.seq, selected.contentVersion);
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send reconnect1 ack: " + describe(ex));
                            return false;
                        }
                        reconnect1AckSent = true;
                        nextRecoverySendAtNanos = now + 200_000_000L;
                        stage = "RECOVERY_SENDS";
                        stageEntered = now;
                    } else if (now - stageEntered > SNAPSHOT_STAGE_TIMEOUT_MS * 1_000_000L) {
                        addError("timeout: no complete snapshot on reconnect1");
                        return false;
                    }
                }
                case "RECOVERY_SENDS" -> {
                    Map<String, Object> suspended = findRecoverySuspendedError();
                    if (suspended != null) {
                        recoverySuspendedError = suspended;
                        recoveryExhausted = true;
                        if (recoveryFirstSendNanos > 0L) {
                            long exhaustedAt = System.nanoTime();
                            recoveryWindowElapsedMs =
                                    (exhaustedAt - recoveryFirstSendNanos) / 1_000_000L;
                        }
                        return true;
                    }
                    int sent = recoveryResyncRequestIds.size();
                    if (sent >= 4) {
                        if (now - stageEntered > 20_000L * 1_000_000L) {
                            addError("timeout: recovery exhaustion error not observed after 4 resync requests");
                            return false;
                        }
                    } else if (sent > 0 && recoveryFreshSnapshots.size() < sent) {
                        // Wait for the fresh snapshot produced by the previous
                        // accepted baseMissing recovery attempt before sending the
                        // next request, so the 3-accepted/4th-exhausted series is
                        // driven by observed frames rather than fixed sleeps.
                        if (recoveryLastSendNanos > 0L
                                && now - recoveryLastSendNanos > ERROR_WAIT_TIMEOUT_MS * 1_000_000L) {
                            addError("timeout: no fresh recovery snapshot after resync request #" + sent);
                            return false;
                        }
                    } else if (now >= nextRecoverySendAtNanos) {
                        int next = sent + 1;
                        String requestId = "p2-recovery-resync-" + next;
                        try {
                            sendExtendedResync(conn, requestId, reconnect1Attempt, true,
                                    Long.valueOf(reconnect1Attempt.contentVersion), null, null);
                        } catch (IOException ex) {
                            conn.dead = true;
                            addError("failed to send recovery resync: " + describe(ex));
                            return false;
                        }
                        long sendNanos = System.nanoTime();
                        if (sent == 0) {
                            recoveryFirstSendNanos = sendNanos;
                        }
                        recoveryLastSendNanos = sendNanos;
                        recoveryResyncRequestIds.add(requestId);
                        nextRecoverySendAtNanos = sendNanos + 150_000_000L;
                    }
                }
                default -> {
                    addError("internal unknown reconnect1 stage: " + stage);
                    return false;
                }
            }
        }
    }

    private boolean runSplitConnection3(Conn conn) {
        long stageEntered = System.nanoTime();
        while (true) {
            if (conn.disconnectReceived || conn.dead) {
                return false;
            }
            if (!pollAndHandlePlay(conn, 100L, "n01-split conn3 SELECT_SNAPSHOT")) {
                return false;
            }
            long now = System.nanoTime();
            if (now > deadlineNanos) {
                addError("timeout: deadline exceeded during reconnect2 snapshot selection");
                return false;
            }
            SnapshotTuple selected = selectReconnectSnapshot(conn, now);
            if (selected != null) {
                reconnect2Attempt = selected;
                reconnect2AckRequestId = "p2-reconnect2-ack-1";
                try {
                    sendChunkAck(conn, reconnect2AckRequestId, selected,
                            selected.seq, selected.contentVersion);
                } catch (IOException ex) {
                    conn.dead = true;
                    addError("failed to send reconnect2 ack: " + describe(ex));
                    return false;
                }
                reconnect2AckSent = true;
                recoveredAfterResubscribe = true;
                return true;
            }
            if (now - stageEntered > SNAPSHOT_STAGE_TIMEOUT_MS * 1_000_000L) {
                addError("timeout: no complete snapshot on reconnect2");
                return false;
            }
        }
    }

    // -------------------------------------------------------- snapshot picks

    /**
     * Returns the connection-1 attempt whose leading part was discarded once all
     * of its expected parts have been observed (or after a short grace window if
     * the server never sends the remaining parts). The attempt is never placed
     * in {@code completedSnapshots}.
     */
    private SnapshotTuple takeHeadlessAttempt(long nowNanos) {
        if (headlessAttempt == null) {
            return null;
        }
        boolean allPartsSeen = discardedAttemptPartsSeen.size() >= headlessAttempt.totalParts;
        boolean graceElapsed = discardedAttemptFirstSeenNanos > 0L
                && nowNanos - discardedAttemptFirstSeenNanos > 500_000_000L;
        return (allPartsSeen || graceElapsed) ? headlessAttempt : null;
    }

    /** Reconnect selection: same target chunk first, then non-empty, then grace fallback. */
    private SnapshotTuple selectReconnectSnapshot(Conn conn, long nowNanos) {
        if (firstAttempt != null) {
            for (SnapshotTuple t : conn.completedSnapshots) {
                if (sameChunkCoords(t, firstAttempt)) {
                    return t;
                }
            }
        }
        for (SnapshotTuple t : conn.completedSnapshots) {
            if (t.blockCount > 0) {
                return t;
            }
        }
        if (!conn.completedSnapshots.isEmpty() && conn.firstCompletionNanos > 0
                && nowNanos - conn.firstCompletionNanos > RECONNECT_GRACE_MS * 1_000_000L) {
            return conn.completedSnapshots.get(0);
        }
        return null;
    }

    private SnapshotTuple findFreshAttempt(Conn conn) {
        for (SnapshotTuple t : conn.completedSnapshots) {
            if (sameChunkCoords(t, firstAttempt)
                    && t.subscriptionEpoch == firstAttempt.subscriptionEpoch
                    && t.chunkGen == firstAttempt.chunkGen
                    && t.contentVersion == firstAttempt.contentVersion
                    && t.seq > firstAttempt.seq) {
                return t;
            }
        }
        return null;
    }

    private SnapshotTuple findNewGenerationAttempt(Conn conn) {
        for (SnapshotTuple t : conn.completedSnapshots) {
            if (sameChunkCoords(t, firstAttempt) && t.chunkGen > firstAttempt.chunkGen) {
                return t;
            }
        }
        return null;
    }

    private SnapshotTuple findOldGenRecoveryAttempt(Conn conn) {
        if (firstAttempt == null || newGenAttempt == null) {
            return null;
        }
        for (SnapshotTuple t : conn.completedSnapshots) {
            if (sameChunkCoords(t, firstAttempt)
                    && t.subscriptionEpoch == firstAttempt.subscriptionEpoch
                    && t.chunkGen == newGenAttempt.chunkGen
                    && t.chunkGen > firstAttempt.chunkGen
                    && t.contentVersion == newGenAttempt.contentVersion
                    && t.seq > newGenAttempt.seq) {
                return t;
            }
        }
        return null;
    }

    private boolean hasTargetDeltaSince(Conn conn, long sinceNanos) {
        for (DeltaRecord d : conn.deltas) {
            if (sameTargetChunk(d) && d.receivedNanos >= sinceNanos) {
                return true;
            }
        }
        return false;
    }

    private boolean sameTargetChunk(DeltaRecord d) {
        return firstAttempt != null && d.worldKey.equals(firstAttempt.worldKey)
                && d.chunkX == firstAttempt.chunkX && d.chunkZ == firstAttempt.chunkZ;
    }

    private static boolean sameChunkCoords(SnapshotTuple a, SnapshotTuple b) {
        return a.worldKey.equals(b.worldKey) && a.chunkX == b.chunkX && a.chunkZ == b.chunkZ;
    }

    private static List<String> deltaValidationReasons(DeltaRecord d, SnapshotTuple acked) {
        List<String> reasons = new ArrayList<>();
        if (d.subscriptionEpoch != acked.subscriptionEpoch) {
            reasons.add("subscriptionEpoch=" + d.subscriptionEpoch + " expected=" + acked.subscriptionEpoch);
        }
        if (d.chunkGen != acked.chunkGen) {
            reasons.add("chunkGen=" + d.chunkGen + " expected=" + acked.chunkGen);
        }
        if (d.baseContentVersion != acked.contentVersion) {
            reasons.add("baseContentVersion=" + d.baseContentVersion + " expected=" + acked.contentVersion);
        }
        if (d.seq <= acked.seq) {
            reasons.add("seq=" + d.seq + " must be > acked snapshot seq=" + acked.seq);
        }
        if (d.changeCount <= 0) {
            reasons.add("changes must be non-empty");
        }
        return reasons;
    }

    // --------------------------------------------------------- connect/hello

    private Conn newConnection(Set<BlockCapability> caps, String helloRequestId) {
        Conn conn = new Conn(connections.size() + 1, caps, helloRequestId);
        connections.add(conn);
        return conn;
    }

    private boolean connectAndHello(Conn conn) {
        String phase = "connect";
        try {
            long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
            if (remainingMs <= 0) {
                addError("timeout: deadline exceeded before connect");
                return false;
            }
            conn.socket = new Socket();
            conn.socket.setTcpNoDelay(true);
            conn.socket.connect(new InetSocketAddress(host, port),
                    (int) Math.min(10_000L, Math.max(1L, remainingMs)));
            conn.socket.setSoTimeout(200);
            conn.in = conn.socket.getInputStream();
            conn.out = conn.socket.getOutputStream();
            conn.connected = true;
            sendHandshakeAndLoginHello(conn);

            phase = "login";
            if (!runLoginPhase(conn)) {
                return false;
            }
            phase = "configuration";
            if (!runConfigurationPhase(conn)) {
                return false;
            }
            phase = "play-hello";
            if (!runPlayHelloPhase(conn)) {
                return false;
            }
            if (!readyWritten) {
                writeReady();
            }
            return conn.blocksServerHelloReceived;
        } catch (EOFException ex) {
            conn.dead = true;
            addError("connection closed during " + phase + " phase");
            return false;
        } catch (IOException ex) {
            conn.dead = true;
            addError("io error during " + phase + " phase: " + describe(ex));
            return false;
        } catch (RuntimeException ex) {
            conn.dead = true;
            addError("protocol error during " + phase + " phase: " + describe(ex));
            return false;
        }
    }

    private void sendHandshakeAndLoginHello(Conn conn) throws IOException {
        PacketBuilder handshake = new PacketBuilder();
        handshake.writeVarInt(PROTOCOL_VERSION);
        handshake.writeUtf(host);
        handshake.writeUnsignedShort(port);
        handshake.writeVarInt(2);
        sendPacket(conn, 0, handshake.toBytes());

        UUID offlineUuid = UUID.nameUUIDFromBytes(
                ("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8));
        PacketBuilder hello = new PacketBuilder();
        hello.writeUtf(username);
        hello.writeUuid(offlineUuid);
        sendPacket(conn, 0, hello.toBytes());
    }

    private boolean runLoginPhase(Conn conn) throws IOException {
        long phaseEnd = System.nanoTime() + PHASE_TIMEOUT_MS * 1_000_000L;
        while (!conn.loginFinished) {
            Packet packet = pollPacket(conn, 200L);
            if (packet == null) {
                if (checkPhaseTimeout("login", phaseEnd)) {
                    return false;
                }
                continue;
            }
            Reader reader = new Reader(packet.body);
            switch (packet.id) {
                case 0 -> {
                    String reason = truncate(reader.readUtfOrEmpty());
                    markDisconnect(conn, reason);
                    addError("login disconnect: " + reason);
                    return false;
                }
                case 1 -> {
                    addError("unexpected login hello (online-mode) packet in offline login");
                    return false;
                }
                case 2 -> {
                    conn.loginFinished = true;
                    sendPacket(conn, 3, new byte[0]);
                    conn.configurationEntered = true;
                    sendClientInformation(conn);
                    sendConfigRegister(conn);
                    return true;
                }
                case 3 -> {
                    addError("unexpected compression packet (threshold must be -1)");
                    return false;
                }
                case 4 -> {
                    // custom_query: ignore body.
                }
                case 5 -> {
                    String key = reader.readUtfOrEmpty();
                    PacketBuilder response = new PacketBuilder();
                    response.writeUtf(key);
                    response.writeBoolean(false);
                    sendPacket(conn, 4, response.toBytes());
                }
                default -> {
                    // Unknown login packets are skipped by framing.
                }
            }
        }
        return true;
    }

    private boolean runConfigurationPhase(Conn conn) throws IOException {
        long phaseEnd = System.nanoTime() + PHASE_TIMEOUT_MS * 1_000_000L;
        while (!conn.configurationCompleted) {
            Packet packet = pollPacket(conn, 200L);
            if (packet == null) {
                if (checkPhaseTimeout("configuration", phaseEnd)) {
                    return false;
                }
                continue;
            }
            Reader reader = new Reader(packet.body);
            switch (packet.id) {
                case 0 -> {
                    String key = reader.readUtfOrEmpty();
                    PacketBuilder response = new PacketBuilder();
                    response.writeUtf(key);
                    response.writeBoolean(false);
                    sendPacket(conn, 1, response.toBytes());
                }
                case 1 -> handleConfigCustomPayload(conn, reader);
                case 2 -> {
                    String reason = truncate(reader.readUtfOrEmpty());
                    markDisconnect(conn, reason);
                    addError("configuration disconnect: " + reason);
                    return false;
                }
                case 3 -> {
                    conn.configurationCompleted = true;
                    sendPacket(conn, 3, new byte[0]);
                    sendPlayRegister(conn);
                    return true;
                }
                case 4 -> {
                    long value = reader.readLong();
                    PacketBuilder reply = new PacketBuilder();
                    reply.writeLong(value);
                    sendPacket(conn, 4, reply.toBytes());
                }
                case 5 -> {
                    int value = reader.readInt();
                    PacketBuilder reply = new PacketBuilder();
                    reply.writeInt(value);
                    sendPacket(conn, 5, reply.toBytes());
                }
                case 11 -> addError("unexpected transfer packet in configuration phase");
                case 14 -> sendPacket(conn, 7, packet.body);
                case 19 -> {
                    try {
                        sendPacket(conn, 9, new byte[0]);
                    } catch (IOException ignored) {
                        // Best effort only.
                    }
                }
                default -> {
                    // registry_data, resource-pack, cookies, tags, etc.: ignore body.
                }
            }
        }
        return true;
    }

    private boolean runPlayHelloPhase(Conn conn) throws IOException {
        long phaseEnd = System.nanoTime() + PHASE_TIMEOUT_MS * 1_000_000L;
        while (!conn.blocksServerHelloReceived) {
            if (conn.disconnectReceived) {
                return false;
            }
            Packet packet = pollPacket(conn, 200L);
            if (packet == null) {
                if (checkPhaseTimeout("play", phaseEnd)) {
                    return false;
                }
                continue;
            }
            handlePlayPacket(conn, packet);
        }
        return true;
    }

    private boolean checkPhaseTimeout(String phase, long phaseEndNanos) {
        long now = System.nanoTime();
        if (now > deadlineNanos) {
            addError("timeout: deadline exceeded during " + phase + " phase");
            return true;
        }
        if (now > phaseEndNanos) {
            addError("timeout: " + phase + " phase exceeded " + (PHASE_TIMEOUT_MS / 1000L) + "s");
            return true;
        }
        return false;
    }

    private void sendClientInformation(Conn conn) throws IOException {
        PacketBuilder info = new PacketBuilder();
        info.writeUtf("en_us");
        info.writeByte(2);
        info.writeVarInt(0);
        info.writeBoolean(true);
        info.writeByte(0);
        info.writeVarInt(1);
        info.writeBoolean(false);
        info.writeBoolean(false);
        info.writeVarInt(0);
        sendPacket(conn, 0, info.toBytes());
    }

    private void sendConfigRegister(Conn conn) throws IOException {
        String[] channels = {
                "fugu:hello_s2c", "fugu:block_studio_s2c", "fugu:block_meta_s2c",
                "fugu:block_chunk_s2c", "fugu:block_delta_s2c"
        };
        sendRegister(conn, 2, channels);
    }

    private void sendPlayRegister(Conn conn) throws IOException {
        String[] channels = {
                "fugu:block_studio_s2c", "fugu:block_meta_s2c",
                "fugu:block_chunk_s2c", "fugu:block_delta_s2c"
        };
        sendRegister(conn, 22, channels);
    }

    private void sendRegister(Conn conn, int packetId, String[] channels) throws IOException {
        StringBuilder joined = new StringBuilder();
        for (String channel : channels) {
            joined.append(channel).append('\0');
        }
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("minecraft:register");
        payload.writeRaw(joined.toString().getBytes(StandardCharsets.UTF_8));
        sendPacket(conn, packetId, payload.toBytes());
        for (String channel : channels) {
            if (!conn.channelsRegistered.contains(channel)) {
                conn.channelsRegistered.add(channel);
            }
        }
    }

    private void handleConfigCustomPayload(Conn conn, Reader reader) throws IOException {
        String channel = reader.readUtfOrEmpty();
        byte[] raw = reader.remainingBytes();
        if (!"fugu:hello_s2c".equals(channel)) {
            return;
        }
        try {
            decodeHelloS2c(conn, raw);
            conn.helloChallengeReceived = true;
            sendHelloC2s(conn);
        } catch (Exception ex) {
            addError("failed to process fugu:hello_s2c challenge: " + describe(ex));
        }
    }

    private void decodeHelloS2c(Conn conn, byte[] raw) {
        ByteBuffer buffer = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN);
        int magic = buffer.getInt();
        if (magic != HELLO_MAGIC) {
            throw new IllegalArgumentException("bad hello magic: " + Integer.toHexString(magic));
        }
        short wireId = buffer.getShort();
        if (wireId != 2) {
            throw new IllegalArgumentException("expected hello_s2c wireId 2, got " + wireId);
        }
        short version = buffer.getShort();
        if (version != 1) {
            throw new IllegalArgumentException("unsupported hello protocol version: " + version);
        }
        conn.challengeProtocolMin = Short.toUnsignedInt(buffer.getShort());
        conn.challengeProtocolMax = Short.toUnsignedInt(buffer.getShort());
        readStringList(buffer);
        conn.challengeContractId = readBeString(buffer);
        conn.challengeNonce = buffer.getLong();
        buffer.getInt();
        readBeString(buffer);
    }

    private void sendHelloC2s(Conn conn) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(1024).order(ByteOrder.BIG_ENDIAN);
        buffer.putInt(HELLO_MAGIC);
        buffer.putShort((short) 1);
        buffer.putShort((short) 1);
        buffer.putShort((short) conn.challengeProtocolMin);
        buffer.putShort((short) conn.challengeProtocolMax);
        writeBeString(buffer, "0.1.0");
        writeBeStringList(buffer, List.of("hud"));
        writeBeString(buffer, conn.challengeContractId != null && !conn.challengeContractId.isBlank()
                ? conn.challengeContractId : FALLBACK_CONTRACT_ID);
        buffer.putLong(conn.challengeNonce);
        buffer.flip();
        byte[] data = new byte[buffer.remaining()];
        buffer.get(data);
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("fugu:hello_c2s");
        payload.writeRaw(data);
        sendPacket(conn, 2, payload.toBytes());
        conn.helloSent = true;
        conn.helloMode = "configuration-challenge-response";
    }

    // ------------------------------------------------------------- PLAY phase

    /** @return false when the connection died (an error has been recorded). */
    private boolean pollAndHandlePlay(Conn conn, long waitMs, String stageDesc) {
        try {
            Packet packet = pollPacket(conn, waitMs);
            if (packet != null) {
                handlePlayPacket(conn, packet);
            }
            return !conn.dead;
        } catch (EOFException ex) {
            conn.dead = true;
            addError("connection closed during " + stageDesc);
            return false;
        } catch (IOException ex) {
            conn.dead = true;
            addError("io error during " + stageDesc + ": " + describe(ex));
            return false;
        } catch (RuntimeException ex) {
            conn.dead = true;
            addError("protocol error during " + stageDesc + ": " + describe(ex));
            return false;
        }
    }

    private void handlePlayPacket(Conn conn, Packet packet) throws IOException {
        Reader reader = new Reader(packet.body);
        switch (packet.id) {
            case 21 -> {
                String key = reader.readUtfOrEmpty();
                PacketBuilder response = new PacketBuilder();
                response.writeUtf(key);
                response.writeBoolean(false);
                sendPacket(conn, 21, response.toBytes());
            }
            case 24 -> handlePlayCustomPayload(conn, reader);
            case 32 -> {
                String reason = truncate(reader.readUtfOrEmpty());
                markDisconnect(conn, reason);
                addError("play disconnect: " + reason);
            }
            case 44 -> {
                long value = reader.readLong();
                PacketBuilder reply = new PacketBuilder();
                reply.writeLong(value);
                sendPacket(conn, 28, reply.toBytes());
            }
            case 61 -> {
                int value = reader.readInt();
                PacketBuilder reply = new PacketBuilder();
                reply.writeInt(value);
                sendPacket(conn, 45, reply.toBytes());
            }
            case 49 -> {
                if (!conn.playEntered) {
                    conn.playEntered = true;
                    sendBlocksClientHello(conn);
                }
            }
            default -> {
                // All other PLAY clientbound packets are framed/skipped.
            }
        }
    }

    private void handlePlayCustomPayload(Conn conn, Reader reader) throws IOException {
        String channel = reader.readUtfOrEmpty();
        byte[] raw = reader.remainingBytes();
        switch (channel) {
            case "fugu:block_studio_s2c" -> handleStudioFrame(conn, raw);
            case "fugu:block_chunk_s2c" -> handleChunkFrame(conn, raw);
            case "fugu:block_delta_s2c" -> handleDeltaFrame(conn, raw);
            case "fugu:block_meta_s2c" -> handleMetaFrame(conn, raw);
            default -> addFrameRecord(conn, entry(
                    "channel", channel, "byteLength", Long.valueOf(raw.length)));
        }
    }

    private void handleStudioFrame(Conn conn, byte[] raw) {
        if (!conn.blocksServerHelloReceived) {
            try {
                BlockWireMessagesV2.ServerHelloMessage message =
                        BlockWireMessagesV2.decodeServerHello(raw);
                applyServerHello(conn, message);
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_studio_s2c",
                        "kind", BlockWireMessagesV2.KIND_SERVER_HELLO,
                        "requestId", message.requestId(),
                        "connectionEpoch", Long.valueOf(message.connectionEpoch()),
                        "negotiatedCaps", sortedWireNames(message.negotiatedCaps()),
                        "byteLength", Long.valueOf(raw.length)));
            } catch (Exception ex) {
                addError("failed to decode blocks server_hello: " + describe(ex));
            }
            return;
        }
        String peek = peekKind(raw);
        try {
            Object decoded = BlockWireMessagesV2.decodeStudioFrameV2(raw, conn.negotiatedCapsSet);
            if (decoded instanceof BlockWireMessagesV2.StudioErrorMessage error) {
                Map<String, Object> err = entry(
                        "connectionIndex", Long.valueOf(conn.index),
                        "requestId", error.requestId(),
                        "error", error.error().name(),
                        "detail", error.detail());
                studioErrors.add(err);
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_studio_s2c", "kind", "studio_error",
                        "requestId", error.requestId(), "error", error.error().name(),
                        "detail", error.detail(), "byteLength", Long.valueOf(raw.length)));
            } else if (decoded instanceof BlockWireMessagesV2.ServerHelloMessage hello) {
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_studio_s2c", "kind", "server_hello",
                        "requestId", hello.requestId(),
                        "connectionEpoch", Long.valueOf(hello.connectionEpoch()),
                        "negotiatedCaps", sortedWireNames(hello.negotiatedCaps()),
                        "byteLength", Long.valueOf(raw.length)));
            } else if (decoded instanceof BlockWireMessagesV2.DraftStateMessage state) {
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_studio_s2c", "kind", "draft_state",
                        "requestId", state.requestId(), "draftId", state.draftId(),
                        "byteLength", Long.valueOf(raw.length)));
            } else if (decoded instanceof BlockWireMessagesV2.OrderQuoteMessage quote) {
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_studio_s2c", "kind", "order_quote",
                        "requestId", quote.requestId(), "quoteId", quote.quoteId(),
                        "amountMinor", Long.valueOf(quote.amountMinor()),
                        "byteLength", Long.valueOf(raw.length)));
            } else if (decoded instanceof BlockWireMessagesV2.OrderResultMessage result) {
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_studio_s2c", "kind", "order_result",
                        "requestId", result.requestId(), "orderId", result.orderId(),
                        "quoteId", result.quoteId(), "byteLength", Long.valueOf(raw.length)));
            } else if (decoded instanceof BlockWireMessagesV2.ScriptValidationMessage validation) {
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_studio_s2c", "kind", "script_validation",
                        "requestId", validation.requestId(), "draftId", validation.draftId(),
                        "valid", Boolean.valueOf(validation.valid()),
                        "byteLength", Long.valueOf(raw.length)));
            } else {
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_studio_s2c", "kind", peek,
                        "byteLength", Long.valueOf(raw.length)));
            }
        } catch (Exception ex) {
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_studio_s2c", "kind", peek,
                    "decodeError", describe(ex), "byteLength", Long.valueOf(raw.length)));
            if ("studio_error".equals(peek)) {
                addError("failed to decode studio_error frame: " + describe(ex));
            }
        }
    }

    private void applyServerHello(Conn conn, BlockWireMessagesV2.ServerHelloMessage message) {
        List<String> caps = sortedWireNames(message.negotiatedCaps());
        conn.negotiatedCapsList.clear();
        conn.negotiatedCapsList.addAll(caps);
        conn.negotiatedCapsSet = message.negotiatedCaps();
        conn.connectionEpoch = Long.valueOf(message.connectionEpoch());
        conn.blocksServerHelloAction = BlockWireMessagesV2.KIND_SERVER_HELLO;
        conn.blocksServerHelloReceived = true;
    }

    private void handleChunkFrame(Conn conn, byte[] raw) {
        if (MODE_LEGACY.equals(mode)) {
            handleLegacyChunkFrame(conn, raw);
            return;
        }
        if (conn.negotiatedCapsSet.contains(BlockCapability.V1_CHUNK_SPLIT)) {
            handleSplitPartFrame(conn, raw);
            return;
        }
        if (MODE_SPLIT.equals(mode)) {
            addError("chunk frame received but v1_chunk_split was not negotiated");
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_chunk_s2c", "kind", peekKind(raw),
                    "byteLength", Long.valueOf(raw.length)));
            return;
        }
        // Hold without split: legacy single snapshots are recorded, not acted on.
        try {
            BlockWireMessages.ChunkSnapshotMessage msg = BlockWireMessages.decodeChunkSnapshot(raw);
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_chunk_s2c", "kind", "chunk_snapshot",
                    "worldKey", msg.worldKey(), "chunkX", Long.valueOf(msg.chunkX()),
                    "chunkZ", Long.valueOf(msg.chunkZ()), "chunkGen", Long.valueOf(msg.chunkGen()),
                    "seq", Long.valueOf(msg.seq()), "fullReset", Boolean.valueOf(msg.fullReset()),
                    "blockCount", Long.valueOf(msg.blocks().size()),
                    "byteLength", Long.valueOf(raw.length)));
        } catch (Exception ex) {
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_chunk_s2c", "kind", peekKind(raw),
                    "decodeError", describe(ex), "byteLength", Long.valueOf(raw.length)));
        }
    }

    private void handleLegacyChunkFrame(Conn conn, byte[] raw) {
        try {
            BlockWireMessages.ChunkSnapshotMessage msg = BlockWireMessages.decodeChunkSnapshot(raw);
            legacyDistinctChunkGens.add(Long.valueOf(msg.chunkGen()));
            Map<String, Object> rec = entry(
                    "connectionIndex", Long.valueOf(conn.index),
                    "worldKey", msg.worldKey(),
                    "chunkX", Long.valueOf(msg.chunkX()), "chunkZ", Long.valueOf(msg.chunkZ()),
                    "chunkGen", Long.valueOf(msg.chunkGen()), "seq", Long.valueOf(msg.seq()),
                    "fullReset", Boolean.valueOf(msg.fullReset()),
                    "blockCount", Long.valueOf(msg.blocks().size()),
                    "paletteCount", Long.valueOf(msg.palette().size()));
            legacySnapshotsReport.add(rec);
            Map<String, Object> frame = new LinkedHashMap<>(rec);
            frame.put("channel", "fugu:block_chunk_s2c");
            frame.put("kind", "chunk_snapshot");
            frame.put("byteLength", Long.valueOf(raw.length));
            addFrameRecord(conn, frame);
        } catch (Exception ex) {
            String kind = peekKind(raw);
            if ("chunk_snapshot_part".equals(kind)) {
                receivedSplitFrames++;
                addError("legacy connection received split chunk_snapshot_part frame");
            } else {
                addError("failed to decode legacy chunk_snapshot: " + describe(ex));
            }
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_chunk_s2c", "kind", kind,
                    "decodeError", describe(ex), "byteLength", Long.valueOf(raw.length)));
        }
    }

    private void handleSplitPartFrame(Conn conn, byte[] raw) {
        BlockWireMessagesV2.ChunkSnapshotPartMessage part;
        try {
            part = BlockWireMessagesV2.decodeChunkSnapshotPart(raw, conn.negotiatedCapsSet);
        } catch (Exception ex) {
            addError("failed to decode chunk_snapshot_part: " + describe(ex));
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_chunk_s2c", "kind", peekKind(raw),
                    "decodeError", describe(ex), "byteLength", Long.valueOf(raw.length)));
            return;
        }
        addFrameRecord(conn, entry(
                "channel", "fugu:block_chunk_s2c", "kind", "chunk_snapshot_part",
                "worldKey", part.worldKey(),
                "chunkX", Long.valueOf(part.chunkX()), "chunkZ", Long.valueOf(part.chunkZ()),
                "chunkGen", Long.valueOf(part.chunkGen()), "seq", Long.valueOf(part.seq()),
                "contentVersion", Long.valueOf(part.contentVersion()),
                "subscriptionEpoch", Long.valueOf(part.subscriptionEpoch()),
                "fullReset", Boolean.valueOf(part.fullReset()),
                "partIndex", Long.valueOf(part.partIndex()),
                "totalParts", Long.valueOf(part.totalParts()),
                "blockCount", Long.valueOf(part.blocks().size()),
                "byteLength", Long.valueOf(raw.length)));
        // Connection 1, before the baseMissing resync: treat the first chunk
        // snapshot attempt as "leading part lost". Part 0 is dropped on receipt
        // (never added to an assembly or applied); every subsequent part of the
        // same attempt is discarded as well.
        if (MODE_SPLIT.equals(mode) && conn.index == 1 && !firstResyncSent) {
            if (headlessAttempt == null) {
                headlessAttempt = new SnapshotTuple(part.worldKey(), part.chunkX(), part.chunkZ(),
                        part.chunkGen(), part.seq(), part.contentVersion(),
                        part.subscriptionEpoch(), part.totalParts(), 0L);
                headlessDiscarded = true;
                discardedPartIndex = Long.valueOf(0L);
                discardedAttemptFirstSeenNanos = System.nanoTime();
                if (part.partIndex() == 0) {
                    discardedAttemptPart0FrameObserved = true;
                }
                recordDiscardedAttemptPart(part.partIndex());
                return;
            }
            if (sameAttemptIdentity(headlessAttempt, part)) {
                recordDiscardedAttemptPart(part.partIndex());
                return;
            }
        }
        String key = assemblyKey(part.worldKey(), part.chunkX(), part.chunkZ(),
                part.subscriptionEpoch(), part.chunkGen(), part.seq(), part.contentVersion());
        Assembly assembly = conn.assemblies.computeIfAbsent(key, k -> new Assembly(part));
        if (assembly.totalParts < 0) {
            assembly.totalParts = part.totalParts();
        } else if (assembly.totalParts != part.totalParts()) {
            addError("chunk_snapshot_part totalParts changed mid-attempt");
            return;
        }
        assembly.partBlockCounts.put(Integer.valueOf(part.partIndex()),
                Integer.valueOf(part.blocks().size()));
        if (!assembly.completedRecorded && assembly.partBlockCounts.size() == assembly.totalParts
                && containsAllParts(assembly)) {
            assembly.completedRecorded = true;
            long blocks = 0L;
            for (int count : assembly.partBlockCounts.values()) {
                blocks += count;
            }
            SnapshotTuple tuple = new SnapshotTuple(part.worldKey(), part.chunkX(), part.chunkZ(),
                    part.chunkGen(), part.seq(), part.contentVersion(), part.subscriptionEpoch(),
                    assembly.totalParts, blocks);
            conn.completedSnapshots.add(tuple);
            if (conn.firstCompletionNanos == 0L) {
                conn.firstCompletionNanos = System.nanoTime();
            }
            completedSnapshotsReport.add(tuple.toEntry(conn.index));
            if (MODE_SPLIT.equals(mode) && conn.index == 2 && reconnect1Attempt != null
                    && sameChunkCoords(tuple, reconnect1Attempt)
                    && tuple.subscriptionEpoch == reconnect1Attempt.subscriptionEpoch
                    && tuple.chunkGen == reconnect1Attempt.chunkGen
                    && tuple.contentVersion == reconnect1Attempt.contentVersion
                    && tuple.seq > reconnect1Attempt.seq) {
                boolean seen = false;
                for (SnapshotTuple prior : recoveryFreshSnapshots) {
                    if (prior.seq == tuple.seq) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    recoveryFreshSnapshots.add(tuple);
                }
            }
        }
    }

    private void handleDeltaFrame(Conn conn, byte[] raw) {
        if (MODE_LEGACY.equals(mode)) {
            handleLegacyDeltaFrame(conn, raw);
            return;
        }
        if (conn.negotiatedCapsSet.contains(BlockCapability.V1_CHUNK_SPLIT)) {
            try {
                BlockWireMessagesV2.ExtendedChunkDeltaMessage delta =
                        BlockWireMessagesV2.decodeExtendedChunkDelta(raw, conn.negotiatedCapsSet);
                DeltaRecord rec = new DeltaRecord(delta.worldKey(), delta.chunkX(), delta.chunkZ(),
                        delta.chunkGen(), delta.seq(), delta.subscriptionEpoch(),
                        delta.baseContentVersion(), delta.contentVersion(),
                        delta.changes().size(), System.nanoTime());
                conn.deltas.add(rec);
                List<Map<String, Object>> changeDetails = new ArrayList<>();
                for (BlockWireMessages.DeltaEntry c : delta.changes()) {
                    changeDetails.add(entry(
                            "x", Long.valueOf(c.x()), "y", Long.valueOf(c.y()),
                            "z", Long.valueOf(c.z()), "blockDefId", c.blockDefId(),
                            "revision", Long.valueOf(c.revision()),
                            "stateIndex", Long.valueOf(c.stateIndex())));
                }
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_delta_s2c", "kind", "chunk_delta",
                        "worldKey", delta.worldKey(),
                        "chunkX", Long.valueOf(delta.chunkX()), "chunkZ", Long.valueOf(delta.chunkZ()),
                        "chunkGen", Long.valueOf(delta.chunkGen()), "seq", Long.valueOf(delta.seq()),
                        "subscriptionEpoch", Long.valueOf(delta.subscriptionEpoch()),
                        "baseContentVersion", Long.valueOf(delta.baseContentVersion()),
                        "contentVersion", Long.valueOf(delta.contentVersion()),
                        "changeCount", Long.valueOf(delta.changes().size()),
                        "changes", changeDetails,
                        "byteLength", Long.valueOf(raw.length)));
            } catch (Exception ex) {
                if (MODE_SPLIT.equals(mode)) {
                    addError("failed to decode extended chunk_delta: " + describe(ex));
                }
                addFrameRecord(conn, entry(
                        "channel", "fugu:block_delta_s2c", "kind", peekKind(raw),
                        "decodeError", describe(ex), "byteLength", Long.valueOf(raw.length)));
            }
            return;
        }
        // Legacy delta on a non-split connection: record only.
        try {
            BlockWireMessages.ChunkDeltaMessage delta = BlockWireMessages.decodeChunkDelta(raw);
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_delta_s2c", "kind", "chunk_delta",
                    "worldKey", delta.worldKey(),
                    "chunkX", Long.valueOf(delta.chunkX()), "chunkZ", Long.valueOf(delta.chunkZ()),
                    "chunkGen", Long.valueOf(delta.chunkGen()), "seq", Long.valueOf(delta.seq()),
                    "changeCount", Long.valueOf(delta.changes().size()),
                    "byteLength", Long.valueOf(raw.length)));
        } catch (Exception ex) {
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_delta_s2c", "kind", peekKind(raw),
                    "decodeError", describe(ex), "byteLength", Long.valueOf(raw.length)));
        }
    }

    private void handleLegacyDeltaFrame(Conn conn, byte[] raw) {
        try {
            BlockWireMessages.ChunkDeltaMessage delta = BlockWireMessages.decodeChunkDelta(raw);
            legacyDeltasReport.add(entry(
                    "connectionIndex", Long.valueOf(conn.index),
                    "worldKey", delta.worldKey(),
                    "chunkX", Long.valueOf(delta.chunkX()), "chunkZ", Long.valueOf(delta.chunkZ()),
                    "chunkGen", Long.valueOf(delta.chunkGen()), "seq", Long.valueOf(delta.seq()),
                    "changeCount", Long.valueOf(delta.changes().size())));
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_delta_s2c", "kind", "chunk_delta",
                    "worldKey", delta.worldKey(),
                    "chunkX", Long.valueOf(delta.chunkX()), "chunkZ", Long.valueOf(delta.chunkZ()),
                    "chunkGen", Long.valueOf(delta.chunkGen()), "seq", Long.valueOf(delta.seq()),
                    "changeCount", Long.valueOf(delta.changes().size()),
                    "byteLength", Long.valueOf(raw.length)));
        } catch (Exception ex) {
            String text = new String(raw, StandardCharsets.UTF_8);
            if (text.contains("baseContentVersion") || text.contains("subscriptionEpoch")) {
                receivedSplitFrames++;
                addError("legacy connection received extended (split) chunk_delta frame");
            } else {
                addError("failed to decode legacy chunk_delta: " + describe(ex));
            }
            addFrameRecord(conn, entry(
                    "channel", "fugu:block_delta_s2c", "kind", peekKind(raw),
                    "decodeError", describe(ex), "byteLength", Long.valueOf(raw.length)));
        }
    }

    private void handleMetaFrame(Conn conn, byte[] raw) {
        String kind = peekKind(raw);
        Map<String, Object> frame = entry(
                "channel", "fugu:block_meta_s2c", "kind", kind,
                "byteLength", Long.valueOf(raw.length));
        if ("token_grant".equals(kind)) {
            try {
                BlockWireMessagesV2.TokenGrantMessage grant =
                        BlockWireMessagesV2.decodeTokenGrant(raw, conn.negotiatedCapsSet);
                List<String> scopes = new ArrayList<>();
                for (BlockWireMessagesV2.TokenGrantEntry g : grant.grants()) {
                    scopes.add(g.scope());
                }
                frame.put("grantCount", Long.valueOf(grant.grants().size()));
                frame.put("scopes", scopes);
            } catch (Exception ex) {
                frame.put("decodeError", describe(ex));
            }
        }
        addFrameRecord(conn, frame);
    }

    // ------------------------------------------------------------ send paths

    private void sendBlocksClientHello(Conn conn) throws IOException {
        sendStudioAction(conn, new BlockStudioActionsV2.ClientHelloAction(
                conn.helloRequestId, conn.requestedCaps));
        conn.blocksClientHelloSent = true;
    }

    private void sendChunkAck(Conn conn, String requestId, SnapshotTuple tuple,
            long appliedSeq, long appliedContentVersion) throws IOException {
        sendStudioAction(conn, new BlockStudioActionsV2.ChunkSyncAckAction(
                requestId, tuple.worldKey, tuple.chunkX, tuple.chunkZ,
                tuple.subscriptionEpoch, tuple.chunkGen, appliedSeq, appliedContentVersion));
    }

    private void sendExtendedResync(Conn conn, String requestId, SnapshotTuple tuple,
            boolean baseMissing, Long hintContentVersion, Long appliedContentVersion,
            Long appliedSeq) throws IOException {
        sendStudioAction(conn, new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                requestId, tuple.worldKey, tuple.chunkX, tuple.chunkZ, tuple.chunkGen,
                tuple.subscriptionEpoch, baseMissing, hintContentVersion,
                appliedContentVersion, appliedSeq));
    }

    private void sendStudioAction(Conn conn, BlockStudioActionsV2.Action action) throws IOException {
        byte[] frame = BlockStudioActionsV2.encode(action);
        PacketBuilder payload = new PacketBuilder();
        payload.writeUtf("fugu:block_studio_c2s");
        payload.writeRaw(frame);
        sendPacket(conn, 22, payload.toBytes());
        sentActions.add(sentActionEntry(conn, action));
    }

    private static Map<String, Object> sentActionEntry(Conn conn, BlockStudioActionsV2.Action action) {
        Map<String, Object> e = entry(
                "connectionIndex", Long.valueOf(conn.index),
                "action", action.action(),
                "requestId", action.requestId());
        if (action instanceof BlockStudioActionsV2.ClientHelloAction hello) {
            e.put("caps", wireNamesInOrder(hello.caps()));
        } else if (action instanceof BlockStudioActionsV2.ChunkSyncAckAction ack) {
            e.put("worldKey", ack.worldKey());
            e.put("chunkX", Long.valueOf(ack.chunkX()));
            e.put("chunkZ", Long.valueOf(ack.chunkZ()));
            e.put("subscriptionEpoch", Long.valueOf(ack.subscriptionEpoch()));
            e.put("chunkGen", Long.valueOf(ack.chunkGen()));
            e.put("appliedSeq", Long.valueOf(ack.appliedSeq()));
            e.put("appliedContentVersion", Long.valueOf(ack.appliedContentVersion()));
        } else if (action instanceof BlockStudioActionsV2.ExtendedRequestChunkResyncAction resync) {
            e.put("worldKey", resync.worldKey());
            e.put("chunkX", Long.valueOf(resync.chunkX()));
            e.put("chunkZ", Long.valueOf(resync.chunkZ()));
            e.put("chunkGen", Long.valueOf(resync.chunkGen()));
            e.put("subscriptionEpoch", Long.valueOf(resync.subscriptionEpoch()));
            e.put("baseMissing", Boolean.valueOf(resync.baseMissing()));
            e.put("hintContentVersion", resync.hintContentVersion());
            e.put("appliedContentVersion", resync.appliedContentVersion());
            e.put("appliedSeq", resync.appliedSeq());
        }
        return e;
    }

    // --------------------------------------------------------------- searches

    private Map<String, Object> findStudioError(String requestId) {
        if (requestId == null) {
            return null;
        }
        for (Map<String, Object> e : studioErrors) {
            if (requestId.equals(e.get("requestId"))) {
                return e;
            }
        }
        return null;
    }

    private Map<String, Object> findRecoverySuspendedError() {
        for (Map<String, Object> e : studioErrors) {
            Object rid = e.get("requestId");
            if (rid != null && recoveryResyncRequestIds.contains(String.valueOf(rid))
                    && "SYNC_SUSPENDED_UNRECOVERABLE".equals(e.get("detail"))) {
                return e;
            }
        }
        return null;
    }

    // -------------------------------------------------------------- completion

    private boolean computeCompleted() {
        if (!errors.isEmpty()) {
            return false;
        }
        return switch (mode) {
            case MODE_HOLD -> helloCompleted(lastConnection(), true)
                    && lastConnection() != null
                    && lastConnection().negotiatedCapsSet.contains(BlockCapability.V1_BASE)
                    && lastConnection().negotiatedCapsSet.contains(BlockCapability.V1_STUDIO_V2)
                    && !lastConnection().disconnectReceived;
            case MODE_LEGACY -> helloCompleted(lastConnection(), false)
                    && lastConnection() != null
                    && lastConnection().negotiatedCapsSet.contains(BlockCapability.V1_BASE)
                    && !lastConnection().negotiatedCapsSet.contains(BlockCapability.V1_CHUNK_SPLIT)
                    && !lastConnection().disconnectReceived
                    && !legacySnapshotsReport.isEmpty()
                    && legacyDistinctChunkGens.size() >= 2
                    && receivedSplitFrames == 0;
            case MODE_SPLIT -> computeSplitCompleted();
            default -> false;
        };
    }

    private boolean helloCompleted(Conn conn, boolean requirePlayRegisterChannel) {
        if (conn == null) {
            return false;
        }
        boolean base = conn.connected && conn.loginFinished && conn.configurationEntered
                && conn.helloChallengeReceived && conn.helloSent
                && "configuration-challenge-response".equals(conn.helloMode)
                && conn.configurationCompleted && conn.playEntered
                && conn.blocksClientHelloSent && conn.blocksServerHelloReceived;
        if (!base) {
            return false;
        }
        return !requirePlayRegisterChannel || conn.channelsRegistered.contains("fugu:hello_s2c");
    }

    private boolean computeSplitCompleted() {
        if (connections.size() != 3) {
            return false;
        }
        for (Conn conn : connections) {
            if (!helloCompleted(conn, true) || conn.disconnectReceived
                    || !conn.negotiatedCapsSet.contains(BlockCapability.V1_BASE)
                    || !conn.negotiatedCapsSet.contains(BlockCapability.V1_STUDIO_V2)
                    || !conn.negotiatedCapsSet.contains(BlockCapability.V1_CHUNK_SPLIT)) {
                return false;
            }
        }
        return headlessDiscarded && discardedPartIndex != null
                && discardedPartIndex.longValue() == 0L
                && discardedAttemptPart0FrameObserved
                && headlessAttempt != null && !discardedAttemptDroppedParts.isEmpty()
                && !completedSnapshotsContain(1, headlessAttempt)
                && firstResyncSent && freshAttempt != null
                && completedSnapshotsContain(1, freshAttempt)
                && staleAckSent && staleAckRejected && correctAckSent
                && deltaAfterAckObserved && deltaValidated && deltaAfterAckRecord != null
                && !deltaBeforeCorrectAckObserved
                && newGenSnapshotReceived && newGenAckSent
                && oldGenResyncSent && oldGenFreshSeqReceived && oldGenRecoveryAttempt != null
                && oldGenAckSent
                && firstAttempt != null && newGenAttempt != null
                && oldGenRecoveryAttempt.subscriptionEpoch == firstAttempt.subscriptionEpoch
                && oldGenRecoveryAttempt.chunkGen == newGenAttempt.chunkGen
                && oldGenRecoveryAttempt.chunkGen > firstAttempt.chunkGen
                && oldGenRecoveryAttempt.contentVersion == newGenAttempt.contentVersion
                && oldGenRecoveryAttempt.seq > newGenAttempt.seq
                && findStudioError(oldGenResyncRequestId) == null
                && futureResyncSent && futureReportRejected && futureResyncSuspendedObserved
                && reconnect1AckSent && recoveryExhausted
                && recoveryResyncRequestIds.size() == 4
                && recoveryFreshSnapshots.size() == 3
                && recoverySuspendedError != null
                && "p2-recovery-resync-4".equals(recoverySuspendedError.get("requestId"))
                && recoveryWindowElapsedMs >= 0L && recoveryWindowElapsedMs <= 10_000L
                && reconnect2AckSent && recoveredAfterResubscribe;
    }

    // ---------------------------------------------------------------- reports

    private void writeReady() throws IOException {
        if (readyFile == null) {
            return;
        }
        Conn conn = lastConnection();
        Map<String, Object> ready = entry(
                "schema", SCHEMA,
                "mode", mode,
                "username", username,
                "connected", Boolean.valueOf(conn != null && conn.connected),
                "loginFinished", Boolean.valueOf(conn != null && conn.loginFinished),
                "configurationEntered", Boolean.valueOf(conn != null && conn.configurationEntered),
                "fuguCoreHelloChallengeReceived", Boolean.valueOf(conn != null && conn.helloChallengeReceived),
                "fuguCoreHelloSent", Boolean.valueOf(conn != null && conn.helloSent),
                "fuguCoreHelloMode", conn != null ? conn.helloMode : null,
                "configurationCompleted", Boolean.valueOf(conn != null && conn.configurationCompleted),
                "playEntered", Boolean.valueOf(conn != null && conn.playEntered),
                "blocksClientHelloSent", Boolean.valueOf(conn != null && conn.blocksClientHelloSent),
                "blocksServerHelloReceived", Boolean.valueOf(conn != null && conn.blocksServerHelloReceived),
                "blocksServerHelloAction", conn != null ? conn.blocksServerHelloAction : null,
                "blocksNegotiatedCaps", conn != null
                        ? new ArrayList<>(conn.negotiatedCapsList) : new ArrayList<String>(),
                "errors", new ArrayList<>(errors));
        writeJsonAtomic(readyFile, ready);
        readyWritten = true;
    }

    private void writeReport(boolean completed) throws IOException {
        if (reportFile == null) {
            return;
        }
        Conn last = lastConnection();
        Map<String, Object> report = entry(
                "schema", SCHEMA,
                "mode", mode,
                "username", username,
                "host", host,
                "port", Long.valueOf(port),
                "protocolVersion", Long.valueOf(PROTOCOL_VERSION),
                "deadlineMs", Long.valueOf(deadlineMs),
                "completed", Boolean.valueOf(completed),
                "connected", Boolean.valueOf(last != null && last.connected),
                "loginFinished", Boolean.valueOf(last != null && last.loginFinished),
                "configurationEntered", Boolean.valueOf(last != null && last.configurationEntered),
                "fuguCoreHelloChallengeReceived", Boolean.valueOf(last != null && last.helloChallengeReceived),
                "fuguCoreHelloSent", Boolean.valueOf(last != null && last.helloSent),
                "fuguCoreHelloMode", last != null ? last.helloMode : null,
                "configurationCompleted", Boolean.valueOf(last != null && last.configurationCompleted),
                "playEntered", Boolean.valueOf(last != null && last.playEntered),
                "blocksClientHelloSent", Boolean.valueOf(last != null && last.blocksClientHelloSent),
                "blocksServerHelloReceived", Boolean.valueOf(last != null && last.blocksServerHelloReceived),
                "blocksServerHelloAction", last != null ? last.blocksServerHelloAction : null,
                "blocksNegotiatedCaps", last != null
                        ? new ArrayList<>(last.negotiatedCapsList) : new ArrayList<String>(),
                "disconnectReceived", Boolean.valueOf(last != null && last.disconnectReceived),
                "disconnectReason", last != null ? last.disconnectReason : null,
                "channelsRegistered", last != null
                        ? new ArrayList<>(last.channelsRegistered) : new ArrayList<String>(),
                "capsRequested", requestedCapsWireNames(),
                "releaseSeen", Boolean.valueOf(releaseSeen),
                "connectionCount", Long.valueOf(connections.size()),
                "helloSuccessCount", Long.valueOf(helloSuccessCount()),
                "connectionEpochs", connectionEpochs(),
                "connections", connectionReports(),
                "errors", new ArrayList<>(errors),
                "sentActions", new ArrayList<>(sentActions),
                "studioErrors", new ArrayList<>(studioErrors),
                "receivedFrames", new ArrayList<>(receivedFrames),
                "completedSnapshots", new ArrayList<>(completedSnapshotsReport),
                "snapshots", new ArrayList<>(legacySnapshotsReport),
                "legacyDeltas", new ArrayList<>(legacyDeltasReport),
                "legacyAckSent", Boolean.FALSE,
                "receivedSplitFrames", Long.valueOf(receivedSplitFrames),
                "distinctChunkGensObserved", new ArrayList<>(legacyDistinctChunkGens),
                "newChunkGenSnapshotObserved", Boolean.valueOf(legacyDistinctChunkGens.size() >= 2),
                "headlessDiscarded", Boolean.valueOf(headlessDiscarded),
                "discardedPartIndex", discardedPartIndex,
                "discardedAttemptApplied", Boolean.FALSE,
                "discardedAttemptPart0FrameObserved", Boolean.valueOf(discardedAttemptPart0FrameObserved),
                "discardedAttemptPartsSeen", new ArrayList<>(discardedAttemptPartsSeen),
                "discardedAttemptDroppedParts", new ArrayList<>(discardedAttemptDroppedParts),
                "discardedAttempt", headlessAttempt == null ? null : entry(
                        "worldKey", headlessAttempt.worldKey,
                        "chunkX", Long.valueOf(headlessAttempt.chunkX),
                        "chunkZ", Long.valueOf(headlessAttempt.chunkZ),
                        "chunkGen", Long.valueOf(headlessAttempt.chunkGen),
                        "seq", Long.valueOf(headlessAttempt.seq),
                        "contentVersion", Long.valueOf(headlessAttempt.contentVersion),
                        "subscriptionEpoch", Long.valueOf(headlessAttempt.subscriptionEpoch),
                        "totalParts", Long.valueOf(headlessAttempt.totalParts),
                        "blockCount", Long.valueOf(headlessAttempt.blockCount),
                        "part0FrameObserved", Boolean.valueOf(discardedAttemptPart0FrameObserved),
                        "partsSeen", new ArrayList<>(discardedAttemptPartsSeen),
                        "droppedPartIndexes", new ArrayList<>(discardedAttemptDroppedParts),
                        "applied", Boolean.FALSE),
                "targetSelection", targetSelection,
                "firstAttemptApplied", Boolean.FALSE,
                "targetChunk", firstAttempt != null ? firstAttempt.chunkEntry() : null,
                "firstAttempt", firstAttempt != null ? firstAttempt.toEntry(1L) : null,
                "firstResyncRequestId", firstResyncRequestId,
                "firstResyncSent", Boolean.valueOf(firstResyncSent),
                "freshAttempt", freshAttempt != null ? freshAttempt.toEntry(1L) : null,
                "sameContentVersionFreshSeqReceived", Boolean.valueOf(freshAttempt != null),
                "staleAckRequestId", staleAckRequestId,
                "staleAckSent", Boolean.valueOf(staleAckSent),
                "staleAckRejected", Boolean.valueOf(staleAckRejected),
                "staleAckError", staleAckError,
                "correctAckRequestId", correctAckRequestId,
                "correctAckSent", Boolean.valueOf(correctAckSent),
                "deltaAfterAck", deltaAfterAckRecord != null
                        ? deltaAfterAckRecord.toEntry(1L, deltaValidated) : null,
                "deltaAfterAckObserved", Boolean.valueOf(deltaAfterAckObserved),
                "deltaValidated", Boolean.valueOf(deltaValidated),
                "deltaBeforeCorrectAckObserved", Boolean.valueOf(deltaBeforeCorrectAckObserved),
                "newGenAttempt", newGenAttempt != null ? newGenAttempt.toEntry(1L) : null,
                "newGenSnapshotReceived", Boolean.valueOf(newGenSnapshotReceived),
                "newGenAckRequestId", newGenAckRequestId,
                "newGenAckSent", Boolean.valueOf(newGenAckSent),
                "oldGenResyncRequestId", oldGenResyncRequestId,
                "oldGenResyncSent", Boolean.valueOf(oldGenResyncSent),
                "oldGenResyncReportedChunkGen",
                firstAttempt == null ? null : Long.valueOf(firstAttempt.chunkGen),
                "oldGenResyncReportedAppliedSeq",
                newGenAttempt == null ? null : Long.valueOf(newGenAttempt.seq + 100L),
                "oldGenResyncBaseMissing", Boolean.FALSE,
                "oldGenResyncReportedAppliedVersion",
                newGenAttempt == null ? null : Long.valueOf(newGenAttempt.contentVersion),
                "oldGenFreshSeqReceived", Boolean.valueOf(oldGenFreshSeqReceived),
                "oldGenRecoveryAttempt",
                oldGenRecoveryAttempt != null ? oldGenRecoveryAttempt.toEntry(1L) : null,
                "oldGenRecoveryGen",
                oldGenRecoveryAttempt == null ? null : Long.valueOf(oldGenRecoveryAttempt.chunkGen),
                "oldGenRecoverySeq",
                oldGenRecoveryAttempt == null ? null : Long.valueOf(oldGenRecoveryAttempt.seq),
                "oldGenAckRequestId", oldGenAckRequestId,
                "oldGenAckSent", Boolean.valueOf(oldGenAckSent),
                "oldGenResyncError", findStudioError(oldGenResyncRequestId),
                "oldGenNoErrorObserved", Boolean.valueOf(oldGenResyncRequestId != null
                        && findStudioError(oldGenResyncRequestId) == null),
                "futureResyncRequestId", futureResyncRequestId,
                "futureResyncSent", Boolean.valueOf(futureResyncSent),
                "futureReportRejected", Boolean.valueOf(futureReportRejected),
                "futureResyncSuspendedObserved", Boolean.valueOf(futureResyncSuspendedObserved),
                "futureSeqResyncRejected", Boolean.valueOf(futureReportRejected),
                "futureResyncError", futureResyncError,
                "reconnect1Attempt", reconnect1Attempt != null ? reconnect1Attempt.toEntry(2L) : null,
                "reconnect1AckRequestId", reconnect1AckRequestId,
                "reconnect1AckSent", Boolean.valueOf(reconnect1AckSent),
                "recoveryResyncRequestIds", new ArrayList<>(recoveryResyncRequestIds),
                "recoveryResyncAttemptCount", Long.valueOf(recoveryResyncRequestIds.size()),
                "recoveryAcceptedAttemptCount", Long.valueOf(recoveryFreshSnapshots.size()),
                "recoveryFreshSnapshotSeqs", recoveryFreshSnapshotSeqs(),
                "recoveryExhausted", Boolean.valueOf(recoveryExhausted),
                "recoverySuspendedError", recoverySuspendedError,
                "recoveryExhaustionRequestId", recoverySuspendedError == null
                        ? null : recoverySuspendedError.get("requestId"),
                "recoveryWindowElapsedMs", Long.valueOf(recoveryWindowElapsedMs),
                "recoveryWindowLimitMs", Long.valueOf(10_000L),
                "reconnect2Attempt", reconnect2Attempt != null ? reconnect2Attempt.toEntry(3L) : null,
                "reconnect2AckRequestId", reconnect2AckRequestId,
                "reconnect2AckSent", Boolean.valueOf(reconnect2AckSent),
                "recoveredAfterResubscribe", Boolean.valueOf(recoveredAfterResubscribe));
        writeJsonAtomic(reportFile, report);
    }

    private List<String> requestedCapsWireNames() {
        if (mode != null && mode.equals(MODE_LEGACY)) {
            return List.of(BlockCapability.V1_BASE.wireName());
        }
        if (mode != null && (mode.equals(MODE_HOLD) || mode.equals(MODE_SPLIT))) {
            return wireNamesInOrder(EnumSet.allOf(BlockCapability.class));
        }
        Conn last = lastConnection();
        return last != null ? wireNamesInOrder(last.requestedCaps) : List.of();
    }

    private long helloSuccessCount() {
        long count = 0;
        for (Conn c : connections) {
            if (c.helloChallengeReceived && c.helloSent && c.blocksServerHelloReceived) {
                count++;
            }
        }
        return count;
    }

    private List<Long> connectionEpochs() {
        List<Long> epochs = new ArrayList<>();
        for (Conn c : connections) {
            if (c.connectionEpoch != null) {
                epochs.add(c.connectionEpoch);
            }
        }
        return epochs;
    }

    private List<Map<String, Object>> connectionReports() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Conn c : connections) {
            out.add(entry(
                    "index", Long.valueOf(c.index),
                    "connected", Boolean.valueOf(c.connected),
                    "loginFinished", Boolean.valueOf(c.loginFinished),
                    "configurationEntered", Boolean.valueOf(c.configurationEntered),
                    "fuguCoreHelloChallengeReceived", Boolean.valueOf(c.helloChallengeReceived),
                    "fuguCoreHelloSent", Boolean.valueOf(c.helloSent),
                    "fuguCoreHelloMode", c.helloMode,
                    "configurationCompleted", Boolean.valueOf(c.configurationCompleted),
                    "playEntered", Boolean.valueOf(c.playEntered),
                    "blocksClientHelloSent", Boolean.valueOf(c.blocksClientHelloSent),
                    "blocksServerHelloReceived", Boolean.valueOf(c.blocksServerHelloReceived),
                    "blocksServerHelloAction", c.blocksServerHelloAction,
                    "blocksNegotiatedCaps", new ArrayList<>(c.negotiatedCapsList),
                    "requestedCaps", wireNamesInOrder(c.requestedCaps),
                    "connectionEpoch", c.connectionEpoch,
                    "disconnectReceived", Boolean.valueOf(c.disconnectReceived),
                    "disconnectReason", c.disconnectReason,
                    "channelsRegistered", new ArrayList<>(c.channelsRegistered)));
        }
        return out;
    }

    private Conn lastConnection() {
        return connections.isEmpty() ? null : connections.get(connections.size() - 1);
    }

    private static void writeJsonAtomic(Path target, Map<String, Object> value) throws IOException {
        Path absolute = target.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent == null) {
            parent = Path.of(".").toAbsolutePath();
        }
        Files.createDirectories(parent);
        byte[] bytes = Json.encode(value).getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.createTempFile(parent, "p2-wire-client-", ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, absolute, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                Files.deleteIfExists(tmp);
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private void addError(String message) {
        errors.add(message);
    }

    private void addFrameRecord(Conn conn, Map<String, Object> frame) {
        if (receivedFrames.size() >= MAX_FRAME_RECORDS) {
            return;
        }
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("connectionIndex", Long.valueOf(conn.index));
        rec.putAll(frame);
        receivedFrames.add(rec);
    }

    private static Map<String, Object> entry(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }

    private static String describe(Throwable ex) {
        String msg = ex.getMessage();
        return ex.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 2048 ? value : value.substring(0, 2048);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static List<String> sortedWireNames(Set<BlockCapability> caps) {
        List<String> names = new ArrayList<>();
        for (BlockCapability cap : caps) {
            names.add(cap.wireName());
        }
        names.sort(String::compareTo);
        return names;
    }

    private static List<String> wireNamesInOrder(Set<BlockCapability> caps) {
        List<String> names = new ArrayList<>();
        for (BlockCapability cap : BlockCapability.ORDER) {
            if (caps.contains(cap)) {
                names.add(cap.wireName());
            }
        }
        return names;
    }

    private static boolean containsAllParts(Assembly assembly) {
        for (int i = 0; i < assembly.totalParts; i++) {
            if (!assembly.partBlockCounts.containsKey(Integer.valueOf(i))) {
                return false;
            }
        }
        return true;
    }

    private void recordDiscardedAttemptPart(int partIndex) {
        Long value = Long.valueOf(partIndex);
        if (!discardedAttemptPartsSeen.contains(value)) {
            discardedAttemptPartsSeen.add(value);
        }
        discardedAttemptDroppedParts.add(value);
    }

    private static boolean sameAttemptIdentity(SnapshotTuple t,
            BlockWireMessagesV2.ChunkSnapshotPartMessage part) {
        return t.worldKey.equals(part.worldKey())
                && t.chunkX == part.chunkX() && t.chunkZ == part.chunkZ()
                && t.subscriptionEpoch == part.subscriptionEpoch()
                && t.chunkGen == part.chunkGen()
                && t.seq == part.seq()
                && t.contentVersion == part.contentVersion();
    }

    private boolean completedSnapshotsContain(int connectionIndex, SnapshotTuple wanted) {
        if (connectionIndex < 1 || connectionIndex > connections.size()) {
            return false;
        }
        for (SnapshotTuple t : connections.get(connectionIndex - 1).completedSnapshots) {
            if (sameChunkCoords(t, wanted) && t.subscriptionEpoch == wanted.subscriptionEpoch
                    && t.chunkGen == wanted.chunkGen && t.seq == wanted.seq
                    && t.contentVersion == wanted.contentVersion) {
                return true;
            }
        }
        return false;
    }

    private List<Long> recoveryFreshSnapshotSeqs() {
        List<Long> seqs = new ArrayList<>();
        for (SnapshotTuple t : recoveryFreshSnapshots) {
            seqs.add(Long.valueOf(t.seq));
        }
        return seqs;
    }

    private static String assemblyKey(String worldKey, int chunkX, int chunkZ,
            long subscriptionEpoch, long chunkGen, long seq, long contentVersion) {
        return worldKey + "|" + chunkX + "|" + chunkZ + "|" + subscriptionEpoch + "|"
                + chunkGen + "|" + seq + "|" + contentVersion;
    }

    private static String peekKind(byte[] raw) {
        String text = new String(raw, StandardCharsets.UTF_8);
        int i = text.indexOf("\"kind\"");
        if (i < 0) {
            return "unknown";
        }
        int colon = text.indexOf(':', i);
        int q1 = text.indexOf('"', colon);
        int q2 = q1 < 0 ? -1 : text.indexOf('"', q1 + 1);
        return (q1 >= 0 && q2 > q1) ? text.substring(q1 + 1, q2) : "unknown";
    }

    private static void markDisconnect(Conn conn, String reason) {
        conn.disconnectReceived = true;
        conn.disconnectReason = reason;
    }

    private void closeConnection(Conn conn) {
        try {
            if (conn.socket != null) {
                conn.socket.close();
            }
        } catch (Throwable ignored) {
            // Best effort.
        }
        conn.socket = null;
        conn.in = null;
        conn.out = null;
    }

    private void closeCurrentQuietly() {
        Conn last = lastConnection();
        if (last != null) {
            closeConnection(last);
        }
    }

    private Packet pollPacket(Conn conn, long waitMs) throws IOException {
        long endNanos = System.nanoTime() + Math.max(1L, waitMs) * 1_000_000L;
        while (true) {
            Packet packet = conn.buffer.tryPacket();
            if (packet != null) {
                return packet;
            }
            long remainingMs = (endNanos - System.nanoTime()) / 1_000_000L;
            if (remainingMs <= 0) {
                return null;
            }
            conn.socket.setSoTimeout((int) Math.min(200L, Math.max(1L, remainingMs)));
            try {
                int n = conn.buffer.fill(conn.in);
                if (n < 0) {
                    throw new EOFException("eof while reading packet");
                }
            } catch (SocketTimeoutException timeout) {
                // Clean idle timeout between packets; loop re-checks the deadline.
            }
        }
    }

    private void sendPacket(Conn conn, int id, byte[] body) throws IOException {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        writeVarInt(payload, id);
        payload.write(body);
        ByteArrayOutputStream framed = new ByteArrayOutputStream();
        writeVarInt(framed, payload.size());
        framed.write(payload.toByteArray());
        conn.out.write(framed.toByteArray());
        conn.out.flush();
    }

    private static void writeVarInt(ByteArrayOutputStream target, int value) {
        int remaining = value;
        do {
            int chunk = remaining & 0x7F;
            remaining >>>= 7;
            if (remaining != 0) {
                chunk |= 0x80;
            }
            target.write(chunk);
        } while (remaining != 0);
    }

    private static String readBeString(ByteBuffer buffer) {
        int length = Short.toUnsignedInt(buffer.getShort());
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static List<String> readStringList(ByteBuffer buffer) {
        int count = Short.toUnsignedInt(buffer.getShort());
        List<String> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(readBeString(buffer));
        }
        return values;
    }

    private static void writeBeString(ByteBuffer buffer, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        buffer.putShort((short) bytes.length);
        buffer.put(bytes);
    }

    private static void writeBeStringList(ByteBuffer buffer, List<String> values) {
        buffer.putShort((short) values.size());
        for (String value : values) {
            writeBeString(buffer, value);
        }
    }

    // -------------------------------------------------------------------- args

    private record ParsedArgs(String mode, String host, int port, String username,
            Path readyFile, Path releaseFile, Path reportFile, long deadlineMs) {}

    private static ParsedArgs parseArgs(String[] args) {
        Set<String> known = Set.of("--mode", "--host", "--port", "--username",
                "--ready-file", "--release-file", "--report", "--deadline-ms");
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!known.contains(arg)) {
                throw new IllegalArgumentException("unknown argument: " + arg);
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("missing value for " + arg);
            }
            i++;
        }
        String mode = requiredValue(args, "--mode");
        if (!mode.equals(MODE_HOLD) && !mode.equals(MODE_SPLIT) && !mode.equals(MODE_LEGACY)) {
            throw new IllegalArgumentException(
                    "--mode must be hold|n01-split|n01-legacy, got: " + mode);
        }
        String host = requiredValue(args, "--host");
        if (!host.equals("127.0.0.1")) {
            throw new IllegalArgumentException("--host must be 127.0.0.1 (loopback only)");
        }
        int port;
        try {
            port = Integer.parseInt(requiredValue(args, "--port"));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("--port must be an integer 1..65535");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("--port must be 1..65535");
        }
        if (isForbiddenPort(port)) {
            throw new IllegalArgumentException("--port " + port + " is a shared/reserved port, refused");
        }
        String username = requiredValue(args, "--username");
        if (username.isBlank() || username.length() > 16) {
            throw new IllegalArgumentException("--username must be 1..16 chars");
        }
        long deadlineMs;
        try {
            deadlineMs = Long.parseLong(requiredValue(args, "--deadline-ms"));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("--deadline-ms must be a positive integer");
        }
        if (deadlineMs <= 0) {
            throw new IllegalArgumentException("--deadline-ms must be > 0");
        }
        return new ParsedArgs(mode, host, port, username,
                requiredPath(args, "--ready-file"),
                requiredPath(args, "--release-file"),
                requiredPath(args, "--report"),
                deadlineMs);
    }

    private static boolean isForbiddenPort(int port) {
        return port == 8787 || port == 28895 || port == 25565
                || (port >= 1123 && port <= 1125) || (port >= 25575 && port <= 25577);
    }

    private static String requiredValue(String[] args, String name) {
        String value = extractValue(args, name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static Path requiredPath(String[] args, String name) {
        return Path.of(requiredValue(args, name)).toAbsolutePath().normalize();
    }

    private static P2LiveWireClient lenientClient(String[] args) {
        String mode = firstNonBlank(extractValue(args, "--mode"), "unknown");
        String host = firstNonBlank(extractValue(args, "--host"), "");
        String username = firstNonBlank(extractValue(args, "--username"), "unknown");
        long deadlineMs = parseLongLenient(extractValue(args, "--deadline-ms"), 0L);
        return new P2LiveWireClient(mode, host, parsePortLenient(extractValue(args, "--port")),
                username,
                pathOrNull(extractValue(args, "--ready-file")),
                pathOrNull(extractValue(args, "--release-file")),
                pathOrNull(extractValue(args, "--report")),
                deadlineMs);
    }

    private static Path pathOrNull(String value) {
        return value == null || value.isBlank()
                ? null : Path.of(value).toAbsolutePath().normalize();
    }

    private static String extractValue(String[] args, String name) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        return null;
    }

    private static int parsePortLenient(String value) {
        try {
            return Integer.parseInt(value);
        } catch (Exception ex) {
            return 0;
        }
    }

    private static long parseLongLenient(String value, long fallback) {
        try {
            return Long.parseLong(value);
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static String firstNonBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    // ------------------------------------------------------------- nested types

    private record Packet(int id, byte[] body) {}

    private static final class SnapshotTuple {
        private final String worldKey;
        private final int chunkX;
        private final int chunkZ;
        private final long chunkGen;
        private final long seq;
        private final long contentVersion;
        private final long subscriptionEpoch;
        private final int totalParts;
        private final long blockCount;

        private SnapshotTuple(String worldKey, int chunkX, int chunkZ, long chunkGen, long seq,
                long contentVersion, long subscriptionEpoch, int totalParts, long blockCount) {
            this.worldKey = worldKey;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.chunkGen = chunkGen;
            this.seq = seq;
            this.contentVersion = contentVersion;
            this.subscriptionEpoch = subscriptionEpoch;
            this.totalParts = totalParts;
            this.blockCount = blockCount;
        }

        private Map<String, Object> toEntry(long connectionIndex) {
            Map<String, Object> e = chunkEntry();
            e.put("connectionIndex", Long.valueOf(connectionIndex));
            e.put("seq", Long.valueOf(seq));
            e.put("contentVersion", Long.valueOf(contentVersion));
            e.put("subscriptionEpoch", Long.valueOf(subscriptionEpoch));
            e.put("totalParts", Long.valueOf(totalParts));
            e.put("blockCount", Long.valueOf(blockCount));
            return e;
        }

        private Map<String, Object> chunkEntry() {
            return entry(
                    "worldKey", worldKey,
                    "chunkX", Long.valueOf(chunkX),
                    "chunkZ", Long.valueOf(chunkZ),
                    "chunkGen", Long.valueOf(chunkGen));
        }
    }

    private static final class DeltaRecord {
        private final String worldKey;
        private final int chunkX;
        private final int chunkZ;
        private final long chunkGen;
        private final long seq;
        private final long subscriptionEpoch;
        private final long baseContentVersion;
        private final long contentVersion;
        private final int changeCount;
        private final long receivedNanos;

        private DeltaRecord(String worldKey, int chunkX, int chunkZ, long chunkGen, long seq,
                long subscriptionEpoch, long baseContentVersion, long contentVersion,
                int changeCount, long receivedNanos) {
            this.worldKey = worldKey;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.chunkGen = chunkGen;
            this.seq = seq;
            this.subscriptionEpoch = subscriptionEpoch;
            this.baseContentVersion = baseContentVersion;
            this.contentVersion = contentVersion;
            this.changeCount = changeCount;
            this.receivedNanos = receivedNanos;
        }

        private Map<String, Object> toEntry(long connectionIndex, boolean validated) {
            return entry(
                    "connectionIndex", Long.valueOf(connectionIndex),
                    "worldKey", worldKey,
                    "chunkX", Long.valueOf(chunkX), "chunkZ", Long.valueOf(chunkZ),
                    "chunkGen", Long.valueOf(chunkGen), "seq", Long.valueOf(seq),
                    "subscriptionEpoch", Long.valueOf(subscriptionEpoch),
                    "baseContentVersion", Long.valueOf(baseContentVersion),
                    "contentVersion", Long.valueOf(contentVersion),
                    "changeCount", Long.valueOf(changeCount),
                    "validated", Boolean.valueOf(validated));
        }
    }

    private static final class Assembly {
        private int totalParts = -1;
        private final Map<Integer, Integer> partBlockCounts = new LinkedHashMap<>();
        private boolean completedRecorded;

        private Assembly(BlockWireMessagesV2.ChunkSnapshotPartMessage firstPart) {
            this.totalParts = firstPart.totalParts();
        }
    }

    private static final class Conn {
        private final int index;
        private final Set<BlockCapability> requestedCaps;
        private final String helloRequestId;
        private final PendingBuffer buffer = new PendingBuffer();
        private Socket socket;
        private InputStream in;
        private OutputStream out;
        private boolean connected;
        private boolean loginFinished;
        private boolean configurationEntered;
        private boolean helloChallengeReceived;
        private boolean helloSent;
        private String helloMode;
        private boolean configurationCompleted;
        private boolean playEntered;
        private boolean blocksClientHelloSent;
        private boolean blocksServerHelloReceived;
        private String blocksServerHelloAction;
        private final List<String> negotiatedCapsList = new ArrayList<>();
        private Set<BlockCapability> negotiatedCapsSet = Set.of();
        private Long connectionEpoch;
        private boolean disconnectReceived;
        private String disconnectReason;
        private boolean dead;
        private final List<String> channelsRegistered = new ArrayList<>();
        private long challengeNonce;
        private int challengeProtocolMin = 1;
        private int challengeProtocolMax = 1;
        private String challengeContractId;
        private final Map<String, Assembly> assemblies = new LinkedHashMap<>();
        private final List<SnapshotTuple> completedSnapshots = new ArrayList<>();
        private long firstCompletionNanos;
        private final List<DeltaRecord> deltas = new ArrayList<>();

        private Conn(int index, Set<BlockCapability> requestedCaps, String helloRequestId) {
            this.index = index;
            this.requestedCaps = requestedCaps;
            this.helloRequestId = helloRequestId;
        }
    }

    /** Packet buffer preserved across idle socket timeouts (partial packets survive). */
    private static final class PendingBuffer {
        private byte[] buf = new byte[16_384];
        private int start;
        private int end;

        private int fill(InputStream in) throws IOException {
            ensureWritable(8192);
            int n = in.read(buf, end, buf.length - end);
            if (n > 0) {
                end += n;
            }
            return n;
        }

        private void ensureWritable(int needed) {
            if (end + needed <= buf.length) {
                return;
            }
            int live = end - start;
            if (live + needed <= buf.length) {
                compact();
                return;
            }
            int newCapacity = Math.max(buf.length * 2, live + needed);
            byte[] next = new byte[newCapacity];
            System.arraycopy(buf, start, next, 0, live);
            buf = next;
            start = 0;
            end = live;
        }

        private void compact() {
            int live = end - start;
            System.arraycopy(buf, start, buf, 0, live);
            start = 0;
            end = live;
        }

        private Packet tryPacket() throws IOException {
            int avail = end - start;
            if (avail == 0) {
                return null;
            }
            int value = 0;
            int shift = 0;
            int i = start;
            boolean complete = false;
            int varBytes = 0;
            while (i < end) {
                int b = buf[i++] & 0xFF;
                varBytes++;
                value |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    complete = true;
                    break;
                }
                shift += 7;
                if (shift >= 35) {
                    throw new IOException("VarInt too large");
                }
            }
            if (!complete) {
                return null;
            }
            if (value <= 0 || value > MAX_PACKET_BYTES) {
                throw new IOException("invalid packet length: " + value);
            }
            if (avail < varBytes + value) {
                return null;
            }
            byte[] payload = new byte[value];
            System.arraycopy(buf, start + varBytes, payload, 0, value);
            start += varBytes + value;
            if (start == end) {
                start = 0;
                end = 0;
            }
            Reader reader = new Reader(payload);
            int id = reader.readVarInt();
            return new Packet(id, reader.remainingBytes());
        }
    }

    private static final class Reader {
        private final byte[] data;
        private int pos;

        private Reader(byte[] data) {
            this.data = data;
        }

        private int readVarInt() {
            int value = 0;
            int position = 0;
            while (true) {
                if (pos >= data.length) {
                    throw new IllegalArgumentException("VarInt beyond packet end");
                }
                int next = data[pos++] & 0xFF;
                value |= (next & 0x7F) << (7 * position);
                if ((next & 0x80) == 0) {
                    return value;
                }
                position++;
                if (position > 4) {
                    throw new IllegalArgumentException("VarInt too large in packet");
                }
            }
        }

        private String readUtfOrEmpty() {
            try {
                int length = readVarInt();
                if (length < 0 || length > remaining()) {
                    return "";
                }
                byte[] bytes = new byte[length];
                System.arraycopy(data, pos, bytes, 0, length);
                pos += length;
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (RuntimeException ex) {
                return "";
            }
        }

        private long readLong() {
            if (remaining() < 8) {
                return 0L;
            }
            long value = ByteBuffer.wrap(data, pos, 8).order(ByteOrder.BIG_ENDIAN).getLong();
            pos += 8;
            return value;
        }

        private int readInt() {
            if (remaining() < 4) {
                return 0;
            }
            int value = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            pos += 4;
            return value;
        }

        private byte[] remainingBytes() {
            int length = data.length - pos;
            byte[] result = new byte[length];
            System.arraycopy(data, pos, result, 0, length);
            pos = data.length;
            return result;
        }

        private int remaining() {
            return data.length - pos;
        }
    }

    private static final class PacketBuilder {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        private void writeVarInt(int value) {
            P2LiveWireClient.writeVarInt(buffer, value);
        }

        private void writeUtf(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            writeVarInt(bytes.length);
            buffer.write(bytes, 0, bytes.length);
        }

        private void writeByte(int value) {
            buffer.write(value & 0xFF);
        }

        private void writeBoolean(boolean value) {
            buffer.write(value ? 1 : 0);
        }

        private void writeUnsignedShort(int value) {
            buffer.write((value >>> 8) & 0xFF);
            buffer.write(value & 0xFF);
        }

        private void writeLong(long value) {
            for (int shift = 56; shift >= 0; shift -= 8) {
                buffer.write((int) ((value >>> shift) & 0xFF));
            }
        }

        private void writeInt(int value) {
            for (int shift = 24; shift >= 0; shift -= 8) {
                buffer.write((int) ((value >>> shift) & 0xFF));
            }
        }

        private void writeUuid(UUID uuid) {
            writeLong(uuid.getMostSignificantBits());
            writeLong(uuid.getLeastSignificantBits());
        }

        private void writeRaw(byte[] bytes) {
            buffer.write(bytes, 0, bytes.length);
        }

        private byte[] toBytes() {
            return buffer.toByteArray();
        }
    }

    /** Minimal canonical JSON encoder (sorted keys, compact). */
    private static final class Json {
        private Json() {}

        private static String encode(Object value) {
            StringBuilder sb = new StringBuilder();
            write(sb, value);
            return sb.toString();
        }

        private static void write(StringBuilder sb, Object value) {
            if (value == null) {
                sb.append("null");
                return;
            }
            if (value instanceof String s) {
                writeString(sb, s);
                return;
            }
            if (value instanceof Boolean b) {
                sb.append(b.booleanValue());
                return;
            }
            if (value instanceof Integer || value instanceof Long
                    || value instanceof Short || value instanceof Byte) {
                sb.append(((Number) value).longValue());
                return;
            }
            if (value instanceof Map<?, ?> map) {
                TreeMap<String, Object> sorted = new TreeMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    sorted.put(String.valueOf(entry.getKey()), entry.getValue());
                }
                sb.append('{');
                boolean first = true;
                for (Map.Entry<String, Object> entry : sorted.entrySet()) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    writeString(sb, entry.getKey());
                    sb.append(':');
                    write(sb, entry.getValue());
                }
                sb.append('}');
                return;
            }
            if (value instanceof Collection<?> collection) {
                sb.append('[');
                boolean first = true;
                for (Object item : collection) {
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    write(sb, item);
                }
                sb.append(']');
                return;
            }
            throw new IllegalArgumentException(
                    "unsupported JSON type: " + value.getClass().getName());
        }

        private static void writeString(StringBuilder sb, String value) {
            sb.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
            sb.append('"');
        }
    }
}
