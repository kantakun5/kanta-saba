package dev.fugu.map.gateway;

import dev.fugu.map.gateway.auth.CsrfGuard;
import dev.fugu.map.gateway.auth.DiscordOAuthService;
import dev.fugu.map.gateway.auth.SessionCookieSigner;
import dev.fugu.map.gateway.auth.SessionStore;
import dev.fugu.map.gateway.config.MapGatewayConfig;
import dev.fugu.map.gateway.config.SecretLoader;
import dev.fugu.map.gateway.http.MapHttpRouter;
import dev.fugu.map.gateway.http.MapHttpWsServer;
import dev.fugu.map.gateway.http.StaticAssetRegistry;
import dev.fugu.map.gateway.http.WebSocketFrame;
import dev.fugu.map.gateway.http.WebSocketHub;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import dev.fugu.map.gateway.paper.PaperStreamClient;
import dev.fugu.map.gateway.proxy.BlockTextureProxy;
import dev.fugu.map.gateway.proxy.EmojiProxy;
import dev.fugu.map.gateway.proxy.JukeboxProxy;
import dev.fugu.map.gateway.proxy.MeshDiskCache;
import dev.fugu.map.gateway.proxy.SkinProxy;
import dev.fugu.map.gateway.proxy.UiTexturePack;
import dev.fugu.map.gateway.proxy.VanillaTextureArrayPacker;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Standalone Fugu Map Gateway entrypoint (B-242d).
 * Enforces loopback-only binding/upstreams, Fail-Closed config/auth, and clean lifecycle shutdown.
 */
