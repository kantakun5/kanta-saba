package dev.fugu.map.gateway.paper;

import dev.fugu.map.core.mesh.MapMesh3DCodec;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.protocol.MapGatewayHmacAuth;
import dev.fugu.map.core.protocol.MapGatewayStreamCodec;
import dev.fugu.map.core.protocol.MapProtocolConstants;
import dev.fugu.map.gateway.auth.DiscordOAuthService;
import dev.fugu.map.gateway.config.MapGatewayConfig;
import dev.fugu.map.gateway.proxy.MeshDiskCache;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Loopback FMG1 client connecting to Paper's {@code InternalGatewayServer} (B-242d §3.2).
 */
public final class PaperStreamClient implements AutoCloseable, DiscordOAuthService.MemberVerifier {
    private static final Logger LOG = LoggerFactory.getLogger(PaperStreamClient.class);
    private static final byte[] EMPTY = new byte[0];
    private static final Set<String> EXPLICIT_MEMBER_DENIAL_ERRORS = Set.of(
            "unlinked", "not_in_guild", "banned", "forbidden", "denied");
    private static final Pattern EMOJI_ID_PATTERN = Pattern.compile("^\\d{17,20}$");
    private static final Pattern EMOJI_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{2,32}$");
    public static final int MAX_EMOJI_CHUNKS = 16;

    public static final long DEFAULT_RPC_TIMEOUT_MS = 5_000L;
    public static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 5_000L;
    public static final long DEFAULT_HEARTBEAT_TIMEOUT_MS = 15_000L;
    public static final long DEFAULT_AUTH_TIMEOUT_MS = 10_000L;
    public static final long DEFAULT_INITIAL_BACKOFF_MS = 500L;
    public static final long DEFAULT_MAX_BACKOFF_MS = 15_000L;

    public interface PaperEventListener {
        void onFullSyncEstablished();
        void onPaperDisconnected();
        void onActorDeltaUpdated(long frameTimeMs);
        void onMeshDelta(String worldName, int chunkX, int sectionY, int chunkZ, int sectionRev, byte[] fm3dBytes);
        void onPovRevoked(UUID viewerUuid, UUID targetUuid, String reason);
        void onActorMotion(UUID actorUuid, String op, String motionId, float speed, int hitstopFrames, String targets);
        void onWebWhisper(String fromName, UUID targetUuid, String message);
        void onIdentityRevoked(UUID mcUuid, String discordId, String reason, long occurredAtMs);

        default void onFullSyncApplied() {
        }

        default void onJukeboxSync(GatewayWorldState.JukeboxEntry entry) {
        }

        default void onJukeboxRevoke(String sessionId, String reason) {
        }

        default void onChatBroadcast(String source, String senderName, String message, long timestampMs) {
        }

        default void onEmojiCatalogUpdated(String version, List<GatewayWorldState.EmojiMetaEntry> entries) {
        }
    }

    private static final PaperEventListener NOOP_LISTENER = new PaperEventListener() {
        @Override public void onFullSyncEstablished() {}
        @Override public void onPaperDisconnected() {}
        @Override public void onActorDeltaUpdated(long frameTimeMs) {}
        @Override public void onMeshDelta(String w, int cx, int sy, int cz, int rev, byte[] b) {}
        @Override public void onPovRevoked(UUID v, UUID t, String r) {}
        @Override public void onActorMotion(UUID a, String op, String id, float sp, int hs, String tg) {}
        @Override public void onWebWhisper(String f, UUID t, String m) {}
        @Override public void onIdentityRevoked(UUID mc, String d, String r, long t) {}
    };

    private final String paperHost;
    private final InetAddress loopbackAddress;
    private final int paperPort;
    private final String deploymentId;
    private final MapGatewayHmacAuth auth;
    private final GatewayWorldState worldState;
    private final MeshDiskCache meshCache;
    private final PaperEventListener listener;
    private final LongSupplier clockMs;
    private final long rpcTimeoutMs;
    private final long heartbeatIntervalMs;
    private final long heartbeatTimeoutMs;
    private final long authTimeoutMs;
    private final long initialBackoffMs;
    private final long maxBackoffMs;

    private final Object writeLock = new Object();
    private final AtomicLong sequence = new AtomicLong(0L);
    private final AtomicLong rpcSeq = new AtomicLong(0L);
    private final AtomicLong jukeboxSnapshotGen = new AtomicLong(0L);
    private final AtomicLong emojiCatalogGen = new AtomicLong(0L);
    private final Object emojiCatalogApplyLock = new Object();
    private final ConcurrentHashMap<String, CompletableFuture<Map<String, String>>> pendingRpcs =
            new ConcurrentHashMap<>();

    private volatile boolean running;
    private volatile boolean closed;
    private volatile boolean established;
    private volatile Socket activeSocket;
    private volatile DataOutputStream activeOut;
    private volatile long lastReceivedMs;
    private volatile long lastSentMs;
    private Thread connectThread;
    private ScheduledExecutorService heartbeatExecutor;
    private ExecutorService jukeboxSnapshotExecutor;

    public PaperStreamClient(
            MapGatewayConfig config,
            GatewayWorldState worldState,
            PaperEventListener listener) {
        this(config, worldState, null, listener);
    }

    public PaperStreamClient(
            MapGatewayConfig config,
            GatewayWorldState worldState,
            MeshDiskCache meshCache,
            PaperEventListener listener) {
        this(
                Objects.requireNonNull(config, "config").paperHost(),
                config.paperPort(),
                config.mapGatewaySecret().getBytes(StandardCharsets.UTF_8),
                config.deploymentId(),
                worldState,
                meshCache,
                listener);
    }

