package dev.fugu.map.gateway.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.fugu.map.gateway.auth.DiscordOAuthService;
import dev.fugu.map.gateway.auth.SessionStore;
import dev.fugu.map.gateway.config.MapGatewayConfig;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import dev.fugu.map.gateway.paper.PaperStreamClient;
import dev.fugu.map.gateway.proxy.MeshDiskCache;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WebSocket connection registry, DoS limiter, fan-out broadcaster, and periodic re-verifier.
 */
public final class WebSocketHub implements AutoCloseable {
    public static final int MAX_GLOBAL_HARD_CAP = 128;
    private static final long MAX_SUBSCRIBE_COORD = 2_000_000L;
    private static final long CLOSE_ALL_DEADLINE_MS = 150L;

    private static final Logger LOG = LoggerFactory.getLogger(WebSocketHub.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Settings(
            int maxWsPerUser,
            int maxWsGlobal,
            int maxChunkSubscribeRadius,
            int maxChunkSubscribeChangesPerSec,
            long reverifyIntervalMs,
            long sessionTtlMs,
            long sessionMaxLifetimeMs) {
        public Settings {
            maxWsPerUser = Math.max(1, maxWsPerUser);
            maxWsGlobal = Math.min(MAX_GLOBAL_HARD_CAP, Math.max(1, maxWsGlobal));
            maxChunkSubscribeRadius = Math.max(1, maxChunkSubscribeRadius);
            maxChunkSubscribeChangesPerSec = Math.max(1, maxChunkSubscribeChangesPerSec);
            reverifyIntervalMs = Math.max(1L, reverifyIntervalMs);
            sessionTtlMs = Math.max(1L, sessionTtlMs);
            sessionMaxLifetimeMs = Math.max(sessionTtlMs, sessionMaxLifetimeMs);
        }

        public static Settings fromConfig(MapGatewayConfig config) {
            Objects.requireNonNull(config, "config");
            return new Settings(
                    config.maxWsPerUser(),
                    config.maxWsGlobal(),
                    config.maxChunkSubscribeRadius(),
                    config.maxChunkSubscribeChangesPerSec(),
                    config.reverifyIntervalMs(),
                    config.sessionTtlMs(),
                    config.sessionMaxLifetimeMs());
        }
    }

    public interface SessionBackend {
        Optional<SessionStore.WebSession> findValidSession(String sessionId, long nowMs);
        Optional<SessionStore.WebSession> markVerified(String sessionId, long verifiedAtMs);
        boolean revokeSession(String sessionId);
        List<SessionStore.WebSession> findSessionsNeedingReverify(long nowMs, long reverifyIntervalMs);
    }

    public interface WorldStateBackend {
        byte[] encodeProjectedFma2ForViewer(UUID viewerMcUuid, String worldFilter, long nowMs);
        boolean canViewerUsePov(UUID viewerMcUuid, UUID targetMcUuid);
        boolean canViewerSeeMotion(UUID viewerMcUuid, UUID actorMcUuid);
        List<?> projectActorsForViewer(UUID viewerMcUuid, long nowMs);
        List<?> snapshotParties();
        List<?> snapshotEvents();
        List<GatewayWorldState.JukeboxEntry> projectJukeboxForViewer(UUID viewerMcUuid);
        Map<String, Long> snapshotChunkRevisions();

        default List<GatewayWorldState.ChatHistoryEntry> snapshotChatHistory() {
            return List.of();
        }
    }

    public interface MeshCacheBackend {
        List<byte[]> listInRadius(String world, int centerCx, int centerCz, int radius);
    }

    public interface PaperBackend {
        boolean isEstablished();
        DiscordOAuthService.MemberCheckResult verifyByDiscordId(String discordUserId);
        void notifyWebViewerJoin(UUID mcUuid, String mcName);
        void notifyWebViewerLeave(UUID mcUuid);
        void syncWebViewers(Map<UUID, String> viewers);
    }

    public record SlotReservation(String reservationId, UUID mcUuid) {
    }

    public record ConnectedViewer(UUID mcUuid, String mcName) {
        public ConnectedViewer {
            Objects.requireNonNull(mcUuid, "mcUuid");
            mcName = mcName == null ? "" : mcName;
        }
    }

    private final Settings settings;
    private final SessionBackend sessionBackend;
    private final WorldStateBackend worldStateBackend;
    private final MeshCacheBackend meshCacheBackend;
    private final PaperBackend paperBackend;
    private final LongSupplier clockMs;
    private final ExecutorService asyncExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final ExecutorService viewerNotifyExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fugu-map-viewer-notify");
        t.setDaemon(true);
        return t;
    });

    private final Object registryLock = new Object();
    private final Map<String, WebSocketConnection> connectionsById = new ConcurrentHashMap<>();
    private final Map<UUID, Set<WebSocketConnection>> connectionsByUser = new HashMap<>();
    private final Set<UUID> notifiedViewerUsers = new HashSet<>();
    private final Map<String, UUID> pendingReservations = new HashMap<>();
    private volatile boolean shuttingDown = false;

    public WebSocketHub(
            MapGatewayConfig config,
            SessionStore sessionStore,
            GatewayWorldState worldState,
            MeshDiskCache meshCache,
            PaperStreamClient paperClient) {
        this(config, sessionStore, worldState, meshCache, paperClient, System::currentTimeMillis);
    }

    public WebSocketHub(
            MapGatewayConfig config,
            SessionStore sessionStore,
            GatewayWorldState worldState,
            MeshDiskCache meshCache,
            PaperStreamClient paperClient,
            LongSupplier clockMs) {
        this(
                Settings.fromConfig(config),
                adaptSessionStore(Objects.requireNonNull(sessionStore, "sessionStore")),
                adaptWorldState(Objects.requireNonNull(worldState, "worldState")),
                adaptMeshCache(Objects.requireNonNull(meshCache, "meshCache")),
                adaptPaperClient(Objects.requireNonNull(paperClient, "paperClient")),
                clockMs);
    }

    WebSocketHub(
            Settings settings,
            SessionBackend sessionBackend,
            WorldStateBackend worldStateBackend,
            MeshCacheBackend meshCacheBackend,
            PaperBackend paperBackend,
            LongSupplier clockMs) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.sessionBackend = Objects.requireNonNull(sessionBackend, "sessionBackend");
        this.worldStateBackend = Objects.requireNonNull(worldStateBackend, "worldStateBackend");
        this.meshCacheBackend = Objects.requireNonNull(meshCacheBackend, "meshCacheBackend");
        this.paperBackend = Objects.requireNonNull(paperBackend, "paperBackend");
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
    }

    private static SessionBackend adaptSessionStore(SessionStore store) {
        return new SessionBackend() {
            @Override
            public Optional<SessionStore.WebSession> findValidSession(String sessionId, long nowMs) {
                return store.findValidSession(sessionId, nowMs);
            }

            @Override
            public Optional<SessionStore.WebSession> markVerified(String sessionId, long verifiedAtMs) {
                return store.markVerified(sessionId, verifiedAtMs);
            }

            @Override
            public boolean revokeSession(String sessionId) {
                return store.revokeSession(sessionId);
            }

            @Override
            public List<SessionStore.WebSession> findSessionsNeedingReverify(long nowMs, long reverifyIntervalMs) {
                return store.findSessionsNeedingReverify(nowMs, reverifyIntervalMs);
            }
        };
    }

    private static WorldStateBackend adaptWorldState(GatewayWorldState worldState) {
        return new WorldStateBackend() {
            @Override
            public byte[] encodeProjectedFma2ForViewer(UUID viewerMcUuid, String worldFilter, long nowMs) {
                return worldState.encodeProjectedFma2ForViewer(viewerMcUuid, worldFilter, nowMs);
            }

            @Override
            public boolean canViewerUsePov(UUID viewerMcUuid, UUID targetMcUuid) {
                return worldState.canViewerUsePov(viewerMcUuid, targetMcUuid);
            }

            @Override
            public boolean canViewerSeeMotion(UUID viewerMcUuid, UUID actorMcUuid) {
                return worldState.canViewerSeeMotion(viewerMcUuid, actorMcUuid);
            }

            @Override
            public List<?> projectActorsForViewer(UUID viewerMcUuid, long nowMs) {
                return worldState.projectActorsForViewer(viewerMcUuid, nowMs);
            }

            @Override
            public List<?> snapshotParties() {
                return worldState.snapshotParties();
            }

            @Override
            public List<?> snapshotEvents() {
                return worldState.snapshotEvents();
            }

            @Override
            public List<GatewayWorldState.JukeboxEntry> projectJukeboxForViewer(UUID viewerMcUuid) {
                return worldState.projectJukeboxForViewer(viewerMcUuid);
            }

            @Override
            public Map<String, Long> snapshotChunkRevisions() {
                return worldState.snapshotChunkRevisions();
            }

            @Override
            public List<GatewayWorldState.ChatHistoryEntry> snapshotChatHistory() {
                return worldState.snapshotChatHistory();
            }
        };
    }

    private static MeshCacheBackend adaptMeshCache(MeshDiskCache cache) {
        return (world, centerCx, centerCz, radius) -> {
            List<MeshDiskCache.MeshEntry> entries = cache.listInRadius(world, centerCx, centerCz, radius);
            if (entries == null || entries.isEmpty()) {
                return List.of();
            }
            List<byte[]> out = new ArrayList<>(entries.size());
            for (MeshDiskCache.MeshEntry entry : entries) {
                if (entry != null && entry.fm3dBytes() != null) {
                    out.add(entry.fm3dBytes());
                }
            }
            return out;
        };
    }

    private static PaperBackend adaptPaperClient(PaperStreamClient client) {
        return new PaperBackend() {
            @Override
            public boolean isEstablished() {
                return client.isEstablished();
            }

            @Override
            public DiscordOAuthService.MemberCheckResult verifyByDiscordId(String discordUserId) {
                return client.verifyByDiscordId(discordUserId);
            }

            @Override
            public void notifyWebViewerJoin(UUID mcUuid, String mcName) {
                client.notifyWebViewerJoin(mcUuid, mcName);
            }

            @Override
            public void notifyWebViewerLeave(UUID mcUuid) {
                client.notifyWebViewerLeave(mcUuid);
            }

            @Override
            public void syncWebViewers(Map<UUID, String> viewers) {
                client.syncWebViewers(viewers);
            }
        };
    }

    public Settings settings() {
        return settings;
    }

    public int activeConnectionCount() {
        synchronized (registryLock) {
            return connectionsById.size();
        }
    }

    public Optional<SlotReservation> tryReserveSlot(UUID mcUuid) {
        Objects.requireNonNull(mcUuid, "mcUuid");
        synchronized (registryLock) {
            if (shuttingDown) {
                return Optional.empty();
            }
            int globalCount = connectionsById.size() + pendingReservations.size();
            if (globalCount >= settings.maxWsGlobal()) {
                return Optional.empty();
            }
            int userActive = connectionsByUser.getOrDefault(mcUuid, Set.of()).size();
            int userPending = 0;
            for (UUID pendingUser : pendingReservations.values()) {
                if (mcUuid.equals(pendingUser)) {
                    userPending++;
                }
            }
            if (userActive + userPending >= settings.maxWsPerUser()) {
                return Optional.empty();
            }
            String id = UUID.randomUUID().toString();
            pendingReservations.put(id, mcUuid);
            return Optional.of(new SlotReservation(id, mcUuid));
        }
    }

    public void releaseReservation(SlotReservation reservation) {
        if (reservation == null) {
            return;
        }
        synchronized (registryLock) {
            pendingReservations.remove(reservation.reservationId());
        }
    }

    public void serveConnection(
            SlotReservation reservation,
            SessionStore.WebSession session,
            Socket socket,
            InputStream in,
            OutputStream out) {
        Objects.requireNonNull(reservation, "reservation");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(socket, "socket");
        Objects.requireNonNull(in, "in");
        Objects.requireNonNull(out, "out");

        WebSocketConnection conn = new WebSocketConnection(
                session.sessionId(),
                session.mcUuid(),
                session.mcName() == null ? "" : session.mcName(),
                session.discordUserId() == null ? "" : session.discordUserId(),
                session.lastVerifiedMs(),
                socket,
                out);

        boolean rejectShuttingDown = false;
        synchronized (registryLock) {
            pendingReservations.remove(reservation.reservationId());
            if (shuttingDown) {
                rejectShuttingDown = true;
            } else {
                connectionsById.put(conn.connectionId(), conn);
                connectionsByUser.computeIfAbsent(conn.mcUuid(), k -> new HashSet<>()).add(conn);
            }
        }
        if (rejectShuttingDown) {
            conn.close(WebSocketFrame.CLOSE_GOING_AWAY, "server_shutdown");
            return;
        }

        try {
            // Post-registration TOCTOU check: closes the gap between HTTP upgrade auth and registry insertion.
            if (sessionBackend.findValidSession(session.sessionId(), clockMs.getAsLong()).isEmpty()) {
                conn.close(WebSocketFrame.CLOSE_AUTH_REVOKED, "session_revoked");
                return;
            }
            synchronized (registryLock) {
                if (isConnectionRegisteredLocked(conn) && !shuttingDown && notifiedViewerUsers.add(conn.mcUuid())) {
                    submitViewerNotify(() -> paperBackend.notifyWebViewerJoin(conn.mcUuid(), conn.mcName()));
                }
            }
            sendHello(conn);
            if (paperBackend.isEstablished()) {
                sendStateSnapshot(conn);
            }
            readLoop(conn, in);
        } finally {
            unregisterConnection(conn);
        }
    }

    private void readLoop(WebSocketConnection conn, InputStream in) {
        try {
            while (!conn.isClosed()) {
                WebSocketFrame.Message msg = WebSocketFrame.readMessage(
                        in,
                        true,
                        WebSocketFrame.MAX_CLIENT_PAYLOAD_BYTES,
                        ctrl -> {
                            if (ctrl.opcode() == WebSocketFrame.OPCODE_PING) {
                                conn.sendPong(ctrl.payload());
                            }
                        });
                if (msg == null) {
                    break;
                }
                if (msg.isClose()) {
                    conn.close(WebSocketFrame.CLOSE_NORMAL, "client_close");
                    break;
                }
                if (msg.isPing()) {
                    conn.sendPong(msg.payload());
                    continue;
                }
                if (msg.isPong()) {
                    continue;
                }
                if (msg.isBinary()) {
                    sendError(conn, "binary_not_accepted");
                    continue;
                }
                if (msg.isText()) {
                    handleClientTextMessage(conn, msg.text());
                }
            }
        } catch (WebSocketFrame.WebSocketProtocolException ex) {
            conn.close(ex.closeCode(), ex.errorCode());
        } catch (IOException ex) {
            conn.closeQuietly();
        }
    }

    private boolean isConnectionRegisteredLocked(WebSocketConnection conn) {
        return connectionsById.get(conn.connectionId()) == conn && !conn.isClosed();
    }

    private void unregisterConnection(WebSocketConnection conn) {
        synchronized (registryLock) {
            connectionsById.remove(conn.connectionId());
            Set<WebSocketConnection> userConns = connectionsByUser.get(conn.mcUuid());
            if (userConns != null) {
                userConns.remove(conn);
                if (userConns.isEmpty()) {
                    connectionsByUser.remove(conn.mcUuid());
                    if (notifiedViewerUsers.remove(conn.mcUuid()) && !shuttingDown) {
                        submitViewerNotify(() -> paperBackend.notifyWebViewerLeave(conn.mcUuid()));
                    }
                }
            }
        }
        conn.closeQuietly();
    }

    private void handleClientTextMessage(WebSocketConnection conn, String text) {
        JsonNode root;
        try {
            root = MAPPER.readTree(text);
        } catch (Exception ex) {
            sendError(conn, "invalid_json");
            return;
        }
        if (root == null || !root.isObject() || !root.has("type") || !root.get("type").isTextual()) {
            sendError(conn, "missing_type");
            return;
        }
        String type = root.get("type").asText();
        switch (type) {
            case "subscribe_chunks" -> handleSubscribeChunks(conn, root);
            case "pov_start" -> handlePovStart(conn, root);
            case "pov_stop" -> conn.clearPov();
            case "jukebox_listen" -> handleJukeboxListen(conn, root);
            case "ping" -> handlePing(conn, root);
            default -> sendError(conn, "unknown_message_type");
        }
    }

    private void handleSubscribeChunks(WebSocketConnection conn, JsonNode root) {
        String world = root.path("world").asText("").trim();
        JsonNode cxNode = root.get("cx");
        JsonNode czNode = root.get("cz");
        JsonNode radiusNode = root.get("radius");
        if (!MeshDiskCache.isValidWorldName(world)
                || cxNode == null || !cxNode.isIntegralNumber() || !cxNode.canConvertToInt()
                || czNode == null || !czNode.isIntegralNumber() || !czNode.canConvertToInt()
                || radiusNode == null || !radiusNode.isIntegralNumber() || !radiusNode.canConvertToInt()) {
            sendError(conn, "invalid_subscribe_params");
            return;
        }
        int cx = cxNode.asInt();
        int cz = czNode.asInt();
        int radius = radiusNode.asInt();
        if (Math.abs((long) cx) > MAX_SUBSCRIBE_COORD || Math.abs((long) cz) > MAX_SUBSCRIBE_COORD) {
            sendError(conn, "invalid_subscribe_params");
            return;
        }
        if (radius < 1 || radius > settings.maxChunkSubscribeRadius()) {
            sendError(conn, "invalid_subscribe_radius");
            return;
        }
        long nowMs = clockMs.getAsLong();
        if (!conn.tryAcquireSubscribeRate(nowMs, settings.maxChunkSubscribeChangesPerSec())) {
            sendError(conn, "rate_limited");
            return;
        }
        long expectedGen = conn.setSubscription(world, cx, cz, radius);
        submitAsync(() -> {
            if (conn.isClosed() || conn.subscriptionGeneration() != expectedGen) {
                return;
            }
            List<byte[]> meshes = meshCacheBackend.listInRadius(world, cx, cz, radius);
            if (meshes == null) {
                return;
            }
            for (byte[] fm3d : meshes) {
                if (conn.isClosed() || conn.subscriptionGeneration() != expectedGen) {
                    break;
                }
                if (fm3d != null && fm3d.length > 0 && fm3d.length <= WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES) {
                    if (!conn.sendBinaryMeshBackfill(fm3d, expectedGen, 10_000L)) {
                        break;
                    }
                }
            }
        });
    }

    private void handlePovStart(WebSocketConnection conn, JsonNode root) {
        String targetRaw = root.path("targetUuid").asText("").trim();
        String mode = root.path("mode").asText("3P").trim();
        if (!"1P".equals(mode) && !"3P".equals(mode)) {
            sendError(conn, "invalid_pov_mode");
            return;
        }
        UUID targetUuid;
        try {
            targetUuid = UUID.fromString(targetRaw);
        } catch (IllegalArgumentException ex) {
            sendError(conn, "invalid_target_uuid");
            return;
        }
        if (!worldStateBackend.canViewerUsePov(conn.mcUuid(), targetUuid)) {
            conn.clearPov();
            sendPovRevokedJson(conn, targetUuid, "unauthorized");
            sendError(conn, "pov_denied");
            return;
        }
        conn.setPov(targetUuid, mode);
    }

    private void handleJukeboxListen(WebSocketConnection conn, JsonNode root) {
        String sessionId = root.path("sessionId").asText("").trim();
        if (sessionId.isEmpty()) {
            conn.setListeningJukeboxSessionId(null);
            return;
        }
        Optional<GatewayWorldState.JukeboxEntry> visibleEntry = findVisibleJukebox(conn.mcUuid(), sessionId);
        if (visibleEntry.isEmpty()) {
            if (sessionId.equals(conn.listeningJukeboxSessionId())) {
                conn.setListeningJukeboxSessionId(null);
            }
            sendJukeboxRevokeJson(conn, sessionId, "unauthorized");
            return;
        }
        GatewayWorldState.JukeboxEntry entry = visibleEntry.get();
        if ("VANILLA_DISC".equalsIgnoreCase(entry.mode())) {
            if (sessionId.equals(conn.listeningJukeboxSessionId())) {
                conn.setListeningJukeboxSessionId(null);
            }
            sendJukeboxRevokeJson(conn, sessionId, "not_playable");
            return;
        }
        conn.markJukeboxSessionVisible(entry.sessionId());
        conn.setListeningJukeboxSessionId(entry.sessionId());
        sendJson(conn, buildJukeboxSyncNode(entry, clockMs.getAsLong()));
    }

    private void handlePing(WebSocketConnection conn, JsonNode root) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "pong");
        if (root.has("t")) {
            node.set("t", root.get("t"));
        }
        node.put("serverTimeMs", clockMs.getAsLong());
        sendJson(conn, node);
    }

    private void sendHello(WebSocketConnection conn) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "hello");
        node.put("mcUuid", conn.mcUuid().toString());
        node.put("mcName", conn.mcName());
        node.put("serverTimeMs", clockMs.getAsLong());
        node.put("maxSubscribeRadius", settings.maxChunkSubscribeRadius());
        node.put("paperConnected", paperBackend.isEstablished());
        sendJson(conn, node);
    }

    private void sendStateSnapshot(WebSocketConnection conn) {
        long nowMs = clockMs.getAsLong();
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "state");
        node.put("serverTimeMs", nowMs);
        node.set("actors", MAPPER.valueToTree(safeList(worldStateBackend.projectActorsForViewer(conn.mcUuid(), nowMs))));
        node.set("parties", MAPPER.valueToTree(safeList(worldStateBackend.snapshotParties())));
        node.set("events", MAPPER.valueToTree(safeList(worldStateBackend.snapshotEvents())));
        List<GatewayWorldState.JukeboxEntry> visibleJukeboxes = worldStateBackend.projectJukeboxForViewer(conn.mcUuid());
        List<String> visibleJukeboxIds = new ArrayList<>();
        if (visibleJukeboxes != null) {
            for (GatewayWorldState.JukeboxEntry entry : visibleJukeboxes) {
                if (entry != null && entry.sessionId() != null && !entry.sessionId().isBlank()) {
                    visibleJukeboxIds.add(entry.sessionId());
                }
            }
        }
        conn.replaceKnownJukeboxSessionIds(visibleJukeboxIds);
        node.set("jukebox", MAPPER.valueToTree(safeList(visibleJukeboxes)));
        Map<String, Long> revs = worldStateBackend.snapshotChunkRevisions();
        node.set("chunkRevisions", MAPPER.valueToTree(revs == null ? Map.of() : revs));
        List<GatewayWorldState.ChatHistoryEntry> recentChats;
        try {
            recentChats = worldStateBackend.snapshotChatHistory();
        } catch (RuntimeException ex) {
            recentChats = List.of();
        }
        node.set("recentChats", MAPPER.valueToTree(recentChats == null ? List.of() : recentChats));
        sendJson(conn, node);
    }

    public void onPaperFullSyncApplied() {
        for (WebSocketConnection conn : snapshotConnections()) {
            if (!conn.isClosed()) {
                enforceViewerVisibility(conn, "visibility_changed");
                sendStateSnapshot(conn);
            }
        }
    }

    public void onPaperFullSyncEstablished() {
        Map<UUID, String> viewers = new LinkedHashMap<>();
        synchronized (registryLock) {
            for (WebSocketConnection conn : connectionsById.values()) {
                if (!conn.isClosed()) {
                    viewers.putIfAbsent(conn.mcUuid(), conn.mcName());
                }
            }
            notifiedViewerUsers.clear();
            notifiedViewerUsers.addAll(viewers.keySet());
            if (!viewers.isEmpty() && !shuttingDown) {
                submitViewerNotify(() -> paperBackend.syncWebViewers(viewers));
            }
        }
    }

    public void broadcastActorDeltas() {
        if (!paperBackend.isEstablished()) {
            return;
        }
        long nowMs = clockMs.getAsLong();
        for (WebSocketConnection conn : snapshotConnections()) {
            if (conn.isClosed()) {
                continue;
            }
            String subscribedWorld = conn.subscribedWorld();
            if (subscribedWorld != null && !subscribedWorld.isBlank()) {
                byte[] fma2 = worldStateBackend.encodeProjectedFma2ForViewer(conn.mcUuid(), subscribedWorld, nowMs);
                if (fma2 != null && fma2.length > 0 && fma2.length <= WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES) {
                    conn.sendBinaryFma2(fma2);
                }
            }
            enforceViewerVisibility(conn, "visibility_changed");
        }
    }

    public void broadcastMeshDelta(String world, int cx, int sy, int cz, byte[] fm3d) {
        if (fm3d == null || fm3d.length == 0 || fm3d.length > WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES) {
            return;
        }
        for (WebSocketConnection conn : snapshotConnections()) {
            if (conn.isClosed()) {
                continue;
            }
            long gen = conn.subscriptionGenIfSubscribed(world, cx, cz);
            if (gen >= 0L) {
                conn.sendBinaryMeshDelta(fm3d, gen);
            }
        }
    }

    public void sendPovRevoked(UUID viewerUuid, UUID targetUuid, String reason) {
        if (viewerUuid == null) {
            return;
        }
        for (WebSocketConnection conn : snapshotUserConnections(viewerUuid)) {
            UUID active = conn.povTargetUuid();
            if (targetUuid == null || active == null || targetUuid.equals(active)) {
                conn.clearPov();
            }
            sendPovRevokedJson(conn, targetUuid, reason);
            checkAndRevokeInvisibleJukebox(conn, reason == null || reason.isBlank() ? "visibility_changed" : reason);
        }
    }

    public void broadcastMotion(UUID actorUuid, String op, String motionId, float speed, int hitstopFrames,
            String targets) {
        if (actorUuid == null) {
            return;
        }
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "motion");
        node.put("actorUuid", actorUuid.toString());
        node.put("op", op == null ? "" : op);
        node.put("motionId", motionId == null ? "" : motionId);
        node.put("speed", speed);
        node.put("hitstopFrames", hitstopFrames);
        node.put("targets", targets == null ? "" : targets);
        String json = serializeSafe(node);
        if (json == null) {
            return;
        }
        for (WebSocketConnection conn : snapshotConnections()) {
            if (!conn.isClosed() && worldStateBackend.canViewerSeeMotion(conn.mcUuid(), actorUuid)) {
                conn.sendText(json);
            }
        }
    }

    public void deliverWhisper(String fromName, UUID targetUuid, String message) {
        if (targetUuid == null) {
            return;
        }
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "whisper");
        node.put("fromName", fromName == null ? "" : fromName);
        node.put("message", message == null ? "" : message);
        String json = serializeSafe(node);
        if (json == null) {
            return;
        }
        for (WebSocketConnection conn : snapshotUserConnections(targetUuid)) {
            if (!conn.isClosed()) {
                conn.sendText(json);
            }
        }
    }

    public void broadcastChat(String source, String senderName, String message, long timestampMs) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "chat");
        node.put("source", (source == null || source.isBlank()) ? "MC" : source);
        node.put("senderName", senderName == null ? "" : senderName);
        node.put("message", message == null ? "" : message);
        node.put("timestampMs", timestampMs);
        String json = serializeSafe(node);
        if (json == null) {
            return;
        }
        for (WebSocketConnection conn : snapshotConnections()) {
            if (!conn.isClosed()) {
                conn.sendText(json);
            }
        }
    }

    public void broadcastEmojiCatalog(String version) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "emoji_catalog");
        node.put("version", version == null ? "" : version);
        String json = serializeSafe(node);
        if (json == null) {
            return;
        }
        for (WebSocketConnection conn : snapshotConnections()) {
            if (!conn.isClosed()) {
                conn.sendText(json);
            }
        }
    }

    /** Distinct authenticated Web viewers (one entry per member, across tabs), sorted by name. */
    public List<ConnectedViewer> snapshotConnectedViewers() {
        Map<UUID, String> byUuid = new LinkedHashMap<>();
        synchronized (registryLock) {
            for (WebSocketConnection conn : connectionsById.values()) {
                if (conn != null && !conn.isClosed() && conn.mcUuid() != null) {
                    byUuid.putIfAbsent(conn.mcUuid(), conn.mcName() == null ? "" : conn.mcName());
                }
            }
        }
        List<ConnectedViewer> out = new ArrayList<>(byUuid.size());
        byUuid.forEach((uuid, name) -> out.add(new ConnectedViewer(uuid, name)));
        out.sort((a, b) -> {
            int byName = String.CASE_INSENSITIVE_ORDER.compare(a.mcName(), b.mcName());
            return byName != 0 ? byName : a.mcUuid().compareTo(b.mcUuid());
        });
        return List.copyOf(out);
    }

    public void broadcastJukeboxSync(GatewayWorldState.JukeboxEntry entry) {
        if (entry == null) {
            return;
        }
        String json = serializeSafe(buildJukeboxSyncNode(entry, clockMs.getAsLong()));
        if (json == null) {
            return;
        }
        for (WebSocketConnection conn : snapshotConnections()) {
            if (conn.isClosed()) {
                continue;
            }
            boolean visible = findVisibleJukebox(conn.mcUuid(), entry.sessionId()).isPresent();
            String listeningId = conn.listeningJukeboxSessionId();
            if (visible) {
                if (listeningId == null || entry.sessionId().equals(listeningId)) {
                    conn.markJukeboxSessionVisible(entry.sessionId());
                    conn.sendText(json);
                }
            } else if (entry.sessionId().equals(listeningId)) {
                revokeJukeboxForViewer(conn, entry.sessionId(), "visibility_changed");
            }
        }
    }

    public void broadcastJukeboxRevoke(String sessionId, String reason) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "jukebox_revoke");
        node.put("sessionId", sessionId);
        node.put("reason", reason == null ? "" : reason);
        String json = serializeSafe(node);
        if (json == null) {
            return;
        }
        for (WebSocketConnection conn : snapshotConnections()) {
            if (conn.consumeRevocableJukeboxSession(sessionId) && !conn.isClosed()) {
                conn.sendText(json);
            }
        }
    }

    public void revokeJukeboxForViewer(UUID viewerUuid, String sessionId, String reason) {
        if (viewerUuid == null || sessionId == null || sessionId.isBlank()) {
            return;
        }
        for (WebSocketConnection conn : snapshotUserConnections(viewerUuid)) {
            revokeJukeboxForViewer(conn, sessionId, reason);
        }
    }

    private void revokeJukeboxForViewer(WebSocketConnection conn, String sessionId, String reason) {
        if (sessionId != null) {
            conn.consumeRevocableJukeboxSession(sessionId);
        } else {
            conn.setListeningJukeboxSessionId(null);
        }
        if (!conn.isClosed()) {
            sendJukeboxRevokeJson(conn, sessionId, reason);
        }
    }

    public void disconnectBySessionIds(Collection<String> sessionIds, int closeCode, String reason) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return;
        }
        Set<String> targets = new HashSet<>(sessionIds);
        List<WebSocketConnection> closing = new ArrayList<>();
        for (WebSocketConnection conn : snapshotConnections()) {
            if (targets.contains(conn.sessionId()) && conn.initiateClose(closeCode, reason)) {
                closing.add(conn);
            }
        }
        finishCloseAll(closing, CLOSE_ALL_DEADLINE_MS);
    }

    public void disconnectByMcUuid(UUID mcUuid, int closeCode, String reason) {
        if (mcUuid == null) {
            return;
        }
        List<WebSocketConnection> closing = new ArrayList<>();
        for (WebSocketConnection conn : snapshotUserConnections(mcUuid)) {
            if (conn.initiateClose(closeCode, reason)) {
                closing.add(conn);
            }
        }
        finishCloseAll(closing, CLOSE_ALL_DEADLINE_MS);
    }

    public void runPeriodicReverify(long nowMs) {
        List<SessionStore.WebSession> due = sessionBackend.findSessionsNeedingReverify(nowMs, settings.reverifyIntervalMs());
        if (due != null) {
            for (SessionStore.WebSession session : due) {
                if (session == null) {
                    continue;
                }
                try {
                    reverifySingleSession(session, nowMs);
                } catch (RuntimeException ex) {
                    LOG.warn("Reverify failed for mcUuid {}: {}", session.mcUuid(), ex.getMessage());
                }
            }
        }

        for (WebSocketConnection conn : snapshotConnections()) {
            try {
                if (sessionBackend.findValidSession(conn.sessionId(), nowMs).isEmpty()) {
                    conn.close(WebSocketFrame.CLOSE_AUTH_REVOKED, "session_revoked");
                } else if (!paperBackend.isEstablished()
                        && nowMs - conn.lastVerifiedMs() >= settings.reverifyIntervalMs()) {
                    conn.close(WebSocketFrame.CLOSE_AUTH_REVOKED, "paper_unavailable_reverify_expired");
                }
            } catch (RuntimeException ex) {
                LOG.warn("Connection reverify check failed for {}: {}", conn.connectionId(), ex.getMessage());
            }
        }
    }

    private void reverifySingleSession(SessionStore.WebSession session, long nowMs) {
        if (!paperBackend.isEstablished()) {
            disconnectBySessionIds(
                    List.of(session.sessionId()),
                    WebSocketFrame.CLOSE_AUTH_REVOKED,
                    "paper_unavailable_reverify_expired");
            return;
        }
        DiscordOAuthService.MemberCheckResult res;
        try {
            res = paperBackend.verifyByDiscordId(session.discordUserId());
        } catch (RuntimeException ex) {
            LOG.warn("Reverify RPC failed for mcUuid {}: {}", session.mcUuid(), ex.getMessage());
            disconnectBySessionIds(
                    List.of(session.sessionId()),
                    WebSocketFrame.CLOSE_AUTH_REVOKED,
                    "paper_unavailable_reverify_expired");
            return;
        }
        if (res == null || !res.paperAvailable()) {
            disconnectBySessionIds(
                    List.of(session.sessionId()),
                    WebSocketFrame.CLOSE_AUTH_REVOKED,
                    "paper_unavailable_reverify_expired");
            return;
        }
        if (!res.allowed() || res.mcUuid() == null || !res.mcUuid().equals(session.mcUuid())) {
            sessionBackend.revokeSession(session.sessionId());
            disconnectBySessionIds(
                    List.of(session.sessionId()),
                    WebSocketFrame.CLOSE_AUTH_REVOKED,
                    res.allowed() ? "identity_changed" : "identity_revoked");
            return;
        }
        sessionBackend.markVerified(session.sessionId(), nowMs);
        for (WebSocketConnection conn : snapshotConnections()) {
            if (session.sessionId().equals(conn.sessionId())) {
                conn.setLastVerifiedMs(nowMs);
            }
        }
    }

    public void closeAll(int closeCode, String reason) {
        List<WebSocketConnection> closing = new ArrayList<>();
        synchronized (registryLock) {
            notifiedViewerUsers.clear();
        }
        for (WebSocketConnection conn : snapshotConnections()) {
            if (conn.initiateClose(closeCode, reason)) {
                closing.add(conn);
            }
        }
        finishCloseAll(closing, CLOSE_ALL_DEADLINE_MS);
    }

    @Override
    public void close() {
        shuttingDown = true;
        closeAll(WebSocketFrame.CLOSE_GOING_AWAY, "server_shutdown");
        viewerNotifyExecutor.shutdownNow();
        asyncExecutor.shutdownNow();
    }

    private void enforceViewerVisibility(WebSocketConnection conn, String reason) {
        UUID povTarget = conn.povTargetUuid();
        if (povTarget != null && !worldStateBackend.canViewerUsePov(conn.mcUuid(), povTarget)) {
            conn.clearPov();
            sendPovRevokedJson(conn, povTarget, reason);
        }
        checkAndRevokeInvisibleJukebox(conn, reason);
    }

    private void checkAndRevokeInvisibleJukebox(WebSocketConnection conn, String reason) {
        String listeningId = conn.listeningJukeboxSessionId();
        if (listeningId == null || listeningId.isBlank()) {
            return;
        }
        if (findVisibleJukebox(conn.mcUuid(), listeningId).isEmpty()) {
            revokeJukeboxForViewer(conn, listeningId, reason);
        }
    }

    private Optional<GatewayWorldState.JukeboxEntry> findVisibleJukebox(UUID viewerMcUuid, String sessionId) {
        List<GatewayWorldState.JukeboxEntry> visible = worldStateBackend.projectJukeboxForViewer(viewerMcUuid);
        if (visible == null || visible.isEmpty()) {
            return Optional.empty();
        }
        for (GatewayWorldState.JukeboxEntry entry : visible) {
            if (entry != null && sessionId.equals(entry.sessionId())) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    private ObjectNode buildJukeboxSyncNode(GatewayWorldState.JukeboxEntry entry, long serverTimeMs) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "jukebox_sync");
        node.put("sessionId", entry.sessionId());
        node.put("mode", entry.mode());
        node.put("ownerUuid", entry.ownerUuid().toString());
        node.put("ownerName", entry.ownerName());
        node.put("worldName", entry.worldName());
        node.put("x", entry.x());
        node.put("y", entry.y());
        node.put("z", entry.z());
        node.put("maxRange", entry.maxRange());
        node.put("trackTitle", entry.trackTitle());
        node.put("artist", entry.artist());
        node.put("positionMs", entry.positionMs());
        node.put("durationMs", entry.durationMs());
        node.put("paused", entry.paused());
        node.put("playing", !entry.paused());
        node.put("serverTimeMs", serverTimeMs);
        return node;
    }

    private void finishCloseAll(List<WebSocketConnection> closing, long totalBudgetMs) {
        if (closing.isEmpty()) {
            return;
        }
        long deadlineNs = System.nanoTime() + totalBudgetMs * 1_000_000L;
        for (WebSocketConnection conn : closing) {
            long remainingMs = Math.max(0L, (deadlineNs - System.nanoTime()) / 1_000_000L);
            conn.finishClose(remainingMs);
        }
    }

    private List<WebSocketConnection> snapshotConnections() {
        synchronized (registryLock) {
            return new ArrayList<>(connectionsById.values());
        }
    }

    private List<WebSocketConnection> snapshotUserConnections(UUID mcUuid) {
        synchronized (registryLock) {
            Set<WebSocketConnection> set = connectionsByUser.get(mcUuid);
            return set == null ? List.of() : new ArrayList<>(set);
        }
    }

    private void sendPovRevokedJson(WebSocketConnection conn, UUID targetUuid, String reason) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "pov_revoked");
        node.put("targetUuid", targetUuid == null ? "" : targetUuid.toString());
        node.put("reason", reason == null ? "" : reason);
        sendJson(conn, node);
    }

    private void sendJukeboxRevokeJson(WebSocketConnection conn, String sessionId, String reason) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "jukebox_revoke");
        node.put("sessionId", sessionId == null ? "" : sessionId);
        node.put("reason", reason == null ? "" : reason);
        sendJson(conn, node);
    }

    private void sendError(WebSocketConnection conn, String code) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "error");
        node.put("code", code == null ? "error" : code);
        sendJson(conn, node);
    }

    private void sendJson(WebSocketConnection conn, ObjectNode node) {
        String json = serializeSafe(node);
        if (json != null) {
            conn.sendText(json);
        }
    }

    private static String serializeSafe(ObjectNode node) {
        try {
            return MAPPER.writeValueAsString(node);
        } catch (Exception ex) {
            return null;
        }
    }

    private static List<?> safeList(List<?> list) {
        return list == null ? List.of() : list;
    }

    private void submitAsync(Runnable task) {
        if (shuttingDown) {
            return;
        }
        try {
            asyncExecutor.execute(task);
        } catch (RuntimeException ignored) {
            // shutting down
        }
    }

    private void submitViewerNotify(Runnable task) {
        if (shuttingDown) {
            return;
        }
        try {
            viewerNotifyExecutor.execute(task);
        } catch (RuntimeException ignored) {
            // shutting down
        }
    }
}
