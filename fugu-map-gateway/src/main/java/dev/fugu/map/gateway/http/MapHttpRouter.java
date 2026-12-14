package dev.fugu.map.gateway.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.fugu.map.gateway.auth.CsrfGuard;
import dev.fugu.map.gateway.auth.DiscordOAuthService;
import dev.fugu.map.gateway.auth.SessionCookieSigner;
import dev.fugu.map.gateway.auth.SessionStore;
import dev.fugu.map.gateway.config.MapGatewayConfig;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import dev.fugu.map.gateway.paper.PaperStreamClient;
import dev.fugu.map.gateway.proxy.BlockTextureProxy;
import dev.fugu.map.gateway.proxy.EmojiProxy;
import dev.fugu.map.gateway.proxy.JukeboxProxy;
import dev.fugu.map.gateway.proxy.MeshDiskCache;
import dev.fugu.map.gateway.proxy.ProxyResponse;
import dev.fugu.map.gateway.proxy.SkinProxy;
import dev.fugu.map.gateway.proxy.UiTexturePack;
import dev.fugu.map.gateway.proxy.VanillaTextureArrayPacker;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * HTTP and WebSocket upgrade router enforcing host normalization, /map/* isolation,
 * strict CSP/security headers, OAuth/session gates, CSRF 3-header checks, and Fail-Closed states.
 */
public final class MapHttpRouter {
    public static final String CSP_VALUE =
            "default-src 'self'; img-src 'self' data: blob:; connect-src 'self' wss:; "
                    + "script-src 'self'; style-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'self'";

    private static final Set<String> ALLOWED_FONT_FILES = Set.of(
            "ibm-plex-sans-jp-japanese-400-normal.woff2",
            "ibm-plex-sans-jp-japanese-600-normal.woff2",
            "ibm-plex-sans-jp-japanese-700-normal.woff2",
            "ibm-plex-sans-jp-latin-400-normal.woff2",
            "ibm-plex-sans-jp-latin-600-normal.woff2",
            "ibm-plex-sans-jp-latin-700-normal.woff2",
            "ibm-plex-mono-latin-400-normal.woff2",
            "ibm-plex-mono-latin-500-normal.woff2");
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern EMOJI_ID_PATTERN = Pattern.compile("^\\d{17,20}$");
    private static final Pattern SAFE_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{1,128}$");
    private static final Logger LOG = LoggerFactory.getLogger(MapHttpRouter.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long RPC_TIMEOUT_MS = 3_000L;
    public static final int MAX_WHISPER_TARGETS = 256;

    public record Settings(
            String publicOrigin,
            String redirectFromHost,
            boolean production,
            boolean secureCookie,
            long reverifyIntervalMs,
            Collection<String> allowedEmojiIds) {
        public Settings {
            publicOrigin = normalizeOriginOrFallback(publicOrigin);
            redirectFromHost = redirectFromHost == null ? "" : redirectFromHost;
            reverifyIntervalMs = Math.max(1L, reverifyIntervalMs);
            allowedEmojiIds = allowedEmojiIds == null ? List.of() : List.copyOf(allowedEmojiIds);
        }

        public Settings(
                String publicOrigin,
                String redirectFromHost,
                boolean production,
                long reverifyIntervalMs,
                Collection<String> allowedEmojiIds) {
            this(
                    publicOrigin,
                    redirectFromHost,
                    production,
                    production || normalizeOriginOrFallback(publicOrigin).startsWith("https://"),
                    reverifyIntervalMs,
                    allowedEmojiIds);
        }

        public static Settings fromConfig(MapGatewayConfig config) {
            Objects.requireNonNull(config, "config");
            String normalizedOrigin = config.normalizedPublicOrigin();
            return new Settings(
                    normalizedOrigin,
                    config.redirectFromHost(),
                    config.production(),
                    config.production() || normalizedOrigin.startsWith("https://"),
                    config.reverifyIntervalMs(),
                    config.allowedEmojiIds());
        }
    }

    public interface AuthBackend {
        DiscordOAuthService.LoginStartResult startLogin(String clientIp, long nowMs);
        DiscordOAuthService.AuthCallbackResult handleCallback(String code, String stateParam, String stateCookie,
                String clientIp, long nowMs);
        DiscordOAuthService.AuthCallbackResult handleDevMockLogin(Map<String, String> headersLowercase,
                String discordUserId, UUID mcUuid, String mcName, String discordName, long nowMs);
        Optional<SessionStore.WebSession> authenticateCookie(String cookieHeader, long nowMs);
        String buildClearCookieHeader(boolean secure);
        boolean revokeSession(String sessionId);
    }

    public interface CsrfBackend {
        CsrfGuard.CheckResult verifyStateChange(String method, Map<String, String> headersLowercase);
    }

    public interface StateBackend {
        boolean isPaperEstablished();
        List<?> projectActorsForViewer(UUID viewerMcUuid, long nowMs);
        List<?> snapshotParties();
        List<?> snapshotEvents();
        List<?> projectJukeboxForViewer(UUID viewerMcUuid);
        Map<String, Long> snapshotChunkRevisions();
        CompletableFuture<Map<String, String>> callRpc(String method, Map<String, String> fields);
        default void registerKnownProfile(UUID mcUuid, String mcName, String skinUrl) {}
        default List<GatewayWorldState.ChatHistoryEntry> snapshotChatHistory() { return List.of(); }
        default List<GatewayWorldState.AuthoritativeActor> snapshotOnlineActors() { return List.of(); }
        default List<String> snapshotKnownActorNames() { return List.of(); }
        default void setEmojiCatalog(String version, List<GatewayWorldState.EmojiMetaEntry> entries) {}
        default boolean setEmojiCatalogIfEmpty(String version, List<GatewayWorldState.EmojiMetaEntry> entries) {
            return false;
        }
        default String emojiCatalogVersion() { return ""; }
        default List<GatewayWorldState.EmojiMetaEntry> snapshotEmojiCatalog() { return List.of(); }
    }

    public interface MeshLookupBackend {
        Optional<byte[]> get(String world, int cx, int sy, int cz);
    }

    public interface ProxyBackend {
        ProxyResponse fetchBlockTexture(String sha256, String optionalBearerToken);
        ProxyResponse fetchSkin(UUID uuid);
        ProxyResponse fetchEmoji(String emojiId);
        ProxyResponse fetchJukebox(UUID viewerMcUuid, String sessionId, String kind, String rangeHeader);
    }

    public record WebSocketUpgrade(WebSocketHub.SlotReservation reservation, SessionStore.WebSession session) {
    }

    public record RouteResult(HttpResponse response, WebSocketUpgrade wsUpgrade) {
    }

    private final Settings settings;
    private final StaticAssetRegistry staticAssets;
    private final AuthBackend authBackend;
    private final CsrfBackend csrfBackend;
    private final StateBackend stateBackend;
    private final MeshLookupBackend meshLookupBackend;
    private final VanillaTextureArrayPacker.PackedTextureArray packedTextures;
    private final ProxyBackend proxyBackend;
    private final WebSocketHub wsHub;
    private final LongSupplier clockMs;
    private final UiTexturePack uiTextures;

    public MapHttpRouter(
            MapGatewayConfig config,
            StaticAssetRegistry staticAssets,
            SessionStore sessionStore,
            SessionCookieSigner cookieSigner,
            DiscordOAuthService oauthService,
            CsrfGuard csrfGuard,
            GatewayWorldState worldState,
            PaperStreamClient paperClient,
            MeshDiskCache meshCache,
            VanillaTextureArrayPacker.PackedTextureArray packedTextures,
            BlockTextureProxy blockTextureProxy,
            SkinProxy skinProxy,
            EmojiProxy emojiProxy,
            JukeboxProxy jukeboxProxy,
            WebSocketHub wsHub) {
        this(config, staticAssets, sessionStore, cookieSigner, oauthService, csrfGuard, worldState,
                paperClient, meshCache, packedTextures, blockTextureProxy, skinProxy, emojiProxy, jukeboxProxy,
                wsHub, System::currentTimeMillis);
    }

    public MapHttpRouter(
            MapGatewayConfig config,
            StaticAssetRegistry staticAssets,
            SessionStore sessionStore,
            SessionCookieSigner cookieSigner,
            DiscordOAuthService oauthService,
            CsrfGuard csrfGuard,
            GatewayWorldState worldState,
            PaperStreamClient paperClient,
            MeshDiskCache meshCache,
            VanillaTextureArrayPacker.PackedTextureArray packedTextures,
            BlockTextureProxy blockTextureProxy,
            SkinProxy skinProxy,
            EmojiProxy emojiProxy,
            JukeboxProxy jukeboxProxy,
            WebSocketHub wsHub,
            UiTexturePack uiTextures) {
        this(config, staticAssets, sessionStore, cookieSigner, oauthService, csrfGuard, worldState,
                paperClient, meshCache, packedTextures, blockTextureProxy, skinProxy, emojiProxy, jukeboxProxy,
                wsHub, System::currentTimeMillis, uiTextures);
    }

    public MapHttpRouter(
            MapGatewayConfig config,
            StaticAssetRegistry staticAssets,
            SessionStore sessionStore,
            SessionCookieSigner cookieSigner,
            DiscordOAuthService oauthService,
            CsrfGuard csrfGuard,
            GatewayWorldState worldState,
            PaperStreamClient paperClient,
            MeshDiskCache meshCache,
            VanillaTextureArrayPacker.PackedTextureArray packedTextures,
            BlockTextureProxy blockTextureProxy,
            SkinProxy skinProxy,
            EmojiProxy emojiProxy,
            JukeboxProxy jukeboxProxy,
            WebSocketHub wsHub,
            LongSupplier clockMs) {
        this(
                Settings.fromConfig(config),
                staticAssets,
                adaptAuth(oauthService, sessionStore, cookieSigner),
                csrfGuard::verifyStateChange,
                adaptState(paperClient, worldState),
                meshCache::get,
                packedTextures,
                adaptProxies(blockTextureProxy, skinProxy, emojiProxy, jukeboxProxy),
                wsHub,
                clockMs);
    }

    public MapHttpRouter(
            MapGatewayConfig config,
            StaticAssetRegistry staticAssets,
            SessionStore sessionStore,
            SessionCookieSigner cookieSigner,
            DiscordOAuthService oauthService,
            CsrfGuard csrfGuard,
            GatewayWorldState worldState,
            PaperStreamClient paperClient,
            MeshDiskCache meshCache,
            VanillaTextureArrayPacker.PackedTextureArray packedTextures,
            BlockTextureProxy blockTextureProxy,
            SkinProxy skinProxy,
            EmojiProxy emojiProxy,
            JukeboxProxy jukeboxProxy,
            WebSocketHub wsHub,
            LongSupplier clockMs,
            UiTexturePack uiTextures) {
        this(
                Settings.fromConfig(config),
                staticAssets,
                adaptAuth(oauthService, sessionStore, cookieSigner),
                csrfGuard::verifyStateChange,
                adaptState(paperClient, worldState),
                meshCache::get,
                packedTextures,
                adaptProxies(blockTextureProxy, skinProxy, emojiProxy, jukeboxProxy),
                wsHub,
                clockMs,
                uiTextures);
    }

    MapHttpRouter(
            Settings settings,
            StaticAssetRegistry staticAssets,
            AuthBackend authBackend,
            CsrfBackend csrfBackend,
            StateBackend stateBackend,
            MeshLookupBackend meshLookupBackend,
            VanillaTextureArrayPacker.PackedTextureArray packedTextures,
            ProxyBackend proxyBackend,
            WebSocketHub wsHub,
            LongSupplier clockMs) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.staticAssets = Objects.requireNonNull(staticAssets, "staticAssets");
        this.authBackend = Objects.requireNonNull(authBackend, "authBackend");
        this.csrfBackend = Objects.requireNonNull(csrfBackend, "csrfBackend");
        this.stateBackend = Objects.requireNonNull(stateBackend, "stateBackend");
        this.meshLookupBackend = Objects.requireNonNull(meshLookupBackend, "meshLookupBackend");
        this.packedTextures = Objects.requireNonNull(packedTextures, "packedTextures");
        this.proxyBackend = Objects.requireNonNull(proxyBackend, "proxyBackend");
        this.wsHub = Objects.requireNonNull(wsHub, "wsHub");
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.uiTextures = UiTexturePack.fallback();
    }

