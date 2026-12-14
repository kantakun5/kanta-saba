package dev.fugu.map.gateway;

import dev.fugu.api.map.MapActorMotionListener;
import dev.fugu.map.core.protocol.MapGatewayHmacAuth;
import dev.fugu.map.core.protocol.MapGatewayStreamCodec;
import dev.fugu.map.core.protocol.MapProtocolConstants;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * Paper-side internal gateway stream server (FMG1 v1, {@code 127.0.0.1:8790} by default).
 *
 * <p>Security contract (B-242b):
 * <ul>
 *   <li>Bound only to {@link InetAddress#getLoopbackAddress()}; every accepted peer must also
 *       satisfy {@link InetAddress#isLoopbackAddress()} or the socket is closed immediately.</li>
 *   <li>Stream framing is {@code int32 length || FMG1 frame} with the FMG1 size cap enforced
 *       before allocation.</li>
 *   <li>Bidirectional HMAC-SHA256 challenge/response ({@link MapGatewayHmacAuth}, role
 *       {@link MapGatewayHmacAuth.Role#PAPER}) must complete in both directions before any
 *       normal frame is accepted. A pre-auth non-auth frame, a forged MAC, a deployment
 *       mismatch, an out-of-window timestamp, or a reflected own-nonce challenge closes the
 *       connection (fail-closed).</li>
 *   <li>Right after authentication the server sends {@code FULL_SYNC}; delta/RPC dispatch is
 *       suppressed until {@code FULL_SYNC_ACK} establishes the stream. A 5-second
 *       {@code HEARTBEAT} is emitted while established and a peer silent for over
 *       {@code heartbeatTimeoutMs} (default 15s) is disconnected. On reconnect the whole
 *       handshake + FULL_SYNC repeats.</li>
 * </ul>
 */
public final class InternalGatewayServer implements AutoCloseable {

    /** Supplies the FULL_SYNC payload (visibility / party / jukebox / events / chunk revisions). */
    @FunctionalInterface
    public interface FullSyncProvider {
        byte[] buildFullSyncPayload();
    }

    /** Transport-level RPC dispatch port; see {@link PaperGatewayRpc} for the method set. */
    @FunctionalInterface
    public interface RpcDispatcher {
        Map<String, String> dispatch(String method, Map<String, String> fields);
    }

    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 8790;
    public static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 5_000L;
    public static final long DEFAULT_HEARTBEAT_TIMEOUT_MS = 15_000L;
    public static final long DEFAULT_AUTH_TIMEOUT_MS = 10_000L;

    private static final Logger LOG = Logger.getLogger(InternalGatewayServer.class.getName());
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final byte[] EMPTY = new byte[0];

    private final Path secretFile;
    private final boolean production;
    private final String deploymentId;
    private final int requestedPort;
    private final FullSyncProvider fullSyncProvider;
    private final RpcDispatcher rpcDispatcher;
    private final LongSupplier clockMs;
    private final long heartbeatIntervalMs;
    private final long heartbeatTimeoutMs;
    private final long authTimeoutMs;
    private final MapGatewayHmacAuth auth;

    private final Object writeLock = new Object();
    private final AtomicLong sequence = new AtomicLong(0L);

    private final String gatewayHost;
    private final InetAddress bindAddress;
    private final AtomicReference<Socket> activeSocketRef = new AtomicReference<>();
    private volatile Runnable onDisconnect;
    private volatile Runnable onEstablished;
    /** Exactly-once guard for the disconnect callback (handler exit vs. stop race). */
    private final AtomicBoolean disconnectCallbackFired = new AtomicBoolean(true);

    private volatile boolean running;
    private volatile ServerSocket serverSocket;
    private volatile DataOutputStream activeOut;
    private volatile boolean authenticated;
    private volatile boolean established;
    private volatile long lastReceivedMs;
    private volatile Thread acceptThread;
    private ScheduledExecutorService heartbeatExecutor;

    public InternalGatewayServer(Path secretFile, boolean production, String deploymentId, int port,
            FullSyncProvider fullSyncProvider, RpcDispatcher rpcDispatcher) {
        this(secretFile, production, deploymentId, DEFAULT_HOST, port, fullSyncProvider, rpcDispatcher,
                System::currentTimeMillis, DEFAULT_HEARTBEAT_INTERVAL_MS, DEFAULT_HEARTBEAT_TIMEOUT_MS,
                DEFAULT_AUTH_TIMEOUT_MS);
    }

    public InternalGatewayServer(Path secretFile, boolean production, String deploymentId, String gatewayHost,
            int port, FullSyncProvider fullSyncProvider, RpcDispatcher rpcDispatcher) {
        this(secretFile, production, deploymentId, gatewayHost, port, fullSyncProvider, rpcDispatcher,
                System::currentTimeMillis, DEFAULT_HEARTBEAT_INTERVAL_MS, DEFAULT_HEARTBEAT_TIMEOUT_MS,
                DEFAULT_AUTH_TIMEOUT_MS);
    }

    public InternalGatewayServer(Path secretFile, boolean production, String deploymentId, int port,
            FullSyncProvider fullSyncProvider, RpcDispatcher rpcDispatcher, LongSupplier clockMs,
            long heartbeatIntervalMs, long heartbeatTimeoutMs, long authTimeoutMs) {
        this(secretFile, production, deploymentId, DEFAULT_HOST, port, fullSyncProvider, rpcDispatcher, clockMs,
                heartbeatIntervalMs, heartbeatTimeoutMs, authTimeoutMs);
    }

    public InternalGatewayServer(Path secretFile, boolean production, String deploymentId, String gatewayHost,
            int port, FullSyncProvider fullSyncProvider, RpcDispatcher rpcDispatcher, LongSupplier clockMs,
            long heartbeatIntervalMs, long heartbeatTimeoutMs, long authTimeoutMs) {
        this.secretFile = Objects.requireNonNull(secretFile, "secretFile");
        this.production = production;
        this.deploymentId = Objects.requireNonNull(deploymentId, "deploymentId");
        if (deploymentId.isEmpty() || deploymentId.length() > 128) {
            throw new IllegalArgumentException("deploymentId length out of range 1..128");
        }
        if (port < 0 || port > 65_535) {
            throw new IllegalArgumentException("port out of range 0..65535: " + port);
        }
        if (heartbeatIntervalMs <= 0 || heartbeatTimeoutMs <= 0 || authTimeoutMs <= 0) {
            throw new IllegalArgumentException("timing values must be > 0");
        }
        if (gatewayHost == null || gatewayHost.isBlank()) {
            throw new IllegalArgumentException("gatewayHost must not be blank");
        }
        this.gatewayHost = gatewayHost.trim();
        this.bindAddress = resolveLoopbackAddress(this.gatewayHost);
        this.requestedPort = port;
        this.fullSyncProvider = fullSyncProvider;
        this.rpcDispatcher = rpcDispatcher;
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        this.heartbeatTimeoutMs = heartbeatTimeoutMs;
        this.authTimeoutMs = authTimeoutMs;
        // Fail-closed: a weak/missing production secret throws IllegalStateException here.
        byte[] secret = loadOrCreateSecret(secretFile, production);
        this.auth = new MapGatewayHmacAuth(secret, deploymentId, MapGatewayHmacAuth.Role.PAPER);
    }

    // ------------------------------------------------------------------ secret

    /**
     * Loads the shared secret file, generating a 32-byte random hex secret in development when
     * absent. In production a missing file, a value shorter than 16 characters, or the literal
     * {@code dev} value is refused with {@link IllegalStateException} (fail-closed start).
     */
    public static byte[] loadOrCreateSecret(Path secretFile, boolean production) {
        Objects.requireNonNull(secretFile, "secretFile");
        try {
            if (Files.isRegularFile(secretFile)) {
                String content = Files.readString(secretFile, StandardCharsets.UTF_8).trim();
                if (production && isWeakProductionSecret(content)) {
                    throw new IllegalStateException(
                            "map-gateway secret is missing or too weak for production (fail-closed): " + secretFile);
                }
                if (content.length() >= MapGatewayHmacAuth.MIN_SECRET_BYTES) {
                    return content.getBytes(StandardCharsets.UTF_8);
                }
                if (production) {
                    throw new IllegalStateException(
                            "map-gateway secret shorter than 16 chars in production (fail-closed)");
                }
                // Development only: regenerate a too-short local secret instead of failing to boot.
                return generateAndStoreSecret(secretFile);
            }
            if (production) {
                throw new IllegalStateException(
                        "map-gateway secret file does not exist in production (fail-closed): " + secretFile);
            }
            return generateAndStoreSecret(secretFile);
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new IllegalStateException("failed to load map-gateway secret: " + secretFile, ex);
        }
    }

    public static boolean isWeakProductionSecret(String content) {
        if (content == null) {
            return true;
        }
        String trimmed = content.trim();
        return trimmed.length() < 16 || trimmed.equalsIgnoreCase("dev");
    }

    private static byte[] generateAndStoreSecret(Path secretFile) throws IOException {
        byte[] random = new byte[32];
        SECURE_RANDOM.nextBytes(random);
        String hex = HexFormat.of().formatHex(random);
        Path parent = secretFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(secretFile, hex + System.lineSeparator(), StandardCharsets.UTF_8);
        return hex.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Resolves the configured gateway host and refuses anything non-loopback (fail-closed),
     * guaranteeing an explicit IPv4 loopback bind such as {@code 127.0.0.1}.
     */
    public static InetAddress resolveLoopbackAddress(String gatewayHost) {
        Objects.requireNonNull(gatewayHost, "gatewayHost");
        InetAddress address;
        try {
            address = InetAddress.getByName(gatewayHost.trim());
        } catch (UnknownHostException ex) {
            throw new IllegalStateException("gateway host cannot be resolved (fail-closed): " + gatewayHost, ex);
        }
        if (!address.isLoopbackAddress()) {
            throw new IllegalStateException(
                    "gateway host must be a loopback address (fail-closed, refused startup): " + gatewayHost);
        }
        return address;
    }

    public String gatewayHost() {
        return gatewayHost;
    }

    /** Disconnect callback fired exactly once by the slot-owning connection handler on exit. */
    public void setOnDisconnect(Runnable onDisconnect) {
        this.onDisconnect = onDisconnect;
    }

    /**
     * Establishment callback fired once per connection, right after {@code FULL_SYNC_ACK} is
     * accepted (transition into the established state). Duplicate ACK frames on an already
     * established stream do not re-fire it. Exceptions are isolated so a faulty callback can
     * never tear down (or stall) the stream; the callback typically performs the initial
     * emoji-catalog push through {@link #pushEmojiCatalog}.
     */
    public void setOnEstablished(Runnable onEstablished) {
        this.onEstablished = onEstablished;
    }

    private void fireOnEstablished() {
        Runnable callback = onEstablished;
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (RuntimeException | LinkageError ex) {
            LOG.warning("gateway onEstablished callback failed: " + ex.getMessage());
        }
    }

    /**
     * Fires the disconnect callback at most once per connection (the flag is re-armed when a new
     * peer reserves the connection slot). Both the connection-handler exit path and
     * {@link #stopInternal()} (server close with a still-active socket) go through here, so a
     * shutdown can neither lose nor duplicate the notification.
     */
    private void fireOnDisconnectOnce() {
        if (!disconnectCallbackFired.compareAndSet(false, true)) {
            return;
        }
        Runnable callback = onDisconnect;
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (RuntimeException | LinkageError ex) {
            LOG.warning("gateway onDisconnect callback failed: " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ lifecycle

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(false);
        socket.bind(new InetSocketAddress(bindAddress, requestedPort), 50);
        if (!socket.getInetAddress().isLoopbackAddress()) {
            socket.close();
            throw new IllegalStateException("gateway bind is not loopback-only");
        }
        this.serverSocket = socket;
        this.running = true;
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fugu-map-gateway-heartbeat");
            t.setDaemon(true);
            return t;
        });
        heartbeatExecutor.scheduleWithFixedDelay(this::heartbeatTick,
                heartbeatIntervalMs, heartbeatIntervalMs, TimeUnit.MILLISECONDS);
        Thread thread = new Thread(this::acceptLoop, "fugu-map-gateway-accept");
        thread.setDaemon(true);
        this.acceptThread = thread;
        thread.start();
        LOG.info("InternalGatewayServer listening on 127.0.0.1:" + socket.getLocalPort());
    }

    @Override
    public synchronized void close() {
        stopInternal();
    }

    public synchronized void stop() {
        stopInternal();
    }

    private void stopInternal() {
        running = false;
        Socket activeSocket;
        synchronized (writeLock) {
            established = false;
            authenticated = false;
            activeOut = null;
            activeSocket = activeSocketRef.getAndSet(null);
        }
        closeQuietly(serverSocket);
        serverSocket = null;
        closeQuietly(activeSocket);
        if (heartbeatExecutor != null) {
            heartbeatExecutor.shutdownNow();
            heartbeatExecutor = null;
        }
        // E-P2-06: closing with a live connection must still notify the disconnect callback
        // exactly once (the handler's finally sees the slot already released and stays silent
        // through the shared exactly-once guard).
        if (activeSocket != null) {
            fireOnDisconnectOnce();
        }
    }

    /** Actual bound port (ephemeral when constructed with port 0); -1 when not running. */
    public int actualPort() {
        ServerSocket socket = serverSocket;
        return socket == null ? -1 : socket.getLocalPort();
    }

    public boolean isRunning() {
        return running;
    }

    public boolean isAuthenticated() {
        return authenticated;
    }

    public boolean isEstablished() {
        return established;
    }

    public boolean hasActiveConnection() {
        Socket socket = activeSocketRef.get();
        return socket != null && !socket.isClosed();
    }

    // ------------------------------------------------------------------ connection handling

    private void acceptLoop() {
        while (running) {
            ServerSocket socket = serverSocket;
            if (socket == null || socket.isClosed()) {
                return;
            }
            Socket peer;
            try {
                peer = socket.accept();
            } catch (IOException ex) {
                if (running) {
                    LOG.warning("gateway accept failed: " + ex.getMessage());
                }
                return;
            }
            if (!peer.getInetAddress().isLoopbackAddress()) {
                LOG.warning("gateway rejected non-loopback peer: " + peer.getInetAddress());
                closeQuietly(peer);
                continue;
            }
            // Atomically reserve the single connection slot before spawning the handler;
            // a second concurrent peer is closed without ever starting a thread.
            if (!activeSocketRef.compareAndSet(null, peer)) {
                LOG.warning("gateway rejected second concurrent peer");
                closeQuietly(peer);
                continue;
            }
            disconnectCallbackFired.set(false); // re-arm exactly-once disconnect notification
            Thread handler = new Thread(() -> handleConnection(peer), "fugu-map-gateway-conn");
            handler.setDaemon(true);
            handler.start();
        }
    }

    private void handleConnection(Socket peer) {
        // The connection slot was already reserved atomically by acceptLoop.
        try {
            peer.setTcpNoDelay(true);
            peer.setSoTimeout(clampTimeoutMs(authTimeoutMs));
            DataInputStream in = new DataInputStream(peer.getInputStream());
            DataOutputStream out = new DataOutputStream(peer.getOutputStream());
            synchronized (writeLock) {
                activeOut = out;
            }
            lastReceivedMs = nowMs();

            // --- Phase 1: peer answers our PAPER challenge.
            MapGatewayHmacAuth.Challenge ownChallenge = auth.createChallenge(nowMs());
            if (!sendFrame(MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE, "paper-auth",
                    ownChallenge.nonce(), EMPTY, EMPTY, ownChallenge.timestampMs())) {
                return;
            }
            MapGatewayStreamCodec.Frame response = readFrame(in, peer);
            if (response == null || response.op() != MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE) {
                LOG.warning("gateway rejected pre-auth frame (expected AUTH_RESPONSE)");
                return;
            }
            if (!deploymentId.equals(response.deploymentId())
                    || !auth.verifyResponse(ownChallenge, response.nonce(), response.mac(), nowMs())) {
                LOG.warning("gateway rejected forged/foreign AUTH_RESPONSE");
                return;
            }

            // --- Phase 2: peer's GATEWAY challenge; reflection of our own nonce is refused.
            MapGatewayStreamCodec.Frame peerChallenge = readFrame(in, peer);
            if (peerChallenge == null || peerChallenge.op() != MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE) {
                LOG.warning("gateway rejected frame (expected gateway AUTH_CHALLENGE)");
                return;
            }
            if (Arrays.equals(peerChallenge.nonce(), ownChallenge.nonce())) {
                LOG.warning("gateway rejected reflected own-nonce challenge");
                return;
            }
            MapGatewayHmacAuth.Challenge gatewayChallenge;
            byte[] responderNonce = MapGatewayHmacAuth.generateNonce();
            byte[] mac;
            try {
                gatewayChallenge = new MapGatewayHmacAuth.Challenge(peerChallenge.nonce(),
                        peerChallenge.deploymentId(), peerChallenge.timestampMs(),
                        MapGatewayHmacAuth.Role.GATEWAY);
                mac = auth.computeResponse(gatewayChallenge, responderNonce, nowMs());
            } catch (IllegalArgumentException ex) {
                LOG.warning("gateway rejected peer challenge: " + ex.getMessage());
                return;
            }
            if (!sendFrame(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, peerChallenge.correlationId(),
                    responderNonce, mac, EMPTY, nowMs())) {
                return;
            }
            authenticated = true;

            // --- Phase 3: FULL_SYNC, then wait for FULL_SYNC_ACK before dispatching anything.
            byte[] syncPayload = EMPTY;
            if (fullSyncProvider != null) {
                try {
                    byte[] built = fullSyncProvider.buildFullSyncPayload();
                    syncPayload = built == null ? EMPTY : built;
                } catch (RuntimeException | LinkageError ex) {
                    LOG.warning("FULL_SYNC provider failed: " + ex.getMessage());
                }
            }
            if (!sendFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, "full-sync",
                    EMPTY, EMPTY, syncPayload, nowMs())) {
                return;
            }
            long syncSentMs = nowMs();
            lastReceivedMs = nowMs();

            // --- Phase 4: steady state.
            while (running && !peer.isClosed()) {
                // Enforced on every iteration: heartbeat spam can never reset syncSentMs,
                // so an unanswered FULL_SYNC still times out and disconnects the peer.
                if (!established) {
                    long elapsed = nowMs() - syncSentMs;
                    if (elapsed > authTimeoutMs) {
                        LOG.warning("gateway FULL_SYNC_ACK timed out");
                        return;
                    }
                    try {
                        peer.setSoTimeout((int) Math.max(1L,
                                Math.min(Integer.MAX_VALUE, authTimeoutMs - elapsed)));
                    } catch (IOException ex) {
                        LOG.warning("gateway failed to set remaining ACK timeout: " + ex.getMessage());
                        return;
                    }
                }
                MapGatewayStreamCodec.Frame frame;
                try {
                    frame = readFrame(in, peer);
                } catch (SocketTimeoutException timeout) {
                    long now = nowMs();
                    if (!established && now - syncSentMs > authTimeoutMs) {
                        LOG.warning("gateway FULL_SYNC_ACK timed out");
                        return;
                    }
                    if (established && now - lastReceivedMs > heartbeatTimeoutMs) {
                        LOG.warning("gateway peer heartbeat timeout, disconnecting");
                        return;
                    }
                    continue;
                }
                if (frame == null) {
                    return;
                }
                lastReceivedMs = nowMs();
                if (!deploymentId.equals(frame.deploymentId())) {
                    LOG.warning("gateway rejected frame with foreign deploymentId");
                    return;
                }
                switch (frame.op()) {
                    case FULL_SYNC_ACK -> {
                        boolean firstEstablish;
                        synchronized (writeLock) {
                            firstEstablish = !established;
                            established = true;
                        }
                        try {
                            peer.setSoTimeout(clampTimeoutMs(heartbeatTimeoutMs));
                        } catch (IOException ex) {
                            LOG.warning("gateway failed to relax socket timeout after ACK: " + ex.getMessage());
                            return;
                        }
                        if (firstEstablish) {
                            fireOnEstablished();
                        }
                    }
                    case HEARTBEAT -> {
                        // Liveness only; also accepted before ACK (does not establish the stream).
                        if (!established) {
                            // keep waiting for ACK
                        }
                    }
                    case RPC_REQUEST -> {
                        if (!established) {
                            LOG.fine("gateway suppressed RPC before FULL_SYNC_ACK");
                        } else {
                            handleRpc(frame);
                        }
                    }
                    case AUTH_CHALLENGE, AUTH_RESPONSE -> {
                        LOG.warning("gateway rejected re-auth frame in steady state");
                        return;
                    }
                    default -> {
                        if (!established) {
                            LOG.fine("gateway suppressed " + frame.op() + " before FULL_SYNC_ACK");
                        }
                        // DELTA_STATE / MESH_DELTA / REVOCATION inbound: accepted silently.
                    }
                }
            }
        } catch (IOException ex) {
            if (running) {
                LOG.fine("gateway connection ended: " + ex.getMessage());
            }
        } catch (RuntimeException | LinkageError ex) {
            LOG.warning("gateway connection handler failed: " + ex.getMessage());
        } finally {
            // Release order matters: only the slot owner clears stream state; the state
            // reset happens under writeLock, then callback + socket close outside it, and
            // the slot itself is released LAST so a racing peer can never observe a
            // half-cleared stream or clobber a newer connection's flags.
            if (activeSocketRef.get() == peer) {
                synchronized (writeLock) {
                    established = false;
                    authenticated = false;
                    activeOut = null;
                }
                fireOnDisconnectOnce();
                closeQuietly(peer);
                activeSocketRef.compareAndSet(peer, null);
            } else {
                closeQuietly(peer);
            }
        }
    }

    private void handleRpc(MapGatewayStreamCodec.Frame request) {
        Map<String, String> responseFields;
        try {
            Map<String, String> fields = GatewayPayloadCodec.decodeFields(request.payload());
            String method = fields.getOrDefault("method", "");
            if (rpcDispatcher == null) {
                responseFields = errorFields("rpc_unavailable");
            } else {
                Map<String, String> result = rpcDispatcher.dispatch(method, fields);
                responseFields = result == null ? errorFields("rpc_empty_response") : new LinkedHashMap<>(result);
            }
        } catch (RuntimeException | LinkageError ex) {
            responseFields = errorFields("rpc_error");
        }
        byte[] responsePayload = encodeRpcResponsePayload(responseFields);
        try {
            sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, request.correlationId(),
                    EMPTY, EMPTY, responsePayload, nowMs());
        } catch (RuntimeException | LinkageError ex) {
            // Keep the socket alive: retry once with the shrunk error payload only.
            try {
                sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, request.correlationId(),
                        EMPTY, EMPTY, GatewayPayloadCodec.encodeFields(errorFields("rpc_response_too_large")), nowMs());
            } catch (RuntimeException | LinkageError ignored) {
                LOG.warning("gateway RPC error response also failed to send: " + ignored.getMessage());
            }
        }
    }

    /**
     * Encodes an RPC response, shrinking to {@code rpc_response_too_large} when the field set
     * exceeds codec limits (256 fields / field bytes) or the FMG1 payload budget.
     */
    static byte[] encodeRpcResponsePayload(Map<String, String> responseFields) {
        try {
            byte[] encoded = GatewayPayloadCodec.encodeFields(responseFields);
            if (encoded.length <= MapProtocolConstants.MAX_FMG1_BYTES - 512) {
                return encoded;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // fall through to the shrunk payload
        }
        return GatewayPayloadCodec.encodeFields(errorFields("rpc_response_too_large"));
    }

    private static Map<String, String> errorFields(String error) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("ok", "false");
        fields.put("error", error);
        return fields;
    }

    private void heartbeatTick() {
        if (!running) {
            return;
        }
        long now = nowMs();
        if (established && now - lastReceivedMs > heartbeatTimeoutMs) {
            LOG.warning("gateway heartbeat timeout in ticker, closing peer");
            closeQuietly(activeSocketRef.get());
            return;
        }
        // sendPushFrame re-checks established under writeLock (no unlocked-flag race).
        sendPushFrame(MapGatewayStreamCodec.GatewayOp.HEARTBEAT, "heartbeat", EMPTY, EMPTY, EMPTY, now);
    }

    // ------------------------------------------------------------------ framing

    /** Writes one FMG1 frame ({@code int32 length || frame}) to the active peer (internal/handshake use). */
    public boolean sendFrame(MapGatewayStreamCodec.GatewayOp op, String correlationId,
            byte[] nonce, byte[] mac, byte[] payload, long timestampMs) {
        byte[] encoded = MapGatewayStreamCodec.encode(buildFrame(op, correlationId, nonce, mac, payload, timestampMs));
        synchronized (writeLock) {
            return writeEncodedLocked(encoded);
        }
    }

    /**
     * Push-path write: the established check and the socket write happen under the same lock,
     * so a push can never interject into an unauthenticated / handshaking stream.
     */
    private boolean sendPushFrame(MapGatewayStreamCodec.GatewayOp op, String correlationId,
            byte[] nonce, byte[] mac, byte[] payload, long timestampMs) {
        byte[] encoded;
        try {
            encoded = MapGatewayStreamCodec.encode(buildFrame(op, correlationId, nonce, mac, payload, timestampMs));
        } catch (IllegalArgumentException ex) {
            // Oversized/invalid push payloads (e.g. from the 10Hz task) must never kill the caller.
            LOG.warning("gateway push rejected (encode): " + ex.getMessage());
            return false;
        }
        synchronized (writeLock) {
            if (!established) {
                return false;
            }
            return writeEncodedLocked(encoded);
        }
    }

    private MapGatewayStreamCodec.Frame buildFrame(MapGatewayStreamCodec.GatewayOp op, String correlationId,
            byte[] nonce, byte[] mac, byte[] payload, long timestampMs) {
        Objects.requireNonNull(op, "op");
        return new MapGatewayStreamCodec.Frame(op,
                sequence.getAndIncrement(), timestampMs, deploymentId,
                correlationId == null || correlationId.isEmpty() ? "fugu-map" : correlationId,
                nonce == null ? EMPTY : nonce, mac == null ? EMPTY : mac,
                payload == null ? EMPTY : payload);
    }

    private boolean writeEncodedLocked(byte[] encoded) {
        DataOutputStream out = activeOut;
        Socket socket = activeSocketRef.get();
        if (out == null || socket == null || socket.isClosed()) {
            return false;
        }
        try {
            out.writeInt(encoded.length);
            out.write(encoded);
            out.flush();
            return true;
        } catch (IOException ex) {
            closeQuietly(socket);
            return false;
        }
    }

    private static int clampTimeoutMs(long timeoutMs) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, timeoutMs));
    }

    private MapGatewayStreamCodec.Frame readFrame(DataInputStream in, Socket peer) throws IOException {
        int length;
        try {
            length = in.readInt();
        } catch (EOFException eof) {
            return null;
        }
        if (length <= 0 || length > MapProtocolConstants.MAX_FMG1_BYTES) {
            throw new IOException("FMG1 frame length out of range: " + length);
        }
        byte[] raw = new byte[length];
        in.readFully(raw);
        try {
            return MapGatewayStreamCodec.decode(raw);
        } catch (IllegalArgumentException ex) {
            throw new IOException("invalid FMG1 frame: " + ex.getMessage(), ex);
        }
    }

    // ------------------------------------------------------------------ push API (plugin -> gateway)

    /** Immediate identity revocation push (FMG1 REVOCATION; identity/OAuth revocation only). */
    public boolean pushRevocation(UUID mcUuid, String discordId, String reason, long occurredAtMs) {
        return sendPushFrame(MapGatewayStreamCodec.GatewayOp.REVOCATION,
                "revocation-" + UUID.randomUUID(), EMPTY, EMPTY,
                GatewayPayloadCodec.encodeRevocation(mcUuid, discordId, reason, occurredAtMs), nowMs());
    }

    /**
     * POV/navigation revocation push (FMG1 DELTA_STATE {@code _kind=pov_revoked}).
     * Deliberately distinct from {@link #pushRevocation}: this is a visibility grant loss,
     * not an identity revocation, and must never reuse the REVOCATION op.
     */
    public boolean pushPovRevoked(UUID viewerUuid, UUID targetUuid, String reason, long serverTimeMs) {
        return sendPushFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE,
                "pov-revoked-" + UUID.randomUUID(), EMPTY, EMPTY,
                GatewayPayloadCodec.encodePovRevoked(viewerUuid, targetUuid, reason, serverTimeMs), nowMs());
    }

    /** Pushes a DELTA_STATE payload (typically an FMA2 frame, or an encoded motion event). */
    public boolean pushDeltaState(byte[] payload) {
        return sendPushFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "delta",
                EMPTY, EMPTY, payload == null ? EMPTY : payload, nowMs());
    }

    /** Pushes a mesh delta payload (FM3D bytes) to the gateway. */
    public boolean pushMeshDelta(byte[] payload) {
        return pushMeshDelta(null, payload);
    }

    /** Pushes a world-scoped mesh delta payload (FM3D bytes) to the gateway. */
    public boolean pushMeshDelta(String worldName, byte[] payload) {
        String safeWorld = (worldName == null || worldName.isBlank()) ? "" : worldName;
        String corr = safeWorld.isEmpty() ? "mesh" : "mesh:" + safeWorld;
        return sendPushFrame(MapGatewayStreamCodec.GatewayOp.MESH_DELTA, corr,
                EMPTY, EMPTY, payload == null ? EMPTY : payload, nowMs());
    }

    /** Forwards a combat actor-motion event to the gateway as a DELTA_STATE motion payload. */
    public boolean pushActorMotion(MapActorMotionListener.ActorMotionEvent event) {
        if (event == null) {
            return false;
        }
        return pushDeltaState(GatewayPayloadCodec.encodeActorMotion(event));
    }

    /** Pushes a chat broadcast to the gateway (DELTA_STATE {@code _kind=chat}). */
    public boolean pushChatBroadcast(String source, String senderName, String message, long timestampMs) {
        byte[] payload;
        try {
            payload = GatewayPayloadCodec.encodeChatBroadcast(source, senderName, message, timestampMs);
        } catch (RuntimeException | LinkageError ex) {
            LOG.warning("gateway chat broadcast rejected (encode): " + ex.getMessage());
            return false;
        }
        return sendPushFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE,
                "chat-" + UUID.randomUUID(), EMPTY, EMPTY, payload, nowMs());
    }

    /** Pushes an emoji catalog sync to the gateway (DELTA_STATE {@code _kind=emoji_catalog}). */
    public boolean pushEmojiCatalog(String version, List<GatewayPayloadCodec.EmojiEntry> entries) {
        byte[] payload;
        try {
            payload = GatewayPayloadCodec.encodeEmojiCatalogSync(version, entries);
        } catch (RuntimeException | LinkageError ex) {
            LOG.warning("gateway emoji catalog rejected (encode): " + ex.getMessage());
            return false;
        }
        return sendPushFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE,
                "emoji-catalog-" + UUID.randomUUID(), EMPTY, EMPTY, payload, nowMs());
    }

    /** Pushes a web-targeted whisper delivery request to the gateway (RPC_REQUEST). */
    public boolean pushWebWhisper(String fromName, UUID targetUuid, String message) {
        return sendPushFrame(MapGatewayStreamCodec.GatewayOp.RPC_REQUEST,
                "whisper-" + UUID.randomUUID(), EMPTY, EMPTY,
                GatewayPayloadCodec.encodeWebWhisper(fromName, targetUuid, message), nowMs());
    }

    /** Re-sends FULL_SYNC on the live connection (reconnect normally re-runs automatically). */
    public boolean pushFullSync() {
        byte[] payload = EMPTY;
        if (fullSyncProvider != null) {
            try {
                byte[] built = fullSyncProvider.buildFullSyncPayload();
                payload = built == null ? EMPTY : built;
            } catch (RuntimeException | LinkageError ex) {
                LOG.warning("FULL_SYNC provider failed: " + ex.getMessage());
            }
        }
        return sendPushFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, "full-sync",
                EMPTY, EMPTY, payload, nowMs());
    }

    public boolean isProduction() {
        return production;
    }

    public String deploymentId() {
        return deploymentId;
    }

    private long nowMs() {
        return Math.max(0L, clockMs.getAsLong());
    }

    private static void closeQuietly(ServerSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
    }
}