public final class MapGatewayMain implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(MapGatewayMain.class);

    private final MapGatewayConfig config;
    private final SessionStore sessionStore;
    private final SessionCookieSigner cookieSigner;
    private final CsrfGuard csrfGuard;
    private final GatewayWorldState worldState;
    private final MeshDiskCache meshCache;
    private final VanillaTextureArrayPacker.PackedTextureArray packedTextures;
    private final UiTexturePack uiTextures;
    private final PaperStreamClient paperClient;
    private final BlockTextureProxy blockTextureProxy;
    private final SkinProxy skinProxy;
    private final EmojiProxy emojiProxy;
    private final JukeboxProxy jukeboxProxy;
    private final DiscordOAuthService oauthService;
    private final WebSocketHub wsHub;
    private final MapHttpRouter router;
    private final MapHttpWsServer httpWsServer;

    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final CountDownLatch shutdownLatch = new CountDownLatch(1);
    private ScheduledExecutorService scheduler;

    public MapGatewayMain(MapGatewayConfig config) throws IOException {
        Objects.requireNonNull(config, "config");
        this.config = ensureEffectiveDevSecrets(config);
        this.config.validateOrThrow();
        verifyLoopbackHost("publicHost", this.config.publicHost());
        verifyLoopbackHost("paperHost", this.config.paperHost());
        verifyLoopbackUrl("mediaGatewayBaseUrl", this.config.mediaGatewayBaseUrl());

        SessionStore createdStore = new SessionStore(this.config.sessionsDbPath());
        PaperStreamClient createdPaperClient = null;
        WebSocketHub createdWsHub = null;
        MapHttpWsServer createdServer = null;
        try {
            this.sessionStore = createdStore;
            this.cookieSigner = new SessionCookieSigner(this.config.cookieSigningSecret());
            this.csrfGuard = new CsrfGuard(this.config.normalizedPublicOrigin());
            this.worldState = new GatewayWorldState();
            this.worldState.setAllowedEmojiIds(this.config.allowedEmojiIds());
            this.meshCache = new MeshDiskCache(
                    this.config.cacheDir().resolve("meshes"),
                    this.config.meshDiskCacheMaxBytes());
            this.packedTextures = new VanillaTextureArrayPacker().build(this.config.minecraftClientJarPath());
            this.uiTextures = UiTexturePack.buildWithAutoDetect(this.config.minecraftClientJarPath());
            LOG.info("Loaded {} UI textures (extractedFromJar={})",
                    this.uiTextures.names().size(), this.uiTextures.extractedFromJar());

            AtomicReference<WebSocketHub> hubRef = new AtomicReference<>();
            PaperStreamClient.PaperEventListener listener = new PaperStreamClient.PaperEventListener() {
                @Override
                public void onFullSyncApplied() {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.onPaperFullSyncApplied();
                    }
                }

                @Override
                public void onFullSyncEstablished() {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.onPaperFullSyncEstablished();
                    }
                }

                @Override
                public void onPaperDisconnected() {
                    LOG.warn("Paper stream disconnected (Fail-Closed active)");
                }

                @Override
                public void onActorDeltaUpdated(long frameTimeMs) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.broadcastActorDeltas();
                    }
                }

                @Override
                public void onMeshDelta(String worldName, int chunkX, int sectionY, int chunkZ, int sectionRev,
                        byte[] fm3dBytes) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.broadcastMeshDelta(worldName, chunkX, sectionY, chunkZ, fm3dBytes);
                    }
                }

                @Override
                public void onPovRevoked(UUID viewerUuid, UUID targetUuid, String reason) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.sendPovRevoked(viewerUuid, targetUuid, reason);
                    }
                }

                @Override
                public void onActorMotion(UUID actorUuid, String op, String motionId, float speed, int hitstopFrames,
                        String targets) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.broadcastMotion(actorUuid, op, motionId, speed, hitstopFrames, targets);
                    }
                }

                @Override
                public void onChatBroadcast(String source, String senderName, String message, long timestampMs) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.broadcastChat(source, senderName, message, timestampMs);
                    }
                }

                @Override
                public void onEmojiCatalogUpdated(String version,
                        List<GatewayWorldState.EmojiMetaEntry> entries) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.broadcastEmojiCatalog(version);
                    }
                }

                @Override
                public void onWebWhisper(String fromName, UUID targetUuid, String message) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.deliverWhisper(fromName, targetUuid, message);
                    }
                }

                @Override
                public void onJukeboxSync(GatewayWorldState.JukeboxEntry entry) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.broadcastJukeboxSync(entry);
                    }
                }

                @Override
                public void onJukeboxRevoke(String sessionId, String reason) {
                    WebSocketHub hub = hubRef.get();
                    if (hub != null) {
                        hub.broadcastJukeboxRevoke(sessionId, reason);
                    }
                }

                @Override
                public void onIdentityRevoked(UUID mcUuid, String discordId, String reason, long occurredAtMs) {
                    WebSocketHub hub = hubRef.get();
                    String closeReason = reason == null || reason.isBlank() ? "identity_revoked" : reason;
                    if (mcUuid != null) {
                        List<String> revoked = createdStore.revokeByMcUuid(mcUuid);
                        if (hub != null) {
                            hub.disconnectBySessionIds(revoked, WebSocketFrame.CLOSE_AUTH_REVOKED, closeReason);
                            hub.disconnectByMcUuid(mcUuid, WebSocketFrame.CLOSE_AUTH_REVOKED, closeReason);
                        }
                    }
                    if (discordId != null && !discordId.isBlank()) {
                        List<String> revoked = createdStore.revokeByDiscordId(discordId);
                        if (hub != null) {
                            hub.disconnectBySessionIds(revoked, WebSocketFrame.CLOSE_AUTH_REVOKED, closeReason);
                        }
                    }
                }
            };

            createdPaperClient = new PaperStreamClient(this.config, this.worldState, this.meshCache, listener);
            this.paperClient = createdPaperClient;
            this.blockTextureProxy = new BlockTextureProxy(this.config);
            this.skinProxy = new SkinProxy(this.worldState);
            this.emojiProxy = new EmojiProxy(this.worldState);
            this.jukeboxProxy = new JukeboxProxy(this.config, this.paperClient);
            this.oauthService = new DiscordOAuthService(this.config, this.sessionStore, this.cookieSigner, this.paperClient);
            createdWsHub = new WebSocketHub(this.config, this.sessionStore, this.worldState, this.meshCache, this.paperClient);
            this.wsHub = createdWsHub;
            hubRef.set(createdWsHub);

            StaticAssetRegistry staticAssets = StaticAssetRegistry.defaultClasspath();
            this.router = new MapHttpRouter(
                    this.config,
                    staticAssets,
                    this.sessionStore,
                    this.cookieSigner,
                    this.oauthService,
                    this.csrfGuard,
                    this.worldState,
                    this.paperClient,
                    this.meshCache,
                    this.packedTextures,
                    this.blockTextureProxy,
                    this.skinProxy,
                    this.emojiProxy,
                    this.jukeboxProxy,
                    this.wsHub,
                    this.uiTextures);
            createdServer = new MapHttpWsServer(this.config, this.router, this.wsHub);
            this.httpWsServer = createdServer;
        } catch (Throwable t) {
            closeQuietly(createdServer);
            closeQuietly(createdWsHub);
            closeQuietly(createdPaperClient);
            closeQuietly(createdStore);
            throw t;
        }
    }

    private static MapGatewayConfig ensureEffectiveDevSecrets(MapGatewayConfig rawConfig) {
        if (rawConfig.production()) {
            return rawConfig;
        }
        boolean needCookieSecret = rawConfig.cookieSigningSecret().length == 0;
        boolean needGatewaySecret = rawConfig.mapGatewaySecret().isBlank();
        if (!needCookieSecret && !needGatewaySecret) {
            return rawConfig;
        }
        Path dataDir = resolveDevDataDir(rawConfig.sessionsDbPath(), rawConfig.cacheDir());
        MapGatewayConfig.Builder builder = rawConfig.toBuilder();
        if (needCookieSecret) {
            builder.cookieSigningSecret(SecretLoader.loadOrCreateCookieSigningSecret(
                    dataDir.resolve("cookie-signing.secret"), false));
        }
        if (needGatewaySecret) {
            builder.mapGatewaySecret(SecretLoader.loadOrCreateTextSecret(
                    dataDir.resolve("map-gateway-internal.secret"), false, "map-gateway-internal.secret"));
        }
        return builder.build();
    }

    private static Path resolveDevDataDir(Path sessionsDbPath, Path cacheDir) {
        if (sessionsDbPath != null && sessionsDbPath.getParent() != null) {
            return sessionsDbPath.getParent();
        }
        if (cacheDir != null && cacheDir.getParent() != null) {
            return cacheDir.getParent();
        }
        return Path.of("map-gateway");
    }

    public synchronized void start() throws IOException {
        if (closed.get() || !started.compareAndSet(false, true)) {
            return;
        }
        httpWsServer.start();
        paperClient.start();
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fugu-map-gateway-maintenance");
            t.setDaemon(true);
            return t;
        });
        long reverifySweepMs = Math.min(60_000L, Math.max(5_000L, config.reverifyIntervalMs() / 5L));
        scheduler.scheduleWithFixedDelay(
                this::runReverifySafe,
                reverifySweepMs,
                reverifySweepMs,
                TimeUnit.MILLISECONDS);
        scheduler.scheduleWithFixedDelay(
                this::purgeExpiredSafe,
                TimeUnit.MINUTES.toMillis(10),
                TimeUnit.MINUTES.toMillis(10),
                TimeUnit.MILLISECONDS);
        LOG.info("FuguMapGateway started on {}:{} (deployment={})",
                config.publicHost(), httpWsServer.localPort(), config.deploymentId());
    }

    public int localPort() {
        return httpWsServer.localPort();
    }

    public void awaitShutdown() throws InterruptedException {
        shutdownLatch.await();
    }

    private void runReverifySafe() {
        try {
            wsHub.runPeriodicReverify(System.currentTimeMillis());
        } catch (RuntimeException ex) {
            LOG.warn("Periodic reverify sweep failed: {}", ex.getMessage());
        }
    }

    private void purgeExpiredSafe() {
        try {
            int purged = sessionStore.purgeExpired(System.currentTimeMillis());
            if (purged > 0) {
                LOG.debug("Purged {} expired sessions", purged);
            }
        } catch (RuntimeException ex) {
            LOG.warn("Session purge failed: {}", ex.getMessage());
        }
    }

    @Override
    public synchronized void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        closeQuietly(httpWsServer);
        closeQuietly(wsHub);
        closeQuietly(paperClient);
        closeQuietly(sessionStore);
        shutdownLatch.countDown();
    }

    public static void main(String[] args) throws Exception {
        MapGatewayConfig cfg = MapGatewayConfig.fromArgsAndEnv(args, System.getenv());
        try (MapGatewayMain gateway = new MapGatewayMain(cfg)) {
            Thread hook = new Thread(gateway::close, "fugu-map-gateway-shutdown");
            Runtime.getRuntime().addShutdownHook(hook);
            gateway.start();
            gateway.awaitShutdown();
        }
    }

    private static void verifyLoopbackUrl(String label, String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalStateException(label + " must not be blank (fail-closed)");
        }
        URI uri = URI.create(rawUrl.trim());
        verifyLoopbackHost(label, uri.getHost());
    }

    private static void verifyLoopbackHost(String label, String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalStateException(label + " host must not be blank (fail-closed)");
        }
        String clean = host.trim();
        if (clean.startsWith("[") && clean.endsWith("]") && clean.length() > 2) {
            clean = clean.substring(1, clean.length() - 1);
        }
        try {
            InetAddress[] addrs = InetAddress.getAllByName(clean);
            if (addrs == null || addrs.length == 0) {
                throw new IllegalStateException(label + " resolved to no addresses (fail-closed): " + host);
            }
            for (InetAddress addr : addrs) {
                if (!addr.isLoopbackAddress()) {
                    throw new IllegalStateException(
                            label + " must resolve exclusively to loopback (fail-closed): " + host);
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException(label + " cannot be resolved (fail-closed): " + host, ex);
        }
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignored) {
                // best effort
            }
        }
    }
}