    public PaperStreamClient(
            String paperHost,
            int paperPort,
            byte[] sharedSecret,
            String deploymentId,
            GatewayWorldState worldState,
            MeshDiskCache meshCache,
            PaperEventListener listener) {
        this(
                paperHost,
                paperPort,
                sharedSecret,
                deploymentId,
                worldState,
                meshCache,
                listener,
                System::currentTimeMillis,
                DEFAULT_RPC_TIMEOUT_MS,
                DEFAULT_HEARTBEAT_INTERVAL_MS,
                DEFAULT_HEARTBEAT_TIMEOUT_MS,
                DEFAULT_AUTH_TIMEOUT_MS,
                DEFAULT_INITIAL_BACKOFF_MS,
                DEFAULT_MAX_BACKOFF_MS);
    }

    public PaperStreamClient(
            String paperHost,
            int paperPort,
            byte[] sharedSecret,
            String deploymentId,
            GatewayWorldState worldState,
            MeshDiskCache meshCache,
            PaperEventListener listener,
            LongSupplier clockMs,
            long rpcTimeoutMs,
            long heartbeatIntervalMs,
            long heartbeatTimeoutMs,
            long authTimeoutMs,
            long initialBackoffMs,
            long maxBackoffMs) {
        if (paperHost == null || paperHost.isBlank()) {
            throw new IllegalArgumentException("paperHost must not be blank");
        }
        if (paperPort < 1 || paperPort > 65_535) {
            throw new IllegalArgumentException("paperPort out of range 1..65535: " + paperPort);
        }
        if (rpcTimeoutMs <= 0 || heartbeatIntervalMs <= 0 || heartbeatTimeoutMs <= 0 || authTimeoutMs <= 0) {
            throw new IllegalArgumentException("timeouts must be > 0");
        }
        if (initialBackoffMs <= 0 || maxBackoffMs < initialBackoffMs) {
            throw new IllegalArgumentException("invalid backoff range");
        }
        this.paperHost = paperHost.trim();
        this.loopbackAddress = resolveLoopbackAddress(this.paperHost);
        this.paperPort = paperPort;
        this.deploymentId = Objects.requireNonNull(deploymentId, "deploymentId");
        this.auth = new MapGatewayHmacAuth(sharedSecret, deploymentId, MapGatewayHmacAuth.Role.GATEWAY);
        this.worldState = Objects.requireNonNull(worldState, "worldState");
        this.meshCache = meshCache;
        this.listener = listener == null ? NOOP_LISTENER : listener;
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.rpcTimeoutMs = rpcTimeoutMs;
        this.heartbeatIntervalMs = heartbeatIntervalMs;
        this.heartbeatTimeoutMs = heartbeatTimeoutMs;
        this.authTimeoutMs = authTimeoutMs;
        this.initialBackoffMs = initialBackoffMs;
        this.maxBackoffMs = maxBackoffMs;
    }