    MapHttpRouter(
            Settings settings,
            StaticAssetRegistry staticAssets,
            AuthBackend authBackend,
            CsrfBackend csrfBackend,
            StateBackend stateBackend,
            MeshLookupBackend meshLookupBackend,
            VanillaTextureArrayPacker.PackedTextureArray packedTextures,
            ProxyBackend proxyBackend,
            WebSocketHub wsHub,
            LongSupplier clockMs,
            UiTexturePack uiTextures) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.staticAssets = Objects.requireNonNull(staticAssets, "staticAssets");
        this.authBackend = Objects.requireNonNull(authBackend, "authBackend");
        this.csrfBackend = Objects.requireNonNull(csrfBackend, "csrfBackend");
        this.stateBackend = Objects.requireNonNull(stateBackend, "stateBackend");
        this.meshLookupBackend = Objects.requireNonNull(meshLookupBackend, "meshLookupBackend");
        this.packedTextures = Objects.requireNonNull(packedTextures, "packedTextures");
        this.proxyBackend = Objects.requireNonNull(proxyBackend, "proxyBackend");
        this.wsHub = Objects.requireNonNull(wsHub, "wsHub");
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.uiTextures = uiTextures == null ? UiTexturePack.fallback() : uiTextures;
    }

    private static AuthBackend adaptAuth(DiscordOAuthService oauth, SessionStore store, SessionCookieSigner signer) {
        Objects.requireNonNull(oauth, "oauthService");
        Objects.requireNonNull(store, "sessionStore");
        Objects.requireNonNull(signer, "cookieSigner");
        return new AuthBackend() {
            @Override
            public DiscordOAuthService.LoginStartResult startLogin(String clientIp, long nowMs) {
                return oauth.startLogin(clientIp, nowMs);
            }

            @Override
            public DiscordOAuthService.AuthCallbackResult handleCallback(String code, String stateParam,
                    String stateCookie, String clientIp, long nowMs) {
                return oauth.handleCallback(code, stateParam, stateCookie, clientIp, nowMs);
            }

            @Override
            public DiscordOAuthService.AuthCallbackResult handleDevMockLogin(Map<String, String> headersLowercase,
                    String discordUserId, UUID mcUuid, String mcName, String discordName, long nowMs) {
                return oauth.handleDevMockLogin(headersLowercase, discordUserId, mcUuid, mcName, discordName, nowMs);
            }

            @Override
            public Optional<SessionStore.WebSession> authenticateCookie(String cookieHeader, long nowMs) {
                return oauth.authenticateCookie(cookieHeader, nowMs);
            }

            @Override
            public String buildClearCookieHeader(boolean secure) {
                return signer.buildClearCookieHeader(secure);
            }

            @Override
            public boolean revokeSession(String sessionId) {
                return store.revokeSession(sessionId);
            }
        };
    }

    private static StateBackend adaptState(PaperStreamClient paperClient, GatewayWorldState worldState) {
        Objects.requireNonNull(paperClient, "paperClient");
        Objects.requireNonNull(worldState, "worldState");
        return new StateBackend() {
            @Override
            public boolean isPaperEstablished() {
                return paperClient.isEstablished();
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
            public List<?> projectJukeboxForViewer(UUID viewerMcUuid) {
                return worldState.projectJukeboxForViewer(viewerMcUuid);
            }

            @Override
            public Map<String, Long> snapshotChunkRevisions() {
                return worldState.snapshotChunkRevisions();
            }

            @Override
            public CompletableFuture<Map<String, String>> callRpc(String method, Map<String, String> fields) {
                return paperClient.callRpc(method, fields);
            }

            @Override
            public void registerKnownProfile(UUID mcUuid, String mcName, String skinUrl) {
                if (mcUuid != null) {
                    worldState.registerKnownProfile(mcUuid, mcName, skinUrl);
                }
            }

            @Override
            public List<GatewayWorldState.ChatHistoryEntry> snapshotChatHistory() {
                return worldState.snapshotChatHistory();
            }

            @Override
            public List<GatewayWorldState.AuthoritativeActor> snapshotOnlineActors() {
                return worldState.snapshotOnlineActors();
            }

            @Override
            public List<String> snapshotKnownActorNames() {
                return worldState.snapshotKnownActorNames();
            }

            @Override
            public void setEmojiCatalog(String version, List<GatewayWorldState.EmojiMetaEntry> entries) {
                worldState.setEmojiCatalog(version, entries);
            }

            @Override
            public boolean setEmojiCatalogIfEmpty(String version,
                    List<GatewayWorldState.EmojiMetaEntry> entries) {
                return worldState.setEmojiCatalogIfEmpty(version, entries);
            }

            @Override
            public String emojiCatalogVersion() {
                return worldState.emojiCatalogVersion();
            }

            @Override
            public List<GatewayWorldState.EmojiMetaEntry> snapshotEmojiCatalog() {
                return worldState.snapshotEmojiCatalog();
            }
        };
    }

    private static ProxyBackend adaptProxies(BlockTextureProxy block, SkinProxy skin, EmojiProxy emoji,
            JukeboxProxy jukebox) {
        Objects.requireNonNull(block, "blockTextureProxy");
        Objects.requireNonNull(skin, "skinProxy");
        Objects.requireNonNull(emoji, "emojiProxy");
        Objects.requireNonNull(jukebox, "jukeboxProxy");
        return new ProxyBackend() {
            @Override
            public ProxyResponse fetchBlockTexture(String sha256, String optionalBearerToken) {
                return block.fetch(sha256, optionalBearerToken);
            }

            @Override
            public ProxyResponse fetchSkin(UUID uuid) {
                return skin.fetch(uuid);
            }

            @Override
            public ProxyResponse fetchEmoji(String emojiId) {
                return emoji.fetch(emojiId);
            }

            @Override
            public ProxyResponse fetchJukebox(UUID viewerMcUuid, String sessionId, String kind, String rangeHeader) {
                return jukebox.fetch(viewerMcUuid, sessionId, kind, rangeHeader);
            }
        };
    }

    public RouteResult route(HttpRequest req) {
        RouteResult result = routeInternal(req);
        applySecurityHeaders(result.response());
        return result;
    }

    private RouteResult routeInternal(HttpRequest req) {
        String path = req.path();
        String method = req.method();
        long nowMs = clockMs.getAsLong();

        // 1. Host normalization (highest priority, before authentication)
        String host = req.hostWithoutPort();
        if (!settings.redirectFromHost().isBlank()
                && host.equalsIgnoreCase(settings.redirectFromHost())
                && isUnderMap(path)) {
            String location = settings.publicOrigin() + req.rawPathAndQuery();
            HttpResponse resp = HttpResponse.redirect(301, location);
            resp.setHeader("Cache-Control", "no-store");
            return new RouteResult(resp, null);
        }

        // 2. Strict /map/* path gate
        if (!isUnderMap(path)) {
            return plain(errorJson(404, "not_found"));
        }

        // 3. Unauthenticated allowlist
        if ("/map/health".equals(path) && isGetOrHead(method)) {
            ObjectNode node = MAPPER.createObjectNode();
            node.put("ok", true);
            node.put("paperConnected", stateBackend.isPaperEstablished());
            return plain(HttpResponse.json(200, toJson(node)).setHeader("Cache-Control", "no-store"));
        }
        if ("/map/login".equals(path) && isGetOrHead(method)) {
            return serveStaticAsset("login.html", "private, no-store");
        }
        if ("/map/assets/login.css".equals(path) && isGetOrHead(method)) {
            return serveStaticAsset("assets/login.css", "private, max-age=300");
        }
        if ("/map/assets/fonts.css".equals(path) && isGetOrHead(method)) {
            return serveStaticAsset("assets/fonts.css", "private, max-age=3600");
        }
        if (path.startsWith("/map/assets/fonts/") && isGetOrHead(method)) {
            return serveFontAsset(path.substring("/map/assets/fonts/".length()));
        }
        if (path.startsWith("/map/assets/ui/") && isGetOrHead(method)) {
            return serveUiTexture(path.substring("/map/assets/ui/".length()));
        }
        if ("/map/assets/login.js".equals(path) && isGetOrHead(method)) {
            return serveStaticAsset("assets/login.js", "private, max-age=300");
        }
        if ("/map/auth/login".equals(path) && "GET".equals(method)) {
            return handleAuthLogin(req, nowMs);
        }
        if ("/map/auth/callback".equals(path) && "GET".equals(method)) {
            return handleAuthCallback(req, nowMs);
        }
        if ("/map/auth/dev-login".equals(path) && "POST".equals(method)) {
            RouteResult csrfFailure = checkCsrf(method, req);
            if (csrfFailure != null) {
                return csrfFailure;
            }
            return handleDevLogin(req, nowMs);
        }

        // 4. Authentication gate for all other /map/* endpoints
        Optional<SessionStore.WebSession> optSession = authBackend.authenticateCookie(req.cookieHeader(), nowMs);
        if (optSession.isEmpty()) {
            if (("/map".equals(path) || "/map/".equals(path)) && isGetOrHead(method)) {
                HttpResponse resp = HttpResponse.redirect(302, "/map/login");
                resp.setHeader("Cache-Control", "no-store");
                return new RouteResult(resp, null);
            }
            return plain(errorJson(401, "unauthorized").setHeader("Cache-Control", "no-store"));
        }
        SessionStore.WebSession session = optSession.get();

        // 5. CSRF 3-header enforcement on all state-changing routes
        if (!isGetOrHead(method)) {
            RouteResult csrfFailure = checkCsrf(method, req);
            if (csrfFailure != null) {
                return csrfFailure;
            }
        }

        // 6. Logout is always allowed even when Paper is disconnected / reverify expired
        if ("/map/auth/logout".equals(path)) {
            if (!"POST".equals(method)) {
                return plain(errorJson(405, "method_not_allowed").setHeader("Cache-Control", "no-store"));
            }
            authBackend.revokeSession(session.sessionId());
            wsHub.disconnectBySessionIds(
                    List.of(session.sessionId()),
                    WebSocketFrame.CLOSE_AUTH_REVOKED,
                    "logged_out");
            HttpResponse resp = HttpResponse.json(200, "{\"ok\":true}")
                    .addHeader("Set-Cookie", authBackend.buildClearCookieHeader(settings.secureCookie()))
                    .setHeader("Cache-Control", "no-store");
            return plain(resp);
        }

        // 7. Fail-Closed gate when Paper is disconnected past reverifyIntervalMs (5 min)
        if (!stateBackend.isPaperEstablished()
                && nowMs - session.lastVerifiedMs() >= settings.reverifyIntervalMs()) {
            return plain(errorJson(503, "paper_unavailable_reverify_expired")
                    .setHeader("Cache-Control", "no-store"));
        }

        // 8. Authenticated routes
        if ("/map/ws".equals(path)) {
            return handleWsUpgrade(req, session);
        }
        if (("/map".equals(path) || "/map/".equals(path)) && isGetOrHead(method)) {
            return serveStaticAsset("index.html", "private, no-store");
        }
        if (path.startsWith("/map/assets/") && isGetOrHead(method)) {
            return serveStaticAsset(path.substring("/map/".length()), "private, max-age=300");
        }
        if (path.startsWith("/map/vendor/") && isGetOrHead(method)) {
            return serveStaticAsset(path.substring("/map/".length()), "private, max-age=86400");
        }
        if ("/map/api/me".equals(path) && isGetOrHead(method)) {
            return handleApiMe(session);
        }
        if ("/map/api/state".equals(path) && isGetOrHead(method)) {
            return handleApiState(session, nowMs);
        }
        if ("/map/api/textures/manifest.json".equals(path) && isGetOrHead(method)) {
            String json = packedTextures.manifestJson() == null ? "{}" : packedTextures.manifestJson();
            return plain(HttpResponse.json(200, json).setHeader("Cache-Control", "private, max-age=3600"));
        }
        if ("/map/api/textures/array.bin".equals(path) && isGetOrHead(method)) {
            byte[] rgba = packedTextures.rgbaBytes() == null ? new byte[0] : packedTextures.rgbaBytes();
            return plain(HttpResponse.of(200, "application/octet-stream", rgba)
                    .setHeader("Cache-Control", "private, max-age=3600"));
        }
        if (path.startsWith("/map/api/meshes/") && isGetOrHead(method)) {
            return handleMeshFetch(path.substring("/map/api/meshes/".length()));
        }
        if (path.startsWith("/map/api/blocks/textures/") && isGetOrHead(method)) {
            return handleBlockTexture(path.substring("/map/api/blocks/textures/".length()));
        }
        if (path.startsWith("/map/api/skins/") && isGetOrHead(method)) {
            return handleSkin(path.substring("/map/api/skins/".length()));
        }
        if ("/map/api/emojis".equals(path) && isGetOrHead(method)) {
            return handleEmojis(session);
        }
        if ("/map/api/whisper/targets".equals(path) && isGetOrHead(method)) {
            return handleWhisperTargets(session);
        }
        if (path.startsWith("/map/api/emojis/") && isGetOrHead(method)) {
            return handleEmoji(path.substring("/map/api/emojis/".length()));
        }
        if (path.startsWith("/map/api/jukebox/audio/") && isGetOrHead(method)) {
            return handleJukebox(req, session, path.substring("/map/api/jukebox/audio/".length()), "AUDIO");
        }
        if (path.startsWith("/map/api/jukebox/cover/") && isGetOrHead(method)) {
            return handleJukebox(req, session, path.substring("/map/api/jukebox/cover/".length()), "COVER");
        }
        if ("/map/api/whisper".equals(path) && "POST".equals(method)) {
            return handleWhisper(req, session);
        }
        if ("/map/api/chat".equals(path) && "POST".equals(method)) {
            return handleChat(req, session);
        }

        return plain(errorJson(404, "not_found"));
    }

    private RouteResult checkCsrf(String method, HttpRequest req) {
        CsrfGuard.CheckResult csrf = csrfBackend.verifyStateChange(method, req.headersLowercase());
        if (csrf == null || !csrf.allowed()) {
            String reason = csrf == null ? "csrf_rejected" : csrf.reason();
            return plain(errorJson(403, "csrf_rejected", reason).setHeader("Cache-Control", "no-store"));
        }
        return null;
    }

    private RouteResult handleAuthLogin(HttpRequest req, long nowMs) {
        DiscordOAuthService.LoginStartResult res = authBackend.startLogin(req.clientIp(), nowMs);
        if (!res.allowed()) {
            return authFailureResponse(req, res.httpStatus(), res.errorCode(), null);
        }
        HttpResponse resp = HttpResponse.redirect(302, res.redirectUrl());
        if (res.stateCookieHeader() != null && !res.stateCookieHeader().isBlank()) {
            resp.addHeader("Set-Cookie", res.stateCookieHeader());
        }
        resp.setHeader("Cache-Control", "no-store");
        return plain(resp);
    }

    private RouteResult handleAuthCallback(HttpRequest req, long nowMs) {
        String code = req.queryParam("code");
        String state = req.queryParam("state");
        Map<String, String> cookies = SessionCookieSigner.parseCookies(req.cookieHeader());
        String stateCookie = cookies.getOrDefault(DiscordOAuthService.STATE_COOKIE_NAME, "");
        DiscordOAuthService.AuthCallbackResult res =
                authBackend.handleCallback(code, state, stateCookie, req.clientIp(), nowMs);
        if (!res.allowed()) {
            return authFailureResponse(req, res.httpStatus(), res.errorCode(), res.clearStateCookieHeader());
        }
        HttpResponse resp = HttpResponse.redirect(302, "/map");
        if (res.setCookieHeader() != null && !res.setCookieHeader().isBlank()) {
            resp.addHeader("Set-Cookie", res.setCookieHeader());
        }
        if (res.clearStateCookieHeader() != null && !res.clearStateCookieHeader().isBlank()) {
            resp.addHeader("Set-Cookie", res.clearStateCookieHeader());
        }
        resp.setHeader("Cache-Control", "no-store");
        return plain(resp);
    }

    private RouteResult authFailureResponse(HttpRequest req, int status, String errorCode, String clearStateCookieHeader) {
        String safeCode = (errorCode == null || errorCode.isBlank()) ? "oauth_failed" : errorCode;
        HttpResponse resp;
        if (wantsHtml(req)) {
            String encoded = URLEncoder.encode(safeCode, StandardCharsets.UTF_8);
            resp = HttpResponse.redirect(302, "/map/login?error=" + encoded);
        } else {
            resp = errorJson(status, safeCode);
        }
        if (clearStateCookieHeader != null && !clearStateCookieHeader.isBlank()) {
            resp.addHeader("Set-Cookie", clearStateCookieHeader);
        }
        resp.setHeader("Cache-Control", "no-store");
        return plain(resp);
    }

    private RouteResult handleDevLogin(HttpRequest req, long nowMs) {
        String discordUserId = "";
        UUID mcUuid = null;
        String mcName = "";
        String discordName = "";
        if (req.body().length > 0) {
            JsonNode body;
            try {
                body = MAPPER.readTree(req.body());
            } catch (Exception ex) {
                return plain(errorJson(400, "invalid_json").setHeader("Cache-Control", "no-store"));
            }
            if (body != null && body.isObject()) {
                discordUserId = body.path("discordUserId").asText("");
                mcName = body.path("mcName").asText("");
                discordName = body.path("discordName").asText("");
                String uuidRaw = body.path("mcUuid").asText("").trim();
                if (!uuidRaw.isEmpty()) {
                    try {
                        mcUuid = UUID.fromString(uuidRaw);
                    } catch (IllegalArgumentException ex) {
                        return plain(errorJson(400, "invalid_mc_uuid").setHeader("Cache-Control", "no-store"));
                    }
                }
            }
        }
        DiscordOAuthService.AuthCallbackResult res = authBackend.handleDevMockLogin(
                req.headersLowercase(), discordUserId, mcUuid, mcName, discordName, nowMs);
        if (!res.allowed()) {
            return plain(errorJson(res.httpStatus(), res.errorCode()).setHeader("Cache-Control", "no-store"));
        }
        if (res.session() != null && res.session().mcUuid() != null) {
            stateBackend.registerKnownProfile(res.session().mcUuid(), res.session().mcName(), null);
        }
        ObjectNode node = MAPPER.createObjectNode();
        node.put("ok", true);
        if (res.session() != null) {
            node.put("mcUuid", res.session().mcUuid() == null ? "" : res.session().mcUuid().toString());
            node.put("mcName", res.session().mcName() == null ? "" : res.session().mcName());
        }
        HttpResponse resp = HttpResponse.json(200, toJson(node));
        if (res.setCookieHeader() != null && !res.setCookieHeader().isBlank()) {
            resp.addHeader("Set-Cookie", res.setCookieHeader());
        }
        resp.setHeader("Cache-Control", "no-store");
        return plain(resp);
    }

    private RouteResult handleWsUpgrade(HttpRequest req, SessionStore.WebSession session) {
        if (!"HTTP/1.1".equals(req.httpVersion())
                || !"GET".equals(req.method())
                || !req.isWebSocketUpgrade()
                || !req.hasValidWebSocketVersion13()
                || !req.hasValidWebSocketKey()) {
            return plain(errorJson(400, "invalid_ws_upgrade").setHeader("Cache-Control", "no-store"));
        }
        String normalizedOrigin = tryNormalizeOrigin(req.header("origin"));
        if (normalizedOrigin == null || !normalizedOrigin.equals(settings.publicOrigin())) {
            return plain(errorJson(403, "origin_mismatch").setHeader("Cache-Control", "no-store"));
        }
        Optional<WebSocketHub.SlotReservation> slot = wsHub.tryReserveSlot(session.mcUuid());
        if (slot.isEmpty()) {
            return plain(errorJson(429, "ws_limit_exceeded").setHeader("Cache-Control", "no-store"));
        }
        String acceptKey = WebSocketFrame.computeAcceptKey(req.header("sec-websocket-key"));
        HttpResponse resp = HttpResponse.empty(101)
                .setHeader("Upgrade", "websocket")
                .setHeader("Connection", "Upgrade")
                .setHeader("Sec-WebSocket-Accept", acceptKey);
        return new RouteResult(resp, new WebSocketUpgrade(slot.get(), session));
    }

    private RouteResult handleApiMe(SessionStore.WebSession session) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("ok", true);
        node.put("mcUuid", session.mcUuid() == null ? "" : session.mcUuid().toString());
        node.put("mcName", session.mcName() == null ? "" : session.mcName());
        node.put("discordUserId", session.discordUserId() == null ? "" : session.discordUserId());
        node.put("discordName", session.discordName() == null ? "" : session.discordName());
        node.put("paperConnected", stateBackend.isPaperEstablished());
        node.set("allowedEmojiIds", MAPPER.valueToTree(settings.allowedEmojiIds()));
        return plain(HttpResponse.json(200, toJson(node)).setHeader("Cache-Control", "no-store"));
    }

    private RouteResult handleApiState(SessionStore.WebSession session, long nowMs) {
        if (!stateBackend.isPaperEstablished()) {
            return plain(errorJson(503, "paper_unavailable").setHeader("Cache-Control", "no-store"));
        }
        ObjectNode node = MAPPER.createObjectNode();
        node.put("ok", true);
        node.put("serverTimeMs", nowMs);
        node.set("actors", MAPPER.valueToTree(safeList(stateBackend.projectActorsForViewer(session.mcUuid(), nowMs))));
        node.set("parties", MAPPER.valueToTree(safeList(stateBackend.snapshotParties())));
        node.set("events", MAPPER.valueToTree(safeList(stateBackend.snapshotEvents())));
        node.set("jukebox", MAPPER.valueToTree(safeList(stateBackend.projectJukeboxForViewer(session.mcUuid()))));
        Map<String, Long> revs = stateBackend.snapshotChunkRevisions();
        node.set("chunkRevisions", MAPPER.valueToTree(revs == null ? Map.of() : revs));
        List<GatewayWorldState.ChatHistoryEntry> recentChats;
        try {
            recentChats = stateBackend.snapshotChatHistory();
        } catch (RuntimeException ex) {
            recentChats = List.of();
        }
        node.set("recentChats", MAPPER.valueToTree(recentChats == null ? List.of() : recentChats));
        return plain(HttpResponse.json(200, toJson(node)).setHeader("Cache-Control", "no-store"));
    }

    private RouteResult handleMeshFetch(String tail) {
        String[] parts = tail.split("/", -1);
        if (parts.length != 4 || !parts[3].endsWith(".fm3d")) {
            return plain(errorJson(404, "not_found"));
        }
        String world = parts[0];
        if (!MeshDiskCache.isValidWorldName(world)) {
            return plain(errorJson(400, "invalid_world"));
        }
        int cx;
        int sy;
        int cz;
        try {
            cx = Integer.parseInt(parts[1]);
            sy = Integer.parseInt(parts[2]);
            cz = Integer.parseInt(parts[3].substring(0, parts[3].length() - ".fm3d".length()));
        } catch (NumberFormatException ex) {
            return plain(errorJson(400, "invalid_coordinates"));
        }
        Optional<byte[]> bytes = meshLookupBackend.get(world, cx, sy, cz);
        if (bytes.isEmpty()) {
            return plain(errorJson(404, "mesh_not_found"));
        }
        return plain(HttpResponse.of(200, "application/octet-stream", bytes.get())
                .setHeader("Cache-Control", "private, no-store"));
    }

    private RouteResult handleBlockTexture(String tail) {
        if (!tail.endsWith(".png")) {
            return plain(errorJson(404, "not_found"));
        }
        String sha = tail.substring(0, tail.length() - ".png".length());
        if (!SHA256_PATTERN.matcher(sha).matches()) {
            return plain(errorJson(400, "invalid_sha256"));
        }
        // Never forward arbitrary browser Authorization headers to upstream media-gateway.
        return plain(fromProxyResponse(proxyBackend.fetchBlockTexture(sha, null)));
    }

    private RouteResult handleSkin(String tail) {
        if (!tail.endsWith(".png")) {
            return plain(errorJson(404, "not_found"));
        }
        String rawUuid = tail.substring(0, tail.length() - ".png".length());
        UUID uuid;
        try {
            uuid = UUID.fromString(rawUuid);
        } catch (IllegalArgumentException ex) {
            return plain(errorJson(404, "invalid_uuid"));
        }
        return plain(fromProxyResponse(proxyBackend.fetchSkin(uuid)));
    }

    private RouteResult handleEmoji(String id) {
        if (!EMOJI_ID_PATTERN.matcher(id).matches()) {
            return plain(errorJson(404, "invalid_emoji_id"));
        }
        return plain(fromProxyResponse(proxyBackend.fetchEmoji(id)));
    }

    private RouteResult handleJukebox(HttpRequest req, SessionStore.WebSession session, String sessionId, String kind) {
        if (!SAFE_ID_PATTERN.matcher(sessionId).matches() || sessionId.contains("..")) {
            return plain(errorJson(400, "invalid_session_id"));
        }
        return plain(fromProxyResponse(proxyBackend.fetchJukebox(session.mcUuid(), sessionId, kind, req.header("range"))));
    }

    private RouteResult handleEmojis(SessionStore.WebSession session) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("ok", true);
        if (!stateBackend.isPaperEstablished()) {
            node.put("version", "");
            node.set("emojis", MAPPER.createArrayNode());
            return plain(HttpResponse.json(200, toJson(node)).setHeader("Cache-Control", "no-store"));
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("viewerUuid", session.mcUuid() == null ? "" : session.mcUuid().toString());
        Map<String, String> rpcResp = callRpcOrNull("chat.emojis", fields);
        if (rpcResp == null || !"true".equalsIgnoreCase(rpcResp.get("ok"))) {
            node.put("version", "");
            node.set("emojis", MAPPER.createArrayNode());
            return plain(HttpResponse.json(200, toJson(node)).setHeader("Cache-Control", "no-store"));
        }
        String version = rpcResp.getOrDefault("version", "");
        // Backfill the synced catalog (EmojiProxy allowlist) only while it is still
        // uninitialized; never roll back a catalog applied via delta/RPC (E-P1-11).
        try {
            Optional<List<GatewayWorldState.EmojiMetaEntry>> allOpt =
                    PaperStreamClient.tryParseEmojiChunks(rpcResp, "all.");
            if (allOpt.isEmpty()) {
                LOG.warn("discarding chat.emojis all.* emoji chunks with missing/invalid chunks");
            } else {
                stateBackend.setEmojiCatalogIfEmpty(version, allOpt.get());
            }
        } catch (RuntimeException ignored) {
            // Catalog backfill is best-effort; the usable list below is authoritative.
        }
        Optional<List<GatewayWorldState.EmojiMetaEntry>> usableOpt =
                PaperStreamClient.tryParseEmojiChunks(rpcResp, "usable.");
        if (usableOpt.isEmpty()) {
            LOG.warn("discarding chat.emojis usable.* emoji chunks with missing/invalid chunks");
        }
        List<GatewayWorldState.EmojiMetaEntry> usable = usableOpt.orElse(List.of());
        var emojisNode = MAPPER.createArrayNode();
        for (GatewayWorldState.EmojiMetaEntry entry : usable) {
            ObjectNode one = MAPPER.createObjectNode();
            one.put("id", entry.id());
            one.put("name", entry.name());
            one.put("alias", entry.alias());
            one.put("animated", entry.animated());
            emojisNode.add(one);
        }
        node.put("version", version);
        node.set("emojis", emojisNode);
        return plain(HttpResponse.json(200, toJson(node)).setHeader("Cache-Control", "no-store"));
    }

    private static final class WhisperTargetAcc {
        private String name;
        private UUID uuid;
        private boolean onlineMc;
        private boolean viewingWeb;

        WhisperTargetAcc(String name, UUID uuid) {
            this.name = name;
            this.uuid = uuid;
        }
    }

    private RouteResult handleWhisperTargets(SessionStore.WebSession session) {
        Map<String, WhisperTargetAcc> byLowerName = new LinkedHashMap<>();
        // 1) WorldState online actors (MC online).
        try {
            List<GatewayWorldState.AuthoritativeActor> actors = stateBackend.snapshotOnlineActors();
            if (actors != null) {
                for (GatewayWorldState.AuthoritativeActor actor : actors) {
                    if (actor != null && actor.name() != null && !actor.name().isBlank()) {
                        WhisperTargetAcc acc = byLowerName.computeIfAbsent(
                                actor.name().trim().toLowerCase(Locale.ROOT),
                                k -> new WhisperTargetAcc(actor.name().trim(), actor.playerUuid()));
                        acc.onlineMc = true;
                        if (acc.uuid == null) {
                            acc.uuid = actor.playerUuid();
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through to the other sources.
        }
        // 2) Paper web.viewers RPC (registered Web viewers), when available.
        if (stateBackend.isPaperEstablished()) {
            Map<String, String> rpcResp = callRpcOrNull("web.viewers", Map.of());
            if (rpcResp != null && "true".equalsIgnoreCase(rpcResp.get("ok"))) {
                int count = -1;
                try {
                    count = Integer.parseInt(rpcResp.getOrDefault("count", "-1").trim());
                } catch (NumberFormatException ignored) {
                    count = -1;
                }
                int limit = (count >= 0 && count <= 256) ? count : 128;
                for (int i = 0; i < limit; i++) {
                    String name = rpcResp.get("viewer." + i + ".name");
                    String uuidRaw = rpcResp.get("viewer." + i + ".uuid");
                    if (count < 0 && (name == null || name.isBlank()) && (uuidRaw == null || uuidRaw.isBlank())) {
                        break;
                    }
                    if (name == null || name.isBlank()) {
                        continue;
                    }
                    UUID uuid = null;
                    try {
                        uuid = UUID.fromString(uuidRaw.trim());
                    } catch (RuntimeException ignored) {
                        uuid = null;
                    }
                    final UUID viewerUuid = uuid;
                    WhisperTargetAcc acc = byLowerName.computeIfAbsent(
                            name.trim().toLowerCase(Locale.ROOT),
                            k -> new WhisperTargetAcc(name.trim(), viewerUuid));
                    acc.viewingWeb = true;
                    if (acc.uuid == null) {
                        acc.uuid = viewerUuid;
                    }
                }
            }
        }
        // 3) Gateway-local connected Web viewers (fallback / union).
        try {
            if (wsHub != null) {
                for (WebSocketHub.ConnectedViewer viewer : wsHub.snapshotConnectedViewers()) {
                    if (viewer != null && viewer.mcName() != null && !viewer.mcName().isBlank()) {
                        WhisperTargetAcc acc = byLowerName.computeIfAbsent(
                                viewer.mcName().trim().toLowerCase(Locale.ROOT),
                                k -> new WhisperTargetAcc(viewer.mcName().trim(), viewer.mcUuid()));
                        acc.viewingWeb = true;
                        if (acc.uuid == null) {
                            acc.uuid = viewer.mcUuid();
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Local viewer snapshot is best-effort.
        }

        String selfName = session.mcName() == null ? "" : session.mcName().trim();
        List<WhisperTargetAcc> targets = new ArrayList<>();
        for (WhisperTargetAcc acc : byLowerName.values()) {
            if (session.mcUuid() != null && session.mcUuid().equals(acc.uuid)) {
                continue;
            }
            if (!selfName.isEmpty() && selfName.equalsIgnoreCase(acc.name)) {
                continue;
            }
            targets.add(acc);
        }
        targets.sort(Comparator.comparing((WhisperTargetAcc a) -> a.name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(a -> a.name));
        if (targets.size() > MAX_WHISPER_TARGETS) {
            targets.subList(MAX_WHISPER_TARGETS, targets.size()).clear();
        }
        var targetsNode = MAPPER.createArrayNode();
        for (WhisperTargetAcc acc : targets) {
            ObjectNode one = MAPPER.createObjectNode();
            one.put("name", acc.name);
            one.put("onlineMc", acc.onlineMc);
            one.put("viewingWeb", acc.viewingWeb);
            targetsNode.add(one);
        }
        ObjectNode node = MAPPER.createObjectNode();
        node.put("ok", true);
        node.set("targets", targetsNode);
        return plain(HttpResponse.json(200, toJson(node)).setHeader("Cache-Control", "no-store"));
    }

    private Map<String, String> callRpcOrNull(String method, Map<String, String> fields) {
        try {
            CompletableFuture<Map<String, String>> future = stateBackend.callRpc(method, fields);
            if (future == null) {
                return null;
            }
            return future.get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception ex) {
            return null;
        }
    }

    private RouteResult handleWhisper(HttpRequest req, SessionStore.WebSession session) {
        if (!stateBackend.isPaperEstablished()) {
            return plain(errorJson(503, "paper_unavailable").setHeader("Cache-Control", "no-store"));
        }
        JsonNode body;
        try {
            body = MAPPER.readTree(req.body());
        } catch (Exception ex) {
            return plain(errorJson(400, "invalid_json").setHeader("Cache-Control", "no-store"));
        }
        if (body == null || !body.isObject()) {
            return plain(errorJson(400, "invalid_json").setHeader("Cache-Control", "no-store"));
        }
        String targetName = body.path("targetName").asText("").trim();
        String targetUuid = body.path("targetUuid").asText("").trim();
        String message = body.path("message").asText("");
        boolean reply = isTrueJsonFlag(body.get("reply"));
        if (message.isBlank() || (!reply && targetName.isEmpty() && targetUuid.isEmpty())) {
            return plain(errorJson(400, "missing_whisper_fields").setHeader("Cache-Control", "no-store"));
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("senderName", session.mcName() == null ? "" : session.mcName());
        fields.put("senderUuid", session.mcUuid() == null ? "" : session.mcUuid().toString());
        if (reply) {
            fields.put("message", message);
            return forwardRpc("whisper.replyFromWeb", fields, MapHttpRouter::whisperStatusFor);
        }
        fields.put("targetName", targetName);
        fields.put("targetUuid", targetUuid);
        fields.put("message", message);
        return forwardRpc("whisper.fromWeb", fields, MapHttpRouter::whisperStatusFor);
    }

    private RouteResult handleChat(HttpRequest req, SessionStore.WebSession session) {
        if (!stateBackend.isPaperEstablished()) {
            return plain(errorJson(503, "paper_unavailable").setHeader("Cache-Control", "no-store"));
        }
        JsonNode body;
        try {
            body = MAPPER.readTree(req.body());
        } catch (Exception ex) {
            return plain(errorJson(400, "invalid_json").setHeader("Cache-Control", "no-store"));
        }
        if (body == null || !body.isObject()) {
            return plain(errorJson(400, "invalid_json").setHeader("Cache-Control", "no-store"));
        }
        String message = body.path("message").asText("");
        if (message.isBlank()) {
            return plain(errorJson(400, "empty_message").setHeader("Cache-Control", "no-store"));
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("senderName", session.mcName() == null ? "" : session.mcName());
        fields.put("senderUuid", session.mcUuid() == null ? "" : session.mcUuid().toString());
        fields.put("message", message);
        return forwardRpc("chat.fromWeb", fields, MapHttpRouter::chatStatusFor);
    }

    private static boolean isTrueJsonFlag(JsonNode node) {
        if (node == null) {
            return false;
        }
        if (node.isBoolean()) {
            return node.asBoolean(false);
        }
        return node.isTextual() && "true".equalsIgnoreCase(node.asText("").trim());
    }

    private static int chatStatusFor(Map<String, String> rpcResp) {
        String error = rpcResp.getOrDefault("error", "");
        String normalized = error == null ? "" : error.trim().toLowerCase(Locale.ROOT);
        int byError = switch (normalized) {
            case "rate_limited" -> 429;
            case "sender_muted", "sender_banned" -> 403;
            case "chat_unavailable", "main_thread_unavailable" -> 503;
            case "empty_message" -> 400;
            default -> -1;
        };
        if (byError >= 0) {
            return byError;
        }
        if (!normalized.isEmpty()) {
            return 400;
        }
        return "true".equalsIgnoreCase(rpcResp.get("ok")) ? 200 : 400;
    }

    private static int whisperStatusFor(Map<String, String> rpcResp) {
        String code = rpcResp.get("status");
        if (code == null || code.isBlank()) {
            code = rpcResp.getOrDefault("error", "");
        }
        String normalized = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return "true".equalsIgnoreCase(rpcResp.get("ok")) ? 200 : 400;
        }
        return switch (normalized) {
            case "DELIVERED" -> 200;
            case "RATE_LIMITED" -> 429;
            case "SENDER_BANNED", "SENDER_MUTED" -> 403;
            case "TARGET_NOT_FOUND" -> 404;
            case "WHISPER_UNAVAILABLE", "MAIN_THREAD_UNAVAILABLE" -> 503;
            default -> 400;
        };
    }

    private RouteResult forwardRpc(String method, Map<String, String> fields) {
        return forwardRpc(method, fields, resp -> "true".equalsIgnoreCase(resp.get("ok")) ? 200 : 400);
    }

    private RouteResult forwardRpc(String method, Map<String, String> fields,
            Function<Map<String, String>, Integer> statusResolver) {
        try {
            Map<String, String> rpcResp = stateBackend.callRpc(method, fields).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (rpcResp == null) {
                return plain(errorJson(503, "rpc_unavailable").setHeader("Cache-Control", "no-store"));
            }
            int status = statusResolver.apply(rpcResp);
            boolean ok = status == 200;
            ObjectNode out = MAPPER.createObjectNode();
            out.put("ok", ok);
            for (Map.Entry<String, String> e : rpcResp.entrySet()) {
                if (!"ok".equals(e.getKey())) {
                    out.put(e.getKey(), e.getValue());
                }
            }
            return plain(HttpResponse.json(status, toJson(out)).setHeader("Cache-Control", "no-store"));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return plain(errorJson(503, "rpc_interrupted").setHeader("Cache-Control", "no-store"));
        } catch (Exception ex) {
            return plain(errorJson(503, "rpc_failed").setHeader("Cache-Control", "no-store"));
        }
    }

    private RouteResult serveFontAsset(String name) {
        if (name == null || name.isEmpty()
                || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0
                || name.indexOf('%') >= 0
                || name.contains("..")
                || name.indexOf('\0') >= 0
                || !ALLOWED_FONT_FILES.contains(name)) {
            return plain(errorJson(404, "not_found").setHeader("Cache-Control", "no-store"));
        }
        return serveStaticAsset("assets/fonts/" + name, "private, max-age=86400");
    }

    private RouteResult serveUiTexture(String name) {
        if (name == null || name.isEmpty()
                || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0
                || name.indexOf('%') >= 0
                || name.contains("..")
                || name.indexOf('\0') >= 0
                || !UiTexturePack.ALLOWED_NAMES.contains(name)) {
            return plain(errorJson(404, "not_found").setHeader("Cache-Control", "no-store"));
        }
        Optional<byte[]> bytes = uiTextures.get(name);
        if (bytes.isEmpty()) {
            return plain(errorJson(404, "not_found").setHeader("Cache-Control", "no-store"));
        }
        return plain(HttpResponse.of(200, "image/png", bytes.get())
                .setHeader("Cache-Control", "private, max-age=3600"));
    }

    private RouteResult serveStaticAsset(String relativePath, String cacheControl) {
        Optional<StaticAssetRegistry.Asset> asset = staticAssets.resolve(relativePath);
        if (asset.isEmpty()) {
            return plain(errorJson(404, "asset_not_found"));
        }
        HttpResponse resp = HttpResponse.of(200, asset.get().contentType(), asset.get().bytes());
        if (cacheControl != null && !cacheControl.isBlank()) {
            resp.setHeader("Cache-Control", cacheControl);
        }
        return plain(resp);
    }

    private static HttpResponse fromProxyResponse(ProxyResponse proxy) {
        if (proxy == null) {
            return errorJson(502, "proxy_null_response").setHeader("Cache-Control", "private, no-store");
        }
        byte[] body = proxy.body() == null ? new byte[0] : proxy.body();
        String contentType = proxy.contentType();
        if ((contentType == null || contentType.isBlank()) && proxy.status() >= 400 && body.length == 0) {
            String errJson = "{\"ok\":false,\"error\":\"" + escapeJson(proxy.errorCode()) + "\"}";
            body = errJson.getBytes(StandardCharsets.UTF_8);
            contentType = "application/json; charset=utf-8";
        }
        HttpResponse resp = HttpResponse.of(proxy.status(), contentType, body);
        String cacheControl = proxy.cacheControl() != null && !proxy.cacheControl().isBlank()
                ? proxy.cacheControl()
                : "private, no-store";
        resp.setHeader("Cache-Control", cacheControl);
        if (proxy.etag() != null && !proxy.etag().isBlank()) {
            resp.setHeader("ETag", proxy.etag());
        }
        if (proxy.contentRange() != null && !proxy.contentRange().isBlank()) {
            resp.setHeader("Content-Range", proxy.contentRange());
        }
        if (proxy.acceptRanges()) {
            resp.setHeader("Accept-Ranges", "bytes");
        }
        return resp;
    }

    public static void applySecurityHeaders(HttpResponse resp) {
        resp.setHeaderIfAbsent("Content-Security-Policy", CSP_VALUE);
        resp.setHeaderIfAbsent("X-Content-Type-Options", "nosniff");
        resp.setHeaderIfAbsent("Referrer-Policy", "no-referrer");
        resp.setHeaderIfAbsent("X-Frame-Options", "DENY");
    }

    private static boolean wantsHtml(HttpRequest req) {
        String accept = req.header("accept");
        return accept != null && accept.toLowerCase(Locale.ROOT).contains("text/html");
    }

    private static String normalizeOriginOrFallback(String raw) {
        String normalized = tryNormalizeOrigin(raw);
        return normalized != null ? normalized : "https://knt5.com";
    }

    private static String tryNormalizeOrigin(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if ("null".equalsIgnoreCase(trimmed)) {
            return null;
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.isBlank()) {
                return null;
            }
            String rawPath = uri.getRawPath();
            if ((rawPath != null && !rawPath.isEmpty() && !"/".equals(rawPath))
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || uri.getRawUserInfo() != null) {
                return null;
            }
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                return null;
            }
            int port = uri.getPort();
            boolean defaultPort = ("http".equals(lowerScheme) && port == 80)
                    || ("https".equals(lowerScheme) && port == 443);
            String lowerHost = host.toLowerCase(Locale.ROOT);
            if (port < 0 || defaultPort) {
                return lowerScheme + "://" + lowerHost;
            }
            return lowerScheme + "://" + lowerHost + ":" + port;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static RouteResult plain(HttpResponse resp) {
        return new RouteResult(resp, null);
    }

    private static boolean isUnderMap(String path) {
        return "/map".equals(path) || path.startsWith("/map/");
    }

    private static boolean isGetOrHead(String method) {
        return "GET".equals(method) || "HEAD".equals(method);
    }

    private static HttpResponse errorJson(int status, String code) {
        return errorJson(status, code, null);
    }

    private static HttpResponse errorJson(int status, String code, String reason) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("ok", false);
        node.put("error", code == null || code.isBlank() ? "error" : code);
        if (reason != null && !reason.isBlank()) {
            node.put("reason", reason);
        }
        return HttpResponse.json(status, toJson(node));
    }

    private static String toJson(ObjectNode node) {
        try {
            return MAPPER.writeValueAsString(node);
        } catch (Exception ex) {
            return "{\"ok\":false}";
        }
    }

    private static List<?> safeList(List<?> list) {
        return list == null ? List.of() : list;
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "error";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