    public static InetAddress resolveLoopbackAddress(String host) {
        Objects.requireNonNull(host, "host");
        String trimmed = host.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalStateException("paper host must not be blank (fail-closed)");
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(trimmed);
        } catch (UnknownHostException ex) {
            throw new IllegalStateException("paper host cannot be resolved (fail-closed): " + host, ex);
        }
        if (addresses == null || addresses.length == 0) {
            throw new IllegalStateException("paper host resolved no addresses (fail-closed): " + host);
        }
        for (InetAddress address : addresses) {
            if (address == null || !address.isLoopbackAddress()) {
                throw new IllegalStateException(
                        "paper host must be loopback (fail-closed): " + host);
            }
        }
        return addresses[0];
    }

    public synchronized void start() {
        if (closed) {
            throw new IllegalStateException("PaperStreamClient is already closed");
        }
        if (running) {
            return;
        }
        running = true;
        jukeboxSnapshotExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "fugu-map-jukebox-sync");
            t.setDaemon(true);
            return t;
        });
        heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fugu-map-paper-heartbeat");
            t.setDaemon(true);
            return t;
        });
        long tickMs = Math.max(50L, Math.min(1_000L, heartbeatIntervalMs));
        heartbeatExecutor.scheduleWithFixedDelay(this::heartbeatTick, tickMs, tickMs, TimeUnit.MILLISECONDS);
        connectThread = new Thread(this::connectionLoop, "fugu-map-paper-client");
        connectThread.setDaemon(true);
        connectThread.start();
    }

    @Override
    public void close() {
        Thread t;
        ScheduledExecutorService hb;
        ExecutorService jbExec;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            running = false;
            established = false;
            t = connectThread;
            hb = heartbeatExecutor;
            heartbeatExecutor = null;
            jbExec = jukeboxSnapshotExecutor;
            jukeboxSnapshotExecutor = null;
        }
        jukeboxSnapshotGen.incrementAndGet();
        emojiCatalogGen.incrementAndGet();
        failAllPendingRpcs("client_closed");
        closeQuietly(activeSocket);
        if (hb != null) {
            hb.shutdownNow();
        }
        if (jbExec != null) {
            jbExec.shutdownNow();
        }
        if (t != null) {
            t.interrupt();
        }
    }

    public boolean isEstablished() {
        return established && !closed;
    }

    public CompletableFuture<Map<String, String>> callRpc(String method, Map<String, String> fields) {
        if (method == null || method.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("RPC method must not be blank"));
        }
        if (!isEstablished()) {
            return CompletableFuture.failedFuture(new IllegalStateException("paper_disconnected"));
        }
        Map<String, String> req = new LinkedHashMap<>();
        if (fields != null) {
            req.putAll(fields);
        }
        req.put("method", method);
        byte[] payload;
        try {
            payload = GatewayPayloadWire.encodeFields(req);
        } catch (IllegalArgumentException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        String corrId = "rpc-" + rpcSeq.incrementAndGet() + "-" + UUID.randomUUID().toString().substring(0, 8);
        CompletableFuture<Map<String, String>> future = new CompletableFuture<>();
        pendingRpcs.put(corrId, future);
        future.whenComplete((res, ex) -> pendingRpcs.remove(corrId, future));
        future.orTimeout(rpcTimeoutMs, TimeUnit.MILLISECONDS);

        boolean sent = sendEstablishedFrame(MapGatewayStreamCodec.GatewayOp.RPC_REQUEST, corrId, payload);
        if (!sent) {
            pendingRpcs.remove(corrId, future);
            future.completeExceptionally(new IllegalStateException("paper_disconnected"));
        }
        return future;
    }

    @Override
    public DiscordOAuthService.MemberCheckResult verifyByDiscordId(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return new DiscordOAuthService.MemberCheckResult(
                    isEstablished(), false, "INVALID_ARGUMENT", null, null, null, "discordUserId is blank");
        }
        if (!isEstablished()) {
            return new DiscordOAuthService.MemberCheckResult(
                    false, false, "PAPER_UNAVAILABLE", null, null, null, "paper_disconnected");
        }
        try {
            Map<String, String> res = callRpc("identity.memberCheck", Map.of("discordId", discordUserId.trim()))
                    .get(rpcTimeoutMs, TimeUnit.MILLISECONDS);
            if (!"true".equalsIgnoreCase(res.get("ok"))) {
                String err = res.getOrDefault("error", "rpc_error");
                String normalized = err.trim().toLowerCase(Locale.ROOT);
                boolean explicitDenial = EXPLICIT_MEMBER_DENIAL_ERRORS.contains(normalized);
                return new DiscordOAuthService.MemberCheckResult(
                        explicitDenial, false, err, null, null, null, err);
            }
            boolean linked = "true".equalsIgnoreCase(res.get("linked"));
            boolean banned = "true".equalsIgnoreCase(res.get("banned"));
            String status = res.getOrDefault("status", "UNKNOWN");
            UUID mcUuid = parseUuidOrNull(res.get("mcUuid"));
            String mcName = emptyToNull(res.get("mcName"));
            String discordName = emptyToNull(res.get("discordName"));
            String detail = res.getOrDefault("detail", "");
            boolean allowed = linked && !banned && mcUuid != null;
            if (allowed) {
                worldState.registerKnownProfile(mcUuid, mcName == null ? "" : mcName, null);
            }
            return new DiscordOAuthService.MemberCheckResult(
                    true, allowed, banned ? "BANNED" : status, mcUuid, mcName, discordName, detail);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new DiscordOAuthService.MemberCheckResult(
                    false, false, "INTERRUPTED", null, null, null, "interrupted");
        } catch (TimeoutException | ExecutionException ex) {
            return new DiscordOAuthService.MemberCheckResult(
                    false, false, "RPC_FAILED", null, null, null, String.valueOf(ex.getMessage()));
        }
    }

    public List<GatewayWorldState.JukeboxEntry> fetchJukeboxSnapshot() {
        return fetchJukeboxSnapshotInternal(jukeboxSnapshotGen.get());
    }

    private List<GatewayWorldState.JukeboxEntry> fetchJukeboxSnapshotInternal(long expectedGen) {
        if (expectedGen != jukeboxSnapshotGen.get() || !isEstablished()) {
            return List.of();
        }
        try {
            Map<String, String> res = callRpc("jukebox.snapshot", Map.of())
                    .get(rpcTimeoutMs, TimeUnit.MILLISECONDS);
            if (expectedGen != jukeboxSnapshotGen.get() || !isEstablished()) {
                return List.of();
            }
            if (!"true".equalsIgnoreCase(res.get("ok"))) {
                LOG.debug("jukebox.snapshot returned non-ok: {}", res.get("error"));
                return List.of();
            }
            int count = parseIntOrDefault(res.get("count"), -1);
            if (count < 0 || count > FullSyncDecoder.MAX_JUKEBOX_SESSIONS) {
                LOG.warn("jukebox.snapshot returned invalid count: {}", res.get("count"));
                return List.of();
            }
            List<GatewayWorldState.JukeboxEntry> parsed = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String p = "session." + i + ".";
                GatewayWorldState.JukeboxEntry entry = parseJukeboxEntry(res, p);
                if (entry != null) {
                    parsed.add(entry);
                }
            }
            if (expectedGen != jukeboxSnapshotGen.get() || !isEstablished()) {
                return List.of();
            }
            List<GatewayWorldState.JukeboxEntry> previous = worldState.swapJukeboxSessions(parsed);
            dispatchJukeboxSnapshotDiff(previous, parsed, expectedGen);
            return List.copyOf(parsed);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (TimeoutException | ExecutionException | RuntimeException ex) {
            LOG.debug("jukebox.snapshot RPC failed: {}", ex.getMessage());
            return List.of();
        }
    }

    private void dispatchJukeboxSnapshotDiff(
            List<GatewayWorldState.JukeboxEntry> previous,
            List<GatewayWorldState.JukeboxEntry> nextList,
            long expectedGen) {
        if (expectedGen != jukeboxSnapshotGen.get() || !isEstablished()) {
            return;
        }
        Map<String, GatewayWorldState.JukeboxEntry> prevById = new LinkedHashMap<>();
        for (GatewayWorldState.JukeboxEntry prev : previous) {
            prevById.put(prev.sessionId(), prev);
        }
        Map<String, GatewayWorldState.JukeboxEntry> nextById = new LinkedHashMap<>();
        for (GatewayWorldState.JukeboxEntry next : nextList) {
            nextById.put(next.sessionId(), next);
            GatewayWorldState.JukeboxEntry prev = prevById.get(next.sessionId());
            if (prev == null || !prev.equals(next)) {
                try {
                    listener.onJukeboxSync(next);
                } catch (RuntimeException ex) {
                    LOG.warn("onJukeboxSync listener failed: {}", ex.getMessage());
                }
            }
        }
        for (String oldSessionId : prevById.keySet()) {
            if (!nextById.containsKey(oldSessionId)) {
                try {
                    listener.onJukeboxRevoke(oldSessionId, "stopped");
                } catch (RuntimeException ex) {
                    LOG.warn("onJukeboxRevoke listener failed: {}", ex.getMessage());
                }
            }
        }
    }

    /**
     * Wire chunk decoder for emoji entries (B-242e §2.2(A)(B)): reads
     * {@code <prefix>chunkCount} and {@code <prefix>chunk.0..N}, each chunk holding
     * {@code id:name:alias:0|1} entries separated by {@code ';'}. Malformed entries
     * are skipped harmlessly; a missing/invalid/out-of-range count yields an empty list.
     */
    public static List<GatewayWorldState.EmojiMetaEntry> parseEmojiChunks(Map<String, String> fields, String prefix) {
        return tryParseEmojiChunks(fields, prefix).orElse(List.of());
    }

    /**
     * Strict variant of {@link #parseEmojiChunks}: returns empty only when the chunk
     * count is valid ({@code 0 <= count <= }{@value #MAX_EMOJI_CHUNKS}) and every
     * {@code chunk.0..count-1} field is present (a count of 0 is a legitimate empty
     * catalog). Callers that would replace the synced catalog must discard empty
     * results instead of overwriting it with a partial/invalid payload (E-P1-10).
     */
    public static Optional<List<GatewayWorldState.EmojiMetaEntry>> tryParseEmojiChunks(
            Map<String, String> fields, String prefix) {
        if (fields == null) {
            return Optional.empty();
        }
        String safePrefix = prefix == null ? "" : prefix;
        int count = parseIntOrDefault(fields.get(safePrefix + "chunkCount"), -1);
        if (count < 0 || count > MAX_EMOJI_CHUNKS) {
            return Optional.empty();
        }
        for (int i = 0; i < count; i++) {
            if (fields.get(safePrefix + "chunk." + i) == null) {
                return Optional.empty();
            }
        }
        List<GatewayWorldState.EmojiMetaEntry> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (int i = 0; i < count; i++) {
            String chunk = fields.get(safePrefix + "chunk." + i);
            if (chunk == null || chunk.isEmpty()) {
                continue;
            }
            for (String rawEntry : chunk.split(";", -1)) {
                String entry = rawEntry == null ? "" : rawEntry.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                String[] parts = entry.split(":", -1);
                if (parts.length != 4) {
                    continue;
                }
                String id = parts[0].trim();
                String name = parts[1].trim();
                String alias = parts[2].trim();
                String animatedRaw = parts[3].trim();
                if (!EMOJI_ID_PATTERN.matcher(id).matches()
                        || !EMOJI_NAME_PATTERN.matcher(name).matches()
                        || !EMOJI_NAME_PATTERN.matcher(alias).matches()
                        || (!"0".equals(animatedRaw) && !"1".equals(animatedRaw))) {
                    continue;
                }
                if (!seen.add(id)) {
                    continue;
                }
                out.add(new GatewayWorldState.EmojiMetaEntry(id, name, alias, "1".equals(animatedRaw)));
            }
        }
        return Optional.of(List.copyOf(out));
    }

    /** Synchronously fetch the full emoji catalog (`chat.emojis`, viewerUuid="") and apply it. */
    public List<GatewayWorldState.EmojiMetaEntry> fetchEmojiCatalogSnapshot() {
        return fetchEmojiCatalogInternal(emojiCatalogGen.get());
    }

    private List<GatewayWorldState.EmojiMetaEntry> fetchEmojiCatalogInternal(long expectedGen) {
        if (expectedGen != emojiCatalogGen.get() || !isEstablished()) {
            return List.of();
        }
        try {
            Map<String, String> res = callRpc("chat.emojis", Map.of("viewerUuid", ""))
                    .get(rpcTimeoutMs, TimeUnit.MILLISECONDS);
            if (expectedGen != emojiCatalogGen.get() || !isEstablished() || res == null) {
                return List.of();
            }
            if (!"true".equalsIgnoreCase(res.get("ok"))) {
                LOG.debug("chat.emojis returned non-ok: {}", res.get("error"));
                return List.of();
            }
            String version = res.getOrDefault("version", "");
            Optional<List<GatewayWorldState.EmojiMetaEntry>> allOpt = tryParseEmojiChunks(res, "all.");
            if (allOpt.isEmpty()) {
                LOG.warn("discarding chat.emojis response with missing/invalid all.* emoji chunks");
                return List.of();
            }
            List<GatewayWorldState.EmojiMetaEntry> all = allOpt.get();
            synchronized (emojiCatalogApplyLock) {
                if (expectedGen != emojiCatalogGen.get() || !isEstablished()) {
                    return List.of();
                }
                worldState.setEmojiCatalog(version, all);
            }
            try {
                listener.onEmojiCatalogUpdated(version, all);
            } catch (RuntimeException ex) {
                LOG.warn("onEmojiCatalogUpdated listener failed: {}", ex.getMessage());
            }
            return all;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (TimeoutException | ExecutionException | RuntimeException ex) {
            LOG.debug("chat.emojis RPC failed: {}", ex.getMessage());
            return List.of();
        }
    }

    private void triggerAsyncEmojiCatalogSync() {
        long gen = emojiCatalogGen.incrementAndGet();
        ExecutorService exec = jukeboxSnapshotExecutor;
        if (exec == null || exec.isShutdown() || closed) {
            return;
        }
        try {
            exec.execute(() -> {
                if (gen != emojiCatalogGen.get() || !isEstablished()) {
                    return;
                }
                try {
                    fetchEmojiCatalogInternal(gen);
                } catch (RuntimeException ex) {
                    LOG.debug("async emoji catalog sync failed: {}", ex.getMessage());
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Executor is shutting down.
        }
    }

    public void notifyWebViewerJoin(UUID uuid, String name) {
        if (uuid == null || !isEstablished()) {
            return;
        }
        callRpc("web.viewerJoin", Map.of("uuid", uuid.toString(), "name", name == null ? "" : name));
    }

    public void notifyWebViewerLeave(UUID uuid) {
        if (uuid == null || !isEstablished()) {
            return;
        }
        callRpc("web.viewerLeave", Map.of("uuid", uuid.toString()));
    }

    public void syncWebViewers(Map<UUID, String> viewers) {
        if (!isEstablished()) {
            return;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        if (viewers == null || viewers.isEmpty()) {
            fields.put("count", "0");
            callRpc("web.viewersSync", fields);
            return;
        }
        int maxViewers = (GatewayPayloadWire.MAX_FIELDS - 2) / 2;
        int idx = 0;
        for (Map.Entry<UUID, String> e : viewers.entrySet()) {
            if (e.getKey() == null) {
                continue;
            }
            if (idx >= maxViewers) {
                break;
            }
            fields.put("viewer." + idx + ".uuid", e.getKey().toString());
            fields.put("viewer." + idx + ".name", e.getValue() == null ? "" : e.getValue());
            idx++;
        }
        fields.put("count", Integer.toString(idx));
        callRpc("web.viewersSync", fields);
    }

    // ------------------------------------------------------------------ connection lifecycle

    private void connectionLoop() {
        long backoffMs = initialBackoffMs;
        while (running && !closed && !Thread.currentThread().isInterrupted()) {
            boolean reachedEstablished = false;
            try {
                reachedEstablished = runSingleSession();
            } catch (Exception ex) {
                LOG.debug("Paper stream session ended: {}", ex.getMessage());
            }
            if (closed || !running) {
                break;
            }
            if (reachedEstablished) {
                backoffMs = initialBackoffMs;
            } else {
                backoffMs = Math.min(maxBackoffMs, backoffMs * 2L);
            }
            try {
                Thread.sleep(reachedEstablished ? initialBackoffMs : backoffMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private boolean runSingleSession() throws IOException {
        boolean wasEstablished = false;
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(loopbackAddress, paperPort),
                    clampTimeoutMs(Math.min(5_000L, authTimeoutMs)));
            if (!socket.getInetAddress().isLoopbackAddress()) {
                throw new IOException("refused non-loopback peer");
            }
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(clampTimeoutMs(authTimeoutMs));
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            synchronized (writeLock) {
                activeSocket = socket;
                activeOut = out;
            }
            lastReceivedMs = nowMs();
            lastSentMs = nowMs();

            // Phase 1: answer Paper's challenge.
            MapGatewayStreamCodec.Frame paperChallengeFrame = readFrame(in);
            if (paperChallengeFrame == null
                    || paperChallengeFrame.op() != MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE) {
                throw new IOException("expected Paper AUTH_CHALLENGE");
            }
            if (!deploymentId.equals(paperChallengeFrame.deploymentId())) {
                throw new IOException("deploymentId mismatch in Paper challenge");
            }
            MapGatewayHmacAuth.Challenge paperChallenge = new MapGatewayHmacAuth.Challenge(
                    paperChallengeFrame.nonce(),
                    paperChallengeFrame.deploymentId(),
                    paperChallengeFrame.timestampMs(),
                    MapGatewayHmacAuth.Role.PAPER);
            byte[] responderNonce = MapGatewayHmacAuth.generateNonce();
            byte[] ourMac = auth.computeResponse(paperChallenge, responderNonce, nowMs());
            if (!sendHandshakeFrame(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE,
                    paperChallengeFrame.correlationId(), responderNonce, ourMac, EMPTY)) {
                throw new IOException("failed to send AUTH_RESPONSE");
            }

            // Phase 2: issue Gateway challenge and verify Paper's response (rejecting reflection).
            MapGatewayHmacAuth.Challenge ownChallenge = auth.createChallenge(nowMs());
            if (Arrays.equals(ownChallenge.nonce(), paperChallenge.nonce())) {
                throw new IOException("generated nonce collided with peer challenge");
            }
            if (!sendHandshakeFrame(MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE,
                    "gateway-auth", ownChallenge.nonce(), EMPTY, EMPTY, ownChallenge.timestampMs())) {
                throw new IOException("failed to send gateway AUTH_CHALLENGE");
            }
            MapGatewayStreamCodec.Frame paperResponse = readFrame(in);
            if (paperResponse == null
                    || paperResponse.op() != MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE) {
                throw new IOException("expected Paper AUTH_RESPONSE");
            }
            if (!deploymentId.equals(paperResponse.deploymentId())) {
                throw new IOException("deploymentId mismatch in Paper AUTH_RESPONSE");
            }
            if (Arrays.equals(paperResponse.nonce(), ownChallenge.nonce())
                    || Arrays.equals(paperResponse.nonce(), paperChallenge.nonce())
                    || Arrays.equals(paperResponse.mac(), ourMac)) {
                throw new IOException("refused reflected auth challenge/response");
            }
            if (!auth.verifyResponse(ownChallenge, paperResponse.nonce(), paperResponse.mac(), nowMs())) {
                throw new IOException("Paper AUTH_RESPONSE HMAC verification failed");
            }

            // Phase 3: await FULL_SYNC, apply atomically, then send FULL_SYNC_ACK.
            MapGatewayStreamCodec.Frame syncFrame = readUntilFullSync(in);
            FullSyncDecoder.FullSyncSnapshot snapshot = FullSyncDecoder.decode(syncFrame.payload());
            worldState.applyFullSync(snapshot);
            if (!sendHandshakeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK,
                    syncFrame.correlationId(), EMPTY, EMPTY, EMPTY)) {
                throw new IOException("failed to send FULL_SYNC_ACK");
            }
            synchronized (writeLock) {
                established = true;
            }
            wasEstablished = true;
            lastReceivedMs = nowMs();
            lastSentMs = nowMs();
            socket.setSoTimeout(clampTimeoutMs(Math.min(1_000L, heartbeatTimeoutMs)));
            listener.onFullSyncApplied();
            listener.onFullSyncEstablished();
            triggerAsyncJukeboxSnapshot();
            triggerAsyncEmojiCatalogSync();

            // Phase 4: steady state.
            while (running && !closed && !socket.isClosed()) {
                MapGatewayStreamCodec.Frame frame;
                try {
                    frame = readFrame(in);
                } catch (SocketTimeoutException timeout) {
                    if (nowMs() - lastReceivedMs > heartbeatTimeoutMs) {
                        throw new IOException("Paper heartbeat timeout");
                    }
                    continue;
                }
                if (frame == null) {
                    break;
                }
                lastReceivedMs = nowMs();
                if (!deploymentId.equals(frame.deploymentId())) {
                    throw new IOException("foreign deploymentId frame");
                }
                handleSteadyFrame(frame);
            }
        } finally {
            synchronized (writeLock) {
                established = false;
                if (activeSocket == socket) {
                    activeSocket = null;
                    activeOut = null;
                }
            }
            jukeboxSnapshotGen.incrementAndGet();
            emojiCatalogGen.incrementAndGet();
            failAllPendingRpcs("paper_disconnected");
            closeQuietly(socket);
            if (wasEstablished) {
                try {
                    listener.onPaperDisconnected();
                } catch (RuntimeException ex) {
                    LOG.warn("onPaperDisconnected listener failed: {}", ex.getMessage());
                }
            }
        }
        return wasEstablished;
    }

    private void triggerAsyncJukeboxSnapshot() {
        long gen = jukeboxSnapshotGen.incrementAndGet();
        ExecutorService exec = jukeboxSnapshotExecutor;
        if (exec == null || exec.isShutdown() || closed) {
            return;
        }
        try {
            exec.execute(() -> fetchJukeboxSnapshotForGen(gen));
        } catch (RejectedExecutionException ignored) {
            // Executor is shutting down.
        }
    }

    private void fetchJukeboxSnapshotForGen(long gen) {
        if (gen != jukeboxSnapshotGen.get() || !isEstablished()) {
            return;
        }
        try {
            fetchJukeboxSnapshotInternal(gen);
        } catch (RuntimeException ex) {
            LOG.debug("async jukebox snapshot failed: {}", ex.getMessage());
        }
    }

    private MapGatewayStreamCodec.Frame readUntilFullSync(DataInputStream in) throws IOException {
        long deadline = nowMs() + authTimeoutMs;
        while (running && !closed) {
            MapGatewayStreamCodec.Frame frame = readFrame(in);
            if (frame == null) {
                throw new EOFException("stream closed before FULL_SYNC");
            }
            lastReceivedMs = nowMs();
            if (!deploymentId.equals(frame.deploymentId())) {
                throw new IOException("foreign deploymentId before FULL_SYNC");
            }
            if (frame.op() == MapGatewayStreamCodec.GatewayOp.FULL_SYNC) {
                return frame;
            }
            if (frame.op() == MapGatewayStreamCodec.GatewayOp.HEARTBEAT) {
                if (nowMs() > deadline) {
                    throw new IOException("timed out waiting for FULL_SYNC");
                }
                continue;
            }
            throw new IOException("unexpected frame before FULL_SYNC: " + frame.op());
        }
        throw new IOException("closed before FULL_SYNC");
    }

    private void handleSteadyFrame(MapGatewayStreamCodec.Frame frame) throws IOException {
        switch (frame.op()) {
            case HEARTBEAT -> {
                // Liveness timestamp already updated.
            }
            case FULL_SYNC -> {
                FullSyncDecoder.FullSyncSnapshot snapshot = FullSyncDecoder.decode(frame.payload());
                worldState.applyFullSync(snapshot);
                sendEstablishedFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, frame.correlationId(), EMPTY);
                listener.onFullSyncApplied();
                triggerAsyncJukeboxSnapshot();
                triggerAsyncEmojiCatalogSync();
            }
            case DELTA_STATE -> handleDeltaState(frame.payload());
            case MESH_DELTA -> handleMeshDelta(frame.correlationId(), frame.payload());
            case REVOCATION -> handleRevocation(frame.payload());
            case RPC_REQUEST -> handleInboundRpcRequest(frame);
            case RPC_RESPONSE -> handleRpcResponse(frame);
            case AUTH_CHALLENGE, AUTH_RESPONSE ->
                throw new IOException("unexpected auth frame in steady state: " + frame.op());
            case FULL_SYNC_ACK -> {
                // Ignore.
            }
        }
    }

    private void handleDeltaState(byte[] payload) {
        if (payload.length >= 4 && ByteBuffer.wrap(payload).getInt(0) == MapProtocolConstants.MAGIC_FMA2) {
            try {
                MapActorDeltaCodec.Frame fma2 = MapActorDeltaCodec.decode(payload);
                worldState.applyFma2Delta(fma2);
                listener.onActorDeltaUpdated(fma2.frameTimeMs());
            } catch (RuntimeException ex) {
                LOG.warn("ignored malformed FMA2 delta: {}", ex.getMessage());
            }
            return;
        }
        try {
            Map<String, String> fields = GatewayPayloadWire.decodeFields(payload);
            String kind = fields.get("_kind");
            if ("pov_revoked".equals(kind)) {
                UUID viewer = parseUuidOrNull(fields.get("viewerUuid"));
                UUID target = parseUuidOrNull(fields.get("targetUuid"));
                String reason = fields.getOrDefault("reason", "");
                if ("target_offline".equals(reason) && target != null) {
                    worldState.removeActor(target);
                }
                if (viewer != null && target != null) {
                    listener.onPovRevoked(viewer, target, reason);
                }
            } else if ("motion".equals(kind)) {
                UUID actor = parseUuidOrNull(fields.get("actorUuid"));
                if (actor != null) {
                    listener.onActorMotion(
                            actor,
                            fields.getOrDefault("op", ""),
                            fields.getOrDefault("motionId", ""),
                            parseFloatOrDefault(fields.get("speed"), 1.0f),
                            parseIntOrDefault(fields.get("hitstopFrames"), 0),
                            fields.getOrDefault("targets", ""));
                }
            } else if ("jukebox_sync".equals(kind)) {
                GatewayWorldState.JukeboxEntry entry = parseJukeboxEntry(fields, "");
                if (entry != null) {
                    worldState.upsertJukeboxSession(entry);
                    listener.onJukeboxSync(entry);
                }
            } else if ("jukebox_revoke".equals(kind)) {
                String sessionId = emptyToNull(fields.get("sessionId"));
                if (sessionId != null) {
                    String reason = fields.getOrDefault("reason", "");
                    worldState.removeJukeboxSession(sessionId);
                    listener.onJukeboxRevoke(sessionId, reason);
                }
            } else if ("chat".equals(kind)) {
                String sourceRaw = fields.get("source");
                String source = (sourceRaw == null || sourceRaw.isBlank()) ? "MC" : sourceRaw;
                String senderName = fields.getOrDefault("senderName", "");
                String message = fields.getOrDefault("message", "");
                long timestampMs = parseLongOrDefault(fields.get("timestampMs"), nowMs());
                worldState.appendChatHistory(source, senderName, message, timestampMs);
                listener.onChatBroadcast(source, senderName, message, timestampMs);
            } else if ("emoji_catalog".equals(kind)) {
                String version = fields.getOrDefault("version", "");
                Optional<List<GatewayWorldState.EmojiMetaEntry>> entriesOpt = tryParseEmojiChunks(fields, "");
                if (entriesOpt.isEmpty()) {
                    LOG.warn("discarding emoji_catalog delta with missing/invalid chunks");
                } else {
                    List<GatewayWorldState.EmojiMetaEntry> entries = entriesOpt.get();
                    // Invalidate any in-flight chat.emojis fetch, then apply atomically
                    // under the same lock the fetch path re-validates its generation in.
                    emojiCatalogGen.incrementAndGet();
                    synchronized (emojiCatalogApplyLock) {
                        worldState.setEmojiCatalog(version, entries);
                    }
                    listener.onEmojiCatalogUpdated(version, entries);
                }
            } else if ("whisper.deliver".equals(fields.get("method"))) {
                dispatchWhisper(fields);
            }
        } catch (RuntimeException ex) {
            LOG.warn("ignored malformed DELTA_STATE field payload: {}", ex.getMessage());
        }
    }

    private void handleMeshDelta(String correlationId, byte[] payload) {
        String worldName = resolveMeshWorldName(correlationId);
        if (worldName == null) {
            LOG.warn("discarding MESH_DELTA with invalid correlationId '{}'", correlationId);
            return;
        }
        try {
            MapMesh3DCodec.Payload decoded = MapMesh3DCodec.decode(payload);
            if (meshCache != null) {
                meshCache.put(worldName, decoded.chunkX(), decoded.sectionY(), decoded.chunkZ(),
                        decoded.sectionRev(), payload);
            }
            listener.onMeshDelta(worldName, decoded.chunkX(), decoded.sectionY(), decoded.chunkZ(),
                    decoded.sectionRev(), payload.clone());
        } catch (Exception ex) {
            LOG.warn("ignored invalid MESH_DELTA: {}", ex.getMessage());
        }
    }

    private void handleRevocation(byte[] payload) {
        try {
            Map<String, String> fields = GatewayPayloadWire.decodeFields(payload);
            UUID mcUuid = parseUuidOrNull(fields.get("mcUuid"));
            String discordId = fields.getOrDefault("discordId", "");
            String reason = fields.getOrDefault("reason", "");
            long occurredAtMs = parseLongOrDefault(fields.get("occurredAtMs"), 0L);
            listener.onIdentityRevoked(mcUuid, discordId, reason, occurredAtMs);
        } catch (RuntimeException ex) {
            LOG.warn("ignored malformed REVOCATION: {}", ex.getMessage());
        }
    }

    private void handleInboundRpcRequest(MapGatewayStreamCodec.Frame frame) {
        try {
            Map<String, String> fields = GatewayPayloadWire.decodeFields(frame.payload());
            if ("whisper.deliver".equals(fields.get("method"))) {
                dispatchWhisper(fields);
                sendEstablishedFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, frame.correlationId(),
                        GatewayPayloadWire.encodeFields(Map.of("ok", "true")));
            }
        } catch (RuntimeException ex) {
            LOG.warn("ignored malformed inbound RPC_REQUEST: {}", ex.getMessage());
        }
    }

    private void dispatchWhisper(Map<String, String> fields) {
        UUID targetUuid = parseUuidOrNull(fields.get("targetUuid"));
        if (targetUuid != null) {
            listener.onWebWhisper(
                    fields.getOrDefault("fromName", ""),
                    targetUuid,
                    fields.getOrDefault("message", ""));
        }
    }

    private void handleRpcResponse(MapGatewayStreamCodec.Frame frame) {
        CompletableFuture<Map<String, String>> pending = pendingRpcs.remove(frame.correlationId());
        if (pending == null) {
            return;
        }
        try {
            Map<String, String> fields = GatewayPayloadWire.decodeFields(frame.payload());
            pending.complete(Collections.unmodifiableMap(fields));
        } catch (RuntimeException ex) {
            pending.completeExceptionally(ex);
        }
    }

    private void heartbeatTick() {
        if (!running || closed) {
            return;
        }
        long now = nowMs();
        if (established && now - lastReceivedMs > heartbeatTimeoutMs) {
            LOG.warn("Paper heartbeat timeout exceeded ({}ms), closing socket", heartbeatTimeoutMs);
            closeQuietly(activeSocket);
            return;
        }
        if (established && now - lastSentMs >= heartbeatIntervalMs) {
            sendEstablishedFrame(MapGatewayStreamCodec.GatewayOp.HEARTBEAT, "heartbeat", EMPTY);
        }
    }

    // ------------------------------------------------------------------ framing & helpers

    private static GatewayWorldState.JukeboxEntry parseJukeboxEntry(Map<String, String> fields, String prefix) {
        String sessionId = emptyToNull(fields.get(prefix + "sessionId"));
        String mode = emptyToNull(fields.get(prefix + "mode"));
        UUID ownerUuid = parseUuidOrNull(fields.get(prefix + "ownerUuid"));
        String world = emptyToNull(fields.get(prefix + "world"));
        if (world == null) {
            world = emptyToNull(fields.get(prefix + "worldName"));
        }
        if (sessionId == null || mode == null || ownerUuid == null || !MeshDiskCache.isValidWorldName(world)) {
            return null;
        }
        double x = parseFiniteDoubleOrDefault(fields.get(prefix + "x"), Double.NaN);
        double y = parseFiniteDoubleOrDefault(fields.get(prefix + "y"), Double.NaN);
        double z = parseFiniteDoubleOrDefault(fields.get(prefix + "z"), Double.NaN);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        double maxRange = parseFiniteDoubleOrDefault(fields.get(prefix + "maxRange"), 0d);
        if (maxRange < 0d) {
            maxRange = 0d;
        }
        String ownerName = fields.getOrDefault(prefix + "ownerName", "");
        String title = fields.containsKey(prefix + "title")
                ? fields.getOrDefault(prefix + "title", "")
                : fields.getOrDefault(prefix + "trackTitle", "");
        String artist = fields.getOrDefault(prefix + "artist", "");
        String audioHash = fields.getOrDefault(prefix + "audioHash", "");
        String coverHash = fields.getOrDefault(prefix + "coverHash", "");
        long positionMs = Math.max(0L, parseLongOrDefault(fields.get(prefix + "positionMs"), 0L));
        long durationMs = Math.max(0L, parseLongOrDefault(fields.get(prefix + "durationMs"), 0L));
        boolean paused = "true".equalsIgnoreCase(fields.get(prefix + "paused"));
        return new GatewayWorldState.JukeboxEntry(
                sessionId, mode, ownerUuid, ownerName, world,
                x, y, z, maxRange, title, artist, audioHash, coverHash, positionMs, durationMs, paused);
    }

    private boolean sendHandshakeFrame(MapGatewayStreamCodec.GatewayOp op, String correlationId,
            byte[] nonce, byte[] mac, byte[] payload) {
        return sendHandshakeFrame(op, correlationId, nonce, mac, payload, nowMs());
    }

    private boolean sendHandshakeFrame(MapGatewayStreamCodec.GatewayOp op, String correlationId,
            byte[] nonce, byte[] mac, byte[] payload, long timestampMs) {
        byte[] encoded = MapGatewayStreamCodec.encode(new MapGatewayStreamCodec.Frame(
                op, sequence.getAndIncrement(), timestampMs, deploymentId,
                correlationId == null || correlationId.isEmpty() ? "fugu-map-gateway" : correlationId,
                nonce, mac, payload));
        synchronized (writeLock) {
            return writeEncodedLocked(encoded);
        }
    }

    private boolean sendEstablishedFrame(MapGatewayStreamCodec.GatewayOp op, String correlationId, byte[] payload) {
        byte[] encoded = MapGatewayStreamCodec.encode(new MapGatewayStreamCodec.Frame(
                op, sequence.getAndIncrement(), nowMs(), deploymentId,
                correlationId == null || correlationId.isEmpty() ? "fugu-map-gateway" : correlationId,
                EMPTY, EMPTY, payload == null ? EMPTY : payload));
        synchronized (writeLock) {
            if (!established || closed) {
                return false;
            }
            boolean ok = writeEncodedLocked(encoded);
            if (ok) {
                lastSentMs = nowMs();
            }
            return ok;
        }
    }

    private boolean writeEncodedLocked(byte[] encoded) {
        DataOutputStream out = activeOut;
        Socket socket = activeSocket;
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

    private MapGatewayStreamCodec.Frame readFrame(DataInputStream in) throws IOException {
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

    private void failAllPendingRpcs(String reason) {
        IOException ex = new IOException(reason);
        for (var entry : pendingRpcs.entrySet()) {
            CompletableFuture<Map<String, String>> future = pendingRpcs.remove(entry.getKey());
            if (future != null) {
                future.completeExceptionally(ex);
            }
        }
    }

    static String resolveMeshWorldName(String correlationId) {
        if (correlationId == null || !correlationId.startsWith("mesh:")) {
            return null;
        }
        String candidate = correlationId.substring("mesh:".length());
        return MeshDiskCache.isValidWorldName(candidate) ? candidate : null;
    }

    private static UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String emptyToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static double parseFiniteDoubleOrDefault(String raw, double fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            double v = Double.parseDouble(raw.trim());
            return Double.isFinite(v) ? v : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static float parseFloatOrDefault(String raw, float fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            float v = Float.parseFloat(raw.trim());
            return Float.isFinite(v) ? v : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int parseIntOrDefault(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static long parseLongOrDefault(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int clampTimeoutMs(long ms) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, ms));
    }

    private long nowMs() {
        return Math.max(0L, clockMs.getAsLong());
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Best effort.
            }
        }
    }
}
