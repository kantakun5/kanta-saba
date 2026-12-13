package dev.fugu.map.gateway.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.gateway.MapGatewayMain;
import dev.fugu.map.gateway.auth.CsrfGuard;
import dev.fugu.map.gateway.auth.DiscordOAuthService;
import dev.fugu.map.gateway.auth.SessionCookieSigner;
import dev.fugu.map.gateway.auth.SessionStore;
import dev.fugu.map.gateway.config.MapGatewayConfig;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import dev.fugu.map.gateway.proxy.ProxyResponse;
import dev.fugu.map.gateway.proxy.VanillaTextureArrayPacker;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MapHttpWsServerTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PUBLIC_ORIGIN = "https://knt5.com";
    private static final UUID USER_1_UUID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID USER_2_UUID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID USER_3_UUID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final String SHA_VALID = "a".repeat(64);

    private final AtomicLong clockMs = new AtomicLong(1_000_000L);
    private final AtomicBoolean paperEstablished = new AtomicBoolean(true);
    private final AtomicBoolean povAllowed = new AtomicBoolean(true);
    private final AtomicBoolean motionAllowed = new AtomicBoolean(true);
    private final AtomicBoolean memberAllowed = new AtomicBoolean(true);
    private final AtomicBoolean loginAllowed = new AtomicBoolean(true);
    private final AtomicBoolean callbackAllowed = new AtomicBoolean(true);
    private final Map<String, UUID> reverifyUuidOverrides = new ConcurrentHashMap<>();
    private final AtomicReference<String> reverifyThrowDiscordId = new AtomicReference<>(null);
    private final Map<String, SessionStore.WebSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, byte[]> meshStore = new ConcurrentHashMap<>();
    private final Map<UUID, List<Map<String, Object>>> actorsByViewer = new ConcurrentHashMap<>();
    private final AtomicReference<List<Map<String, Object>>> partiesSnapshot = new AtomicReference<>(List.of());
    private final AtomicReference<List<Map<String, Object>>> eventsSnapshot = new AtomicReference<>(List.of());
    private final Map<UUID, List<GatewayWorldState.JukeboxEntry>> jukeboxByViewer = new ConcurrentHashMap<>();
    private final AtomicReference<CountDownLatch> meshReadPauseLatch = new AtomicReference<>(null);
    private final AtomicReference<CountDownLatch> meshReadEnteredLatch = new AtomicReference<>(null);
    private final AtomicInteger joinCalls = new AtomicInteger();
    private final AtomicInteger leaveCalls = new AtomicInteger();
    private final AtomicInteger syncViewersCalls = new AtomicInteger();

    private StaticAssetRegistry assets;
    private WebSocketHub wsHub;
    private MapHttpRouter router;
    private MapHttpWsServer server;

    @BeforeEach
    void setUp() throws Exception {
        sessions.clear();
        meshStore.clear();
        actorsByViewer.clear();
        partiesSnapshot.set(List.of());
        eventsSnapshot.set(List.of());
        jukeboxByViewer.clear();
        paperEstablished.set(true);
        povAllowed.set(true);
        motionAllowed.set(true);
        memberAllowed.set(true);
        loginAllowed.set(true);
        callbackAllowed.set(true);
        reverifyUuidOverrides.clear();
        reverifyThrowDiscordId.set(null);
        meshReadPauseLatch.set(null);
        meshReadEnteredLatch.set(null);
        joinCalls.set(0);
        leaveCalls.set(0);
        syncViewersCalls.set(0);

        meshStore.put("world:0:4:0", new byte[]{'F', 'M', '3', 'D', 1, 9, 9});
        meshStore.put("world:50:4:50", new byte[]{'F', 'M', '3', 'D', 1, 7, 7});
        meshStore.put("world_nether:0:4:0", new byte[]{'F', 'M', '3', 'D', 1, 3, 3});

        WebSocketHub.Settings wsSettings = new WebSocketHub.Settings(
                3,
                5,
                12,
                4,
                300_000L,
                86_400_000L,
                604_800_000L);

        WebSocketHub.SessionBackend sessionBackend = new WebSocketHub.SessionBackend() {
            @Override
            public Optional<SessionStore.WebSession> findValidSession(String sessionId, long nowMs) {
                SessionStore.WebSession s = sessions.get(sessionId);
                if (s == null || s.revoked() || s.expiresAtMs() <= nowMs) {
                    return Optional.empty();
                }
                return Optional.of(s);
            }

            @Override
            public Optional<SessionStore.WebSession> markVerified(String sessionId, long verifiedAtMs) {
                SessionStore.WebSession cur = sessions.get(sessionId);
                if (cur == null || cur.revoked() || cur.expiresAtMs() <= verifiedAtMs) {
                    return Optional.empty();
                }
                SessionStore.WebSession updated = new SessionStore.WebSession(
                        cur.sessionId(), cur.discordUserId(), cur.mcUuid(), cur.mcName(), cur.discordName(),
                        cur.createdAtMs(), cur.expiresAtMs(), verifiedAtMs, false);
                sessions.put(sessionId, updated);
                return Optional.of(updated);
            }

            @Override
            public boolean revokeSession(String sessionId) {
                SessionStore.WebSession cur = sessions.get(sessionId);
                if (cur == null) {
                    return false;
                }
                sessions.put(sessionId, new SessionStore.WebSession(
                        cur.sessionId(), cur.discordUserId(), cur.mcUuid(), cur.mcName(), cur.discordName(),
                        cur.createdAtMs(), cur.expiresAtMs(), cur.lastVerifiedMs(), true));
                return true;
            }

            @Override
            public List<SessionStore.WebSession> findSessionsNeedingReverify(long nowMs, long reverifyIntervalMs) {
                List<SessionStore.WebSession> out = new ArrayList<>();
                for (SessionStore.WebSession s : sessions.values()) {
                    if (!s.revoked() && s.expiresAtMs() > nowMs && nowMs - s.lastVerifiedMs() >= reverifyIntervalMs) {
                        out.add(s);
                    }
                }
                return out;
            }
        };

        WebSocketHub.WorldStateBackend worldStateBackend = new WebSocketHub.WorldStateBackend() {
            @Override
            public byte[] encodeProjectedFma2ForViewer(UUID viewerMcUuid, String worldFilter, long nowMs) {
                return MapActorDeltaCodec.encode(new MapActorDeltaCodec.Frame(
                        nowMs,
                        1L,
                        List.of(MapActorDeltaCodec.ActorDelta.of(
                                viewerMcUuid, 10f, 64f, -20f, 0f, 0f, 0f, 0, 0, 0f, 0))));
            }

            @Override
            public boolean canViewerUsePov(UUID viewerMcUuid, UUID targetMcUuid) {
                return povAllowed.get();
            }

            @Override
            public boolean canViewerSeeMotion(UUID viewerMcUuid, UUID actorMcUuid) {
                return motionAllowed.get() || viewerMcUuid.equals(actorMcUuid);
            }

            @Override
            public List<?> projectActorsForViewer(UUID viewerMcUuid, long nowMs) {
                List<Map<String, Object>> custom = actorsByViewer.get(viewerMcUuid);
                if (custom != null) {
                    return custom;
                }
                return List.of(Map.of("uuid", viewerMcUuid.toString(), "x", 10.0, "y", 64.0, "z", -20.0));
            }

            @Override
            public List<?> snapshotParties() {
                return partiesSnapshot.get();
            }

            @Override
            public List<?> snapshotEvents() {
                return eventsSnapshot.get();
            }

            @Override
            public List<GatewayWorldState.JukeboxEntry> projectJukeboxForViewer(UUID viewerMcUuid) {
                return jukeboxByViewer.getOrDefault(viewerMcUuid, List.of());
            }

            @Override
            public Map<String, Long> snapshotChunkRevisions() {
                return Map.of("world:0:0", 1L);
            }
        };

        WebSocketHub.MeshCacheBackend meshCacheBackend = (world, cx, cz, radius) -> {
            if ("world".equals(world)) {
                CountDownLatch entered = meshReadEnteredLatch.get();
                if (entered != null) {
                    entered.countDown();
                }
                CountDownLatch pause = meshReadPauseLatch.get();
                if (pause != null) {
                    try {
                        pause.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            List<byte[]> out = new ArrayList<>();
            for (Map.Entry<String, byte[]> e : meshStore.entrySet()) {
                String[] p = e.getKey().split(":");
                if (p[0].equals(world)) {
                    int mcx = Integer.parseInt(p[1]);
                    int mcz = Integer.parseInt(p[3]);
                    if (Math.abs(mcx - cx) <= radius && Math.abs(mcz - cz) <= radius) {
                        out.add(e.getValue());
                    }
                }
            }
            return out;
        };

        WebSocketHub.PaperBackend paperBackend = new WebSocketHub.PaperBackend() {
            @Override
            public boolean isEstablished() {
                return paperEstablished.get();
            }

            @Override
            public DiscordOAuthService.MemberCheckResult verifyByDiscordId(String discordUserId) {
                if (discordUserId != null && discordUserId.equals(reverifyThrowDiscordId.get())) {
                    throw new IllegalStateException("simulated_reverify_error");
                }
                if (!paperEstablished.get()) {
                    return new DiscordOAuthService.MemberCheckResult(
                            false, false, "PAPER_OFFLINE", null, null, null, "offline");
                }
                if (!memberAllowed.get()) {
                    return new DiscordOAuthService.MemberCheckResult(
                            true, false, "UNLINKED", null, null, null, "unlinked");
                }
                UUID resolvedUuid = reverifyUuidOverrides.get(discordUserId);
                if (resolvedUuid == null && discordUserId != null) {
                    for (SessionStore.WebSession s : sessions.values()) {
                        if (!s.revoked() && discordUserId.equals(s.discordUserId())) {
                            resolvedUuid = s.mcUuid();
                            break;
                        }
                    }
                }
                if (resolvedUuid == null) {
                    resolvedUuid = USER_1_UUID;
                }
                return new DiscordOAuthService.MemberCheckResult(
                        true, true, "LINKED", resolvedUuid, "User1", "User1#0", "ok");
            }

            @Override
            public void notifyWebViewerJoin(UUID mcUuid, String mcName) {
                joinCalls.incrementAndGet();
            }

            @Override
            public void notifyWebViewerLeave(UUID mcUuid) {
                leaveCalls.incrementAndGet();
            }

            @Override
            public void syncWebViewers(Map<UUID, String> viewers) {
                syncViewersCalls.incrementAndGet();
            }
        };

        wsHub = new WebSocketHub(
                wsSettings,
                sessionBackend,
                worldStateBackend,
                meshCacheBackend,
                paperBackend,
                clockMs::get);

        assets = new StaticAssetRegistry(path -> switch (path) {
            case "login.html" -> "<html><body>Login</body></html>".getBytes(StandardCharsets.UTF_8);
            case "index.html" -> "<html><body>Map</body></html>".getBytes(StandardCharsets.UTF_8);
            case "assets/login.css" -> "body { color: #fff; }".getBytes(StandardCharsets.UTF_8);
            case "assets/login.js" -> "console.log('login');".getBytes(StandardCharsets.UTF_8);
            case "vendor/three.module.min.js" -> "export const REVISION='170';".getBytes(StandardCharsets.UTF_8);
            default -> null;
        });

        MapHttpRouter.AuthBackend authBackend = new MapHttpRouter.AuthBackend() {
            @Override
            public DiscordOAuthService.LoginStartResult startLogin(String clientIp, long nowMs) {
                if (!loginAllowed.get()) {
                    return new DiscordOAuthService.LoginStartResult(
                            false, 429, "rate_limited", null, null);
                }
                return new DiscordOAuthService.LoginStartResult(
                        true, 302, null, "https://discord.com/oauth2/authorize?state=s1",
                        "fugu_map_oauth_state=s1; HttpOnly; Path=/map/auth");
            }

            @Override
            public DiscordOAuthService.AuthCallbackResult handleCallback(String code, String stateParam,
                    String stateCookie, String clientIp, long nowMs) {
                if (!callbackAllowed.get()) {
                    return new DiscordOAuthService.AuthCallbackResult(
                            false, 403, "invalid_or_expired_state", null, null,
                            "fugu_map_oauth_state=; Max-Age=0; Path=/map/auth");
                }
                SessionStore.WebSession s = sessions.get("sid-1");
                return new DiscordOAuthService.AuthCallbackResult(
                        true, 302, null, s,
                        SessionCookieSigner.COOKIE_NAME + "=sid-1; HttpOnly; Path=/map",
                        "fugu_map_oauth_state=; Max-Age=0; Path=/map/auth");
            }

            @Override
            public DiscordOAuthService.AuthCallbackResult handleDevMockLogin(Map<String, String> headersLowercase,
                    String discordUserId, UUID mcUuid, String mcName, String discordName, long nowMs) {
                return new DiscordOAuthService.AuthCallbackResult(
                        false, 403, "dev_mock_disabled", null, null, null);
            }

            @Override
            public Optional<SessionStore.WebSession> authenticateCookie(String cookieHeader, long nowMs) {
                Map<String, String> cookies = parseCookies(cookieHeader);
                String sid = cookies.get(SessionCookieSigner.COOKIE_NAME);
                if (sid == null) {
                    return Optional.empty();
                }
                return sessionBackend.findValidSession(sid, nowMs);
            }

            @Override
            public String buildClearCookieHeader(boolean secure) {
                return SessionCookieSigner.COOKIE_NAME + "=; HttpOnly; Max-Age=0; Path=/map";
            }

            @Override
            public boolean revokeSession(String sessionId) {
                return sessionBackend.revokeSession(sessionId);
            }
        };

        MapHttpRouter.CsrfBackend csrfBackend = (method, headers) -> {
            if (!"POST".equals(method) && !"PUT".equals(method) && !"DELETE".equals(method)) {
                return new CsrfGuard.CheckResult(false, "bad_method");
            }
            if (!PUBLIC_ORIGIN.equals(headers.get("origin"))) {
                return new CsrfGuard.CheckResult(false, "origin_mismatch");
            }
            if (!"same-origin".equals(headers.get("sec-fetch-site"))) {
                return new CsrfGuard.CheckResult(false, "sec_fetch_site");
            }
            if (!"1".equals(headers.get("x-fugu-csrf"))) {
                return new CsrfGuard.CheckResult(false, "missing_csrf_header");
            }
            return new CsrfGuard.CheckResult(true, "ok");
        };

        MapHttpRouter.StateBackend stateBackend = new MapHttpRouter.StateBackend() {
            @Override
            public boolean isPaperEstablished() {
                return paperEstablished.get();
            }

            @Override
            public List<?> projectActorsForViewer(UUID viewerMcUuid, long nowMs) {
                return worldStateBackend.projectActorsForViewer(viewerMcUuid, nowMs);
            }

            @Override
            public List<?> snapshotParties() {
                return worldStateBackend.snapshotParties();
            }

            @Override
            public List<?> snapshotEvents() {
                return worldStateBackend.snapshotEvents();
            }

            @Override
            public List<?> projectJukeboxForViewer(UUID viewerMcUuid) {
                return worldStateBackend.projectJukeboxForViewer(viewerMcUuid);
            }

            @Override
            public Map<String, Long> snapshotChunkRevisions() {
                return worldStateBackend.snapshotChunkRevisions();
            }

            @Override
            public CompletableFuture<Map<String, String>> callRpc(String method, Map<String, String> fields) {
                return CompletableFuture.completedFuture(Map.of("ok", "true", "method", method));
            }
        };

        MapHttpRouter.ProxyBackend proxyBackend = new MapHttpRouter.ProxyBackend() {
            @Override
            public ProxyResponse fetchBlockTexture(String sha256, String optionalBearerToken) {
                assertNull(optionalBearerToken, "browser Authorization header must never be forwarded");
                return new ProxyResponse(200, "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G'},
                        "private, max-age=300", "\"blk\"", null, false, null);
            }

            @Override
            public ProxyResponse fetchSkin(UUID uuid) {
                if (!USER_1_UUID.equals(uuid)) {
                    return new ProxyResponse(404, "application/json; charset=utf-8",
                            "{\"ok\":false}".getBytes(StandardCharsets.UTF_8),
                            "private, no-store", null, null, false, "unknown_uuid");
                }
                return new ProxyResponse(200, "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 1},
                        "private, max-age=300", "\"skin\"", null, false, null);
            }

            @Override
            public ProxyResponse fetchEmoji(String emojiId) {
                return new ProxyResponse(200, "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 2},
                        "private, max-age=86400", "\"emo\"", null, false, null);
            }

            @Override
            public ProxyResponse fetchJukebox(UUID viewerMcUuid, String sessionId, String kind, String rangeHeader) {
                if ("AUDIO".equals(kind) && rangeHeader != null) {
                    return new ProxyResponse(206, "audio/ogg", new byte[]{'O', 'g', 'g', 'S'},
                            "private, no-store", null, "bytes 0-3/100", true, null);
                }
                return new ProxyResponse(200, "COVER".equals(kind) ? "image/png" : "audio/ogg",
                        new byte[]{1, 2, 3}, "private, no-store", null, null, true, null);
            }
        };

        VanillaTextureArrayPacker.PackedTextureArray packedTextures = new VanillaTextureArrayPacker.PackedTextureArray(
                16, 1, new byte[]{1, 2, 3, 4}, Map.of(0, 0), "{\"tileSize\":16,\"layerCount\":1}", false);

        router = new MapHttpRouter(
                new MapHttpRouter.Settings(PUBLIC_ORIGIN, "www.knt5.com", true, 300_000L, List.of("123456789012345678")),
                assets,
                authBackend,
                csrfBackend,
                stateBackend,
                (world, cx, sy, cz) -> Optional.ofNullable(meshStore.get(world + ":" + cx + ":" + sy + ":" + cz)),
                packedTextures,
                proxyBackend,
                wsHub,
                clockMs::get);

        server = new MapHttpWsServer("127.0.0.1", 0, router, wsHub);
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
        if (wsHub != null) {
            wsHub.close();
        }
    }

    private String issueSession(String sid, UUID mcUuid, String name, String discordId) {
        long now = clockMs.get();
        sessions.put(sid, new SessionStore.WebSession(
                sid, discordId, mcUuid, name, name + "#0", now, now + 86_400_000L, now, false));
        return SessionCookieSigner.COOKIE_NAME + "=" + sid;
    }

    @Test
    void hostNormalizationRedirectsWwwBeforeAuthAndOtherPaths404() throws Exception {
        HttpReply redir = httpRequest("GET", "/map?foo=bar", Map.of("Host", "WWW.KNT5.COM:8789"), null);
        assertEquals(301, redir.status);
        assertEquals("https://knt5.com/map?foo=bar", redir.header("location"));
        assertSecurityHeaders(redir);

        HttpReply other = httpRequest("GET", "/other", Map.of("Host", "knt5.com"), null);
        assertEquals(404, other.status);
        assertSecurityHeaders(other);
    }

    @Test
    void unauthenticatedRequestsAreRejectedAndStaticAssetsAreRestrictedAnd404NotCached() throws Exception {
        HttpReply apiState = httpRequest("GET", "/map/api/state", Map.of("Host", "knt5.com"), null);
        assertEquals(401, apiState.status);
        assertSecurityHeaders(apiState);

        HttpReply wsNoAuth = httpRequest("GET", "/map/ws", Map.of(
                "Host", "knt5.com",
                "Origin", PUBLIC_ORIGIN,
                "Upgrade", "websocket",
                "Connection", "Upgrade",
                "Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==",
                "Sec-WebSocket-Version", "13"), null);
        assertEquals(401, wsNoAuth.status);
        assertSecurityHeaders(wsNoAuth);

        HttpReply mapHtml = httpRequest("GET", "/map", Map.of("Host", "knt5.com"), null);
        assertEquals(302, mapHtml.status);
        assertEquals("/map/login", mapHtml.header("location"));
        assertSecurityHeaders(mapHtml);

        HttpReply health = httpRequest("GET", "/map/health", Map.of("Host", "knt5.com"), null);
        assertEquals(200, health.status);
        assertTrue(MAPPER.readTree(health.body).get("ok").asBoolean());

        HttpReply loginHtml = httpRequest("GET", "/map/login", Map.of("Host", "knt5.com"), null);
        assertEquals(200, loginHtml.status);
        assertEquals("text/html; charset=utf-8", loginHtml.header("content-type"));

        HttpReply loginJs = httpRequest("GET", "/map/assets/login.js", Map.of("Host", "knt5.com"), null);
        assertEquals(200, loginJs.status);
        assertEquals("application/javascript; charset=utf-8", loginJs.header("content-type"));

        String cookie = issueSession("sid-traversal", USER_1_UUID, "User1", "d1");
        HttpReply traversal = httpRequest("GET", "/map/assets/../secret.txt",
                Map.of("Host", "knt5.com", "Cookie", cookie), null);
        assertEquals(404, traversal.status);

        // 404 misses must NOT populate StaticAssetRegistry cache, and overlong paths return empty
        int beforeMisses = assets.cachedAssetCount();
        for (int i = 0; i < 40; i++) {
            HttpReply miss = httpRequest("GET", "/map/assets/missing-" + i + ".js",
                    Map.of("Host", "knt5.com", "Cookie", cookie), null);
            assertEquals(404, miss.status);
        }
        assertEquals(beforeMisses, assets.cachedAssetCount());
        assertTrue(assets.resolve("assets/" + "x".repeat(300) + ".js").isEmpty());
    }

    @Test
    void httpParserRejectsSmugglingAndEmptyRequestAnd204OmitsContentLengthAndStripsCtl() throws Exception {
        String bigHeader = "X-Pad: " + "a".repeat(17_000) + "\r\n";
        HttpReply h431 = rawHttp("GET /map/health HTTP/1.1\r\nHost: knt5.com\r\n" + bigHeader + "\r\n");
        assertEquals(431, h431.status);

        HttpReply b413 = rawHttp("POST /map/auth/dev-login HTTP/1.1\r\nHost: knt5.com\r\nContent-Length: 70000\r\n\r\n");
        assertEquals(413, b413.status);

        assertEquals(400, rawHttp("GET /map/health HTTP/9.9\r\nHost: knt5.com\r\n\r\n").status);
        assertEquals(400, rawHttp("\r\n\r\n").status);
        assertEquals(400, rawHttp("POST /map/health HTTP/1.1\r\nHost: knt5.com\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n").status);
        assertEquals(400, rawHttp("POST /map/health HTTP/1.1\r\nHost: knt5.com\r\nContent-Length: 2\r\nContent-Length: 2\r\n\r\nhi").status);
        assertEquals(400, rawHttp("POST /map/health HTTP/1.1\r\nHost: knt5.com\r\nContent-Length: 2\r\nContent-Length: 3\r\n\r\nhi").status);
        assertEquals(400, rawHttp("GET /map/health HTTP/1.1\r\nHost: knt5.com\r\nX-Fold: a\r\n b\r\n\r\n").status);
        assertEquals(400, rawHttp("GET /map/health HTTP/1.1\r\nHost: knt5.com\r\nHost: knt5.com\r\n\r\n").status);
        assertEquals(400, rawHttp("GET /map/health HTTP/1.1\r\n\r\n").status);

        HttpReply head = httpRequest("HEAD", "/map/health", Map.of("Host", "knt5.com"), null);
        assertEquals(200, head.status);
        assertTrue(Integer.parseInt(head.header("content-length")) > 0);
        assertEquals(0, head.body.length);

        // Verify 204 omits Content-Length and strips all control characters from header values
        ByteArrayOutputStream raw204 = new ByteArrayOutputStream();
        HttpResponse resp204 = HttpResponse.empty(204).setHeader("X-Clean", "abc\u0007\u001F\u007Fdef");
        resp204.writeTo(raw204, false);
        String text204 = raw204.toString(StandardCharsets.ISO_8859_1);
        assertFalse(text204.toLowerCase(Locale.ROOT).contains("content-length"));
        assertTrue(text204.contains("X-Clean: abcdef\r\n"));
    }

    @Test
    void csrfEnforcedOnLogoutAndDevLoginAndLogoutRevokesSessionAndClosesWs4401() throws Exception {
        // dev-login must also enforce CSRF 3-header check
        HttpReply devNoCsrf = httpRequest("POST", "/map/auth/dev-login",
                Map.of("Host", "knt5.com"), "{}".getBytes(StandardCharsets.UTF_8));
        assertEquals(403, devNoCsrf.status);
        assertEquals("csrf_rejected", MAPPER.readTree(devNoCsrf.body).get("error").asText());

        HttpReply devWithCsrf = httpRequest("POST", "/map/auth/dev-login", Map.of(
                "Host", "knt5.com",
                "Origin", PUBLIC_ORIGIN,
                "Sec-Fetch-Site", "same-origin",
                "X-Fugu-CSRF", "1"), "{}".getBytes(StandardCharsets.UTF_8));
        assertEquals(403, devWithCsrf.status);
        assertEquals("dev_mock_disabled", MAPPER.readTree(devWithCsrf.body).get("error").asText());

        String cookie = issueSession("sid-logout", USER_1_UUID, "User1", "d1");
        try (WsClient ws = connectWs(cookie, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(ws.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(ws.readText()).get("type").asText());

            HttpReply noCsrf = httpRequest("POST", "/map/auth/logout",
                    Map.of("Host", "knt5.com", "Cookie", cookie), new byte[0]);
            assertEquals(403, noCsrf.status);
            assertSecurityHeaders(noCsrf);

            HttpReply okLogout = httpRequest("POST", "/map/auth/logout",
                    Map.of("Host", "knt5.com", "Cookie", cookie,
                            "Origin", PUBLIC_ORIGIN,
                            "Sec-Fetch-Site", "same-origin",
                            "X-Fugu-CSRF", "1"),
                    new byte[0]);
            assertEquals(200, okLogout.status);
            assertSecurityHeaders(okLogout);

            WebSocketFrame.Message close = ws.readMessage();
            assertTrue(close.isClose());
            assertEquals(4401, close.closeCode());
        }

        HttpReply after = httpRequest("GET", "/map/api/me", Map.of("Host", "knt5.com", "Cookie", cookie), null);
        assertEquals(401, after.status);
    }

    @Test
    void oauthFailuresRedirectToLoginWhenAcceptIncludesTextHtml() throws Exception {
        loginAllowed.set(false);
        HttpReply loginHtmlErr = httpRequest("GET", "/map/auth/login",
                Map.of("Host", "knt5.com", "Accept", "text/html,application/xhtml+xml"), null);
        assertEquals(302, loginHtmlErr.status);
        assertEquals("/map/login?error=rate_limited", loginHtmlErr.header("location"));

        HttpReply loginJsonErr = httpRequest("GET", "/map/auth/login",
                Map.of("Host", "knt5.com", "Accept", "application/json"), null);
        assertEquals(429, loginJsonErr.status);

        callbackAllowed.set(false);
        HttpReply cbHtmlErr = httpRequest("GET", "/map/auth/callback?code=c&state=s",
                Map.of("Host", "knt5.com", "Accept", "text/html"), null);
        assertEquals(302, cbHtmlErr.status);
        assertEquals("/map/login?error=invalid_or_expired_state", cbHtmlErr.header("location"));
        assertNotNull(cbHtmlErr.header("set-cookie"));
        assertTrue(cbHtmlErr.header("set-cookie").contains("Max-Age=0"));
    }

    @Test
    void wsRejectsBadUpgradeOriginAndEnforcesCapsSubscribeLimitsAndGenerationFence() throws Exception {
        String c1 = issueSession("sid-u1", USER_1_UUID, "User1", "d1");
        String c2 = issueSession("sid-u2", USER_2_UUID, "User2", "d2");
        String c3 = issueSession("sid-u3", USER_3_UUID, "User3", "d3");

        // Wrong Origin -> 403
        HttpReply badOrigin = httpRequest("GET", "/map/ws", Map.of(
                "Host", "knt5.com",
                "Cookie", c1,
                "Origin", "https://evil.example",
                "Upgrade", "websocket",
                "Connection", "Upgrade",
                "Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==",
                "Sec-WebSocket-Version", "13"), null);
        assertEquals(403, badOrigin.status);

        // HTTP/1.0, wrong WS version, or non-16-byte key -> 400
        HttpReply http10 = rawHttp("GET /map/ws HTTP/1.0\r\nHost: knt5.com\r\nCookie: " + c1
                + "\r\nOrigin: " + PUBLIC_ORIGIN
                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n");
        assertEquals(400, http10.status);

        HttpReply badVer = httpRequest("GET", "/map/ws", Map.of(
                "Host", "knt5.com",
                "Cookie", c1,
                "Origin", PUBLIC_ORIGIN,
                "Upgrade", "websocket",
                "Connection", "Upgrade",
                "Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==",
                "Sec-WebSocket-Version", "12"), null);
        assertEquals(400, badVer.status);

        HttpReply shortKey = httpRequest("GET", "/map/ws", Map.of(
                "Host", "knt5.com",
                "Cookie", c1,
                "Origin", PUBLIC_ORIGIN,
                "Upgrade", "websocket",
                "Connection", "Upgrade",
                "Sec-WebSocket-Key", "c2hvcnQ=",
                "Sec-WebSocket-Version", "13"), null);
        assertEquals(400, shortKey.status);

        try (WsClient u1a = connectWs(c1, PUBLIC_ORIGIN);
             WsClient u1b = connectWs(c1, PUBLIC_ORIGIN);
             WsClient u1c = connectWs(c1, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(u1a.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(u1a.readText()).get("type").asText());

            HttpReply u1Fourth = upgradeAttempt(c1, PUBLIC_ORIGIN);
            assertEquals(429, u1Fourth.status);

            try (WsClient u2a = connectWs(c2, PUBLIC_ORIGIN);
                 WsClient u2b = connectWs(c2, PUBLIC_ORIGIN)) {
                HttpReply globalSixth = upgradeAttempt(c3, PUBLIC_ORIGIN);
                assertEquals(429, globalSixth.status);
            }

            // Reject Integer.MIN_VALUE and invalid world names
            u1a.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world\",\"cx\":-2147483648,\"cz\":0,\"radius\":2}");
            JsonNode minErr = MAPPER.readTree(u1a.readText());
            assertEquals("error", minErr.get("type").asText());
            assertEquals("invalid_subscribe_params", minErr.get("code").asText());

            u1a.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world.bad\",\"cx\":0,\"cz\":0,\"radius\":2}");
            JsonNode worldErr = MAPPER.readTree(u1a.readText());
            assertEquals("error", worldErr.get("type").asText());
            assertEquals("invalid_subscribe_params", worldErr.get("code").asText());

            u1a.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world\",\"cx\":0,\"cz\":0,\"radius\":13}");
            JsonNode radErr = MAPPER.readTree(u1a.readText());
            assertEquals("error", radErr.get("type").asText());
            assertEquals("invalid_subscribe_radius", radErr.get("code").asText());

            // Generation fence: pause 'world' disk read, switch to 'world_nether', release pause -> only world_nether arrives
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch pause = new CountDownLatch(1);
            meshReadEnteredLatch.set(entered);
            meshReadPauseLatch.set(pause);
            u1a.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world\",\"cx\":0,\"cz\":0,\"radius\":2}");
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            u1a.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world_nether\",\"cx\":0,\"cz\":0,\"radius\":2}");
            WebSocketFrame.Message netherBin = u1a.readMessage();
            assertTrue(netherBin.isBinary());
            assertArrayEquals(new byte[]{'F', 'M', '3', 'D', 1, 3, 3}, netherBin.payload());
            pause.countDown();
            meshReadPauseLatch.set(null);
            meshReadEnteredLatch.set(null);

            for (int i = 0; i < 2; i++) {
                u1a.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world_nether\",\"cx\":0,\"cz\":0,\"radius\":2}");
                WebSocketFrame.Message bin = u1a.readMessage();
                assertTrue(bin.isBinary());
                assertArrayEquals(new byte[]{'F', 'M', '3', 'D', 1, 3, 3}, bin.payload());
            }
            // 5th subscribe within 1s -> rate_limited
            u1a.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world_nether\",\"cx\":1,\"cz\":0,\"radius\":2}");
            JsonNode rateErr = MAPPER.readTree(u1a.readText());
            assertEquals("error", rateErr.get("type").asText());
            assertEquals("rate_limited", rateErr.get("code").asText());

            // Ping -> Pong
            u1a.sendText("{\"type\":\"ping\",\"t\":42}");
            JsonNode pong = MAPPER.readTree(u1a.readText());
            assertEquals("pong", pong.get("type").asText());
            assertEquals(42, pong.get("t").asInt());
            assertTrue(pong.has("serverTimeMs"));

            // POV denied -> pov_revoked + error
            povAllowed.set(false);
            u1a.sendText("{\"type\":\"pov_start\",\"targetUuid\":\"" + USER_2_UUID + "\",\"mode\":\"1P\"}");
            JsonNode povResp1 = MAPPER.readTree(u1a.readText());
            JsonNode povResp2 = MAPPER.readTree(u1a.readText());
            assertTrue("pov_revoked".equals(povResp1.get("type").asText())
                    || "pov_revoked".equals(povResp2.get("type").asText()));

            // FMA2 actor delta broadcast + radius-filtered FM3D mesh delta + motion + whisper
            wsHub.broadcastActorDeltas();
            WebSocketFrame.Message fma2Msg = u1a.readMessage();
            assertTrue(fma2Msg.isBinary());
            MapActorDeltaCodec.Frame decodedFma2 = MapActorDeltaCodec.decode(fma2Msg.payload());
            assertEquals(1, decodedFma2.actors().size());

            wsHub.broadcastMeshDelta("world_nether", 50, 4, 50, new byte[]{'F', 'M', '3', 'D', 9});
            wsHub.broadcastMeshDelta("world_nether", 1, 4, 1, new byte[]{'F', 'M', '3', 'D', 2});
            WebSocketFrame.Message meshMsg = u1a.readMessage();
            assertTrue(meshMsg.isBinary());
            assertArrayEquals(new byte[]{'F', 'M', '3', 'D', 2}, meshMsg.payload());

            motionAllowed.set(false);
            wsHub.broadcastMotion(USER_2_UUID, "PLAY", "slash", 1.0f, 0, "");
            wsHub.deliverWhisper("User2", USER_1_UUID, "secret hi");
            JsonNode whisperMsg = MAPPER.readTree(u1a.readText());
            assertEquals("whisper", whisperMsg.get("type").asText());
            assertEquals("User2", whisperMsg.get("fromName").asText());
            assertEquals("secret hi", whisperMsg.get("message").asText());
        }
    }

    @Test
    void jukeboxListenSyncAndVisibilityRevocationWorkEndToEnd() throws Exception {
        String c1 = issueSession("sid-jb", USER_1_UUID, "User1", "d1");
        GatewayWorldState.JukeboxEntry backpackEntry = new GatewayWorldState.JukeboxEntry(
                "jb-1", "BACKPACK", USER_2_UUID, "User2", "world", 10, 64, 10,
                32, "Track One", "Artist A", "h1", "c1", 1234L, 90_000L, false);
        jukeboxByViewer.put(USER_1_UUID, List.of(backpackEntry));

        try (WsClient ws = connectWs(c1, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(ws.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(ws.readText()).get("type").asText());

            // Unauthorized session -> jukebox_revoke
            ws.sendText("{\"type\":\"jukebox_listen\",\"sessionId\":\"jb-secret\"}");
            JsonNode unauth = MAPPER.readTree(ws.readText());
            assertEquals("jukebox_revoke", unauth.get("type").asText());
            assertEquals("jb-secret", unauth.get("sessionId").asText());

            // Authorized BACKPACK session -> jukebox_sync with both paused & playing
            ws.sendText("{\"type\":\"jukebox_listen\",\"sessionId\":\"jb-1\"}");
            JsonNode sync = MAPPER.readTree(ws.readText());
            assertEquals("jukebox_sync", sync.get("type").asText());
            assertEquals("jb-1", sync.get("sessionId").asText());
            assertEquals("Track One", sync.get("trackTitle").asText());
            assertFalse(sync.get("paused").asBoolean());
            assertTrue(sync.get("playing").asBoolean());

            // Unsubscribed connection must NOT receive empty FMA2 on broadcastActorDeltas;
            // visibility loss still emits jukebox_revoke directly.
            jukeboxByViewer.remove(USER_1_UUID);
            wsHub.broadcastActorDeltas();
            JsonNode revoked = MAPPER.readTree(ws.readText());
            assertEquals("jukebox_revoke", revoked.get("type").asText());
            assertEquals("jb-1", revoked.get("sessionId").asText());
        }
    }

    @Test
    void jukeboxRevokeDoesNotLeakToUnauthorizedViewer() throws Exception {
        String c1 = issueSession("sid-jb-auth", USER_1_UUID, "User1", "d1");
        String c3 = issueSession("sid-jb-unauth", USER_3_UUID, "User3", "d3");
        GatewayWorldState.JukeboxEntry privateEntry = new GatewayWorldState.JukeboxEntry(
                "jb-private", "BACKPACK", USER_2_UUID, "User2", "world", 10, 64, 10,
                32, "Secret Track", "Artist", "h2", "c2", 0L, 60_000L, false);
        jukeboxByViewer.put(USER_1_UUID, List.of(privateEntry));

        try (WsClient authWs = connectWs(c1, PUBLIC_ORIGIN);
             WsClient unauthWs = connectWs(c3, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(authWs.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(authWs.readText()).get("type").asText());
            assertEquals("hello", MAPPER.readTree(unauthWs.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(unauthWs.readText()).get("type").asText());

            // Stopping jb-private must notify authorized viewer (User1) but NEVER unauthorized viewer (User3)
            wsHub.broadcastJukeboxRevoke("jb-private", "stopped");
            JsonNode authRevoke = MAPPER.readTree(authWs.readText());
            assertEquals("jukebox_revoke", authRevoke.get("type").asText());
            assertEquals("jb-private", authRevoke.get("sessionId").asText());

            unauthWs.sendText("{\"type\":\"ping\",\"t\":77}");
            JsonNode unauthNext = MAPPER.readTree(unauthWs.readText());
            assertEquals("pong", unauthNext.get("type").asText());
            assertEquals(77, unauthNext.get("t").asInt());
        }
    }

    @Test
    void slowReadConnectionDoesNotBlockOtherBroadcastsAndClosesQuickly4401() throws Exception {
        String c1 = issueSession("sid-fast", USER_1_UUID, "User1", "d1");
        String c2 = issueSession("sid-slow", USER_2_UUID, "User2", "d2");

        try (WsClient fast = connectWs(c1, PUBLIC_ORIGIN);
             WsClient slow = connectWs(c2, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(fast.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(fast.readText()).get("type").asText());

            // Saturate slow connection's bounded queue without reading from 'slow'
            long startMs = System.currentTimeMillis();
            for (int i = 0; i < 80; i++) {
                wsHub.deliverWhisper("Admin", USER_2_UUID, "burst-" + i + "-" + "x".repeat(512));
            }
            wsHub.deliverWhisper("Admin", USER_1_UUID, "hello-fast");
            long elapsedMs = System.currentTimeMillis() - startMs;
            assertTrue(elapsedMs < 1_000L, "Broadcasts must never block on slow-reading client: " + elapsedMs + "ms");

            JsonNode fastMsg = MAPPER.readTree(fast.readText());
            assertEquals("whisper", fastMsg.get("type").asText());
            assertEquals("hello-fast", fastMsg.get("message").asText());

            // Disconnecting slow/stalled connection must not deadlock
            long closeStart = System.currentTimeMillis();
            wsHub.disconnectBySessionIds(List.of("sid-slow"), WebSocketFrame.CLOSE_AUTH_REVOKED, "revoked");
            long closeElapsed = System.currentTimeMillis() - closeStart;
            assertTrue(closeElapsed < 1_000L, "Close must not deadlock on slow socket: " + closeElapsed + "ms");
        }
    }

    @Test
    void wsToctouRevokedBeforeServeConnectionCloses4401() throws Exception {
        String sid = "sid-toctou";
        issueSession(sid, USER_1_UUID, "User1", "d1");
        WebSocketHub.SlotReservation res = wsHub.tryReserveSlot(USER_1_UUID).orElseThrow();
        SessionStore.WebSession session = sessions.get(sid);
        sessions.put(sid, new SessionStore.WebSession(
                sid, "d1", USER_1_UUID, "User1", "User1#0",
                session.createdAtMs(), session.expiresAtMs(), session.lastVerifiedMs(), true));

        try (ServerSocket ss = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
             Socket client = new Socket("127.0.0.1", ss.getLocalPort());
             Socket serverSide = ss.accept()) {
            client.setSoTimeout(3000);
            Thread t = Thread.ofVirtual().start(() -> {
                try {
                    wsHub.serveConnection(res, session, serverSide,
                            serverSide.getInputStream(), serverSide.getOutputStream());
                } catch (IOException ignored) {
                }
            });
            WebSocketFrame.Message msg = WebSocketFrame.readMessage(
                    client.getInputStream(), false, WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES, null);
            assertTrue(msg.isClose());
            assertEquals(4401, msg.closeCode());
            t.join(2000);
        }
    }

    @Test
    void revocationAndPaperDisconnectFailClosed503AndReverifyDoesNotExtendOrAllowUuidChange() throws Exception {
        String c1 = issueSession("sid-rev", USER_1_UUID, "User1", "d1");
        String c2 = issueSession("sid-exp", USER_2_UUID, "User2", "d2");
        String c3 = issueSession("sid-ok", USER_1_UUID, "User1", "d3");
        long origExpiryC3 = sessions.get("sid-ok").expiresAtMs();

        try (WsClient ws1 = connectWs(c1, PUBLIC_ORIGIN);
             WsClient ws2 = connectWs(c2, PUBLIC_ORIGIN);
             WsClient ws3 = connectWs(c3, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(ws1.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(ws1.readText()).get("type").asText());
            assertEquals("hello", MAPPER.readTree(ws2.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(ws2.readText()).get("type").asText());
            assertEquals("hello", MAPPER.readTree(ws3.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(ws3.readText()).get("type").asText());

            // Immediate revocation push -> 4401
            wsHub.disconnectBySessionIds(List.of("sid-rev"), WebSocketFrame.CLOSE_AUTH_REVOKED, "unlinked");
            WebSocketFrame.Message close1 = ws1.readMessage();
            assertTrue(close1.isClose());
            assertEquals(4401, close1.closeCode());

            // 5-min reverify while Paper is UP: d2 throws -> fail-closed 4401 disconnect WITHOUT revoking sid-exp;
            // d3 succeeds WITHOUT extending expiresAtMs
            clockMs.addAndGet(305_000L);
            reverifyThrowDiscordId.set("d2");
            wsHub.runPeriodicReverify(clockMs.get());
            WebSocketFrame.Message close2OnThrow = ws2.readMessage();
            assertTrue(close2OnThrow.isClose());
            assertEquals(4401, close2OnThrow.closeCode());
            assertFalse(sessions.get("sid-exp").revoked(), "Exception during reverify must not permanently revoke DB session");
            assertEquals(origExpiryC3, sessions.get("sid-ok").expiresAtMs());
            assertEquals(clockMs.get(), sessions.get("sid-ok").lastVerifiedMs());
            reverifyThrowDiscordId.set(null);

            // sid-exp can reconnect while Paper is UP; UUID change during reverify revokes only d3 (sid-ok)
            try (WsClient ws2b = connectWs(c2, PUBLIC_ORIGIN)) {
                assertEquals("hello", MAPPER.readTree(ws2b.readText()).get("type").asText());
                assertEquals("state", MAPPER.readTree(ws2b.readText()).get("type").asText());

                clockMs.addAndGet(305_000L);
                reverifyUuidOverrides.put("d3", USER_3_UUID);
                wsHub.runPeriodicReverify(clockMs.get());
                WebSocketFrame.Message close3 = ws3.readMessage();
                assertTrue(close3.isClose());
                assertEquals(4401, close3.closeCode());
                assertTrue(sessions.get("sid-ok").revoked());
                assertFalse(sessions.get("sid-exp").revoked());

                // Paper disconnects: within reverifyIntervalMs -> /map/api/state is 503 while /map/api/me stays 200
                paperEstablished.set(false);
                assertEquals(503, httpRequest("GET", "/map/api/state", Map.of("Host", "knt5.com", "Cookie", c2), null).status);
                assertEquals(200, httpRequest("GET", "/map/api/me", Map.of("Host", "knt5.com", "Cookie", c2), null).status);

                // Advance past reverifyIntervalMs while Paper is down -> /map/api/me, /map/api/meshes/*, /map/api/state all 503
                clockMs.addAndGet(305_000L);
                assertEquals(503, httpRequest("GET", "/map/api/state", Map.of("Host", "knt5.com", "Cookie", c2), null).status);
                assertEquals(503, httpRequest("GET", "/map/api/me", Map.of("Host", "knt5.com", "Cookie", c2), null).status);
                assertEquals(503, httpRequest("GET", "/map/api/meshes/world/0/4/0.fm3d", Map.of("Host", "knt5.com", "Cookie", c2), null).status);

                wsHub.runPeriodicReverify(clockMs.get());
                WebSocketFrame.Message close2 = ws2b.readMessage();
                assertTrue(close2.isClose());
                assertEquals(4401, close2.closeCode());
            }

            HttpReply logoutWhenDown = httpRequest("POST", "/map/auth/logout", Map.of(
                    "Host", "knt5.com",
                    "Cookie", c2,
                    "Origin", PUBLIC_ORIGIN,
                    "Sec-Fetch-Site", "same-origin",
                    "X-Fugu-CSRF", "1"), new byte[0]);
            assertEquals(200, logoutWhenDown.status);
        }
    }

    @Test
    void apiEndpointsMeshesTexturesSkinsEmojisJukeboxWhisperAndChatRoundTrip() throws Exception {
        String cookie = issueSession("sid-api", USER_1_UUID, "User1", "d1");
        Map<String, String> authHeaders = Map.of("Host", "knt5.com", "Cookie", cookie);

        HttpReply me = httpRequest("GET", "/map/api/me", authHeaders, null);
        assertEquals(200, me.status);
        assertEquals(USER_1_UUID.toString(), MAPPER.readTree(me.body).get("mcUuid").asText());

        HttpReply state = httpRequest("GET", "/map/api/state", authHeaders, null);
        assertEquals(200, state.status);
        assertTrue(MAPPER.readTree(state.body).has("actors"));

        HttpReply manifest = httpRequest("GET", "/map/api/textures/manifest.json", authHeaders, null);
        assertEquals(200, manifest.status);
        assertEquals(16, MAPPER.readTree(manifest.body).get("tileSize").asInt());

        HttpReply arrayBin = httpRequest("GET", "/map/api/textures/array.bin", authHeaders, null);
        assertEquals(200, arrayBin.status);
        assertArrayEquals(new byte[]{1, 2, 3, 4}, arrayBin.body);

        HttpReply mesh = httpRequest("GET", "/map/api/meshes/world/0/4/0.fm3d", authHeaders, null);
        assertEquals(200, mesh.status);
        assertArrayEquals(new byte[]{'F', 'M', '3', 'D', 1, 9, 9}, mesh.body);

        HttpReply invalidMeshWorld = httpRequest("GET", "/map/api/meshes/world.bad/0/4/0.fm3d", authHeaders, null);
        assertEquals(400, invalidMeshWorld.status);

        Map<String, String> blkHeaders = new LinkedHashMap<>(authHeaders);
        blkHeaders.put("Authorization", "Bearer evil-browser-token");
        HttpReply blk = httpRequest("GET", "/map/api/blocks/textures/" + SHA_VALID + ".png", blkHeaders, null);
        assertEquals(200, blk.status);
        assertEquals("image/png", blk.header("content-type"));

        HttpReply skinOk = httpRequest("GET", "/map/api/skins/" + USER_1_UUID + ".png", authHeaders, null);
        assertEquals(200, skinOk.status);

        HttpReply skinUnknown = httpRequest("GET", "/map/api/skins/" + USER_2_UUID + ".png", authHeaders, null);
        assertEquals(404, skinUnknown.status);

        HttpReply emoji = httpRequest("GET", "/map/api/emojis/123456789012345678", authHeaders, null);
        assertEquals(200, emoji.status);

        Map<String, String> rangeHeaders = new LinkedHashMap<>(authHeaders);
        rangeHeaders.put("Range", "bytes=0-3");
        HttpReply jbAudio = httpRequest("GET", "/map/api/jukebox/audio/sess1", rangeHeaders, null);
        assertEquals(206, jbAudio.status);
        assertEquals("bytes 0-3/100", jbAudio.header("content-range"));

        HttpReply jbCover = httpRequest("GET", "/map/api/jukebox/cover/sess1", authHeaders, null);
        assertEquals(200, jbCover.status);
        assertEquals("image/png", jbCover.header("content-type"));

        Map<String, String> postHeaders = new LinkedHashMap<>(authHeaders);
        postHeaders.put("Origin", PUBLIC_ORIGIN);
        postHeaders.put("Sec-Fetch-Site", "same-origin");
        postHeaders.put("X-Fugu-CSRF", "1");
        HttpReply whisper = httpRequest("POST", "/map/api/whisper", postHeaders,
                "{\"targetName\":\"User2\",\"message\":\"hi\"}".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, whisper.status);
        assertEquals("whisper.fromWeb", MAPPER.readTree(whisper.body).get("method").asText());

        HttpReply chat = httpRequest("POST", "/map/api/chat", postHeaders,
                "{\"message\":\"hello world\"}".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, chat.status);
        assertEquals("chat.fromWeb", MAPPER.readTree(chat.body).get("method").asText());
    }

    @Test
    void subscribeChunks100SectionsDoesNotDisconnectAndWorldSwitchDiscardsStaleMeshQueue() throws Exception {
        for (int cx = 0; cx < 10; cx++) {
            for (int cz = 0; cz < 10; cz++) {
                meshStore.put("world_bulk:" + cx + ":4:" + cz, new byte[]{'F', 'M', '3', 'D', (byte) cx, (byte) cz});
            }
        }
        String c1 = issueSession("sid-bulk", USER_1_UUID, "User1", "d1");
        try (WsClient ws = connectWs(c1, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(ws.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(ws.readText()).get("type").asText());

            ws.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world_bulk\",\"cx\":5,\"cz\":5,\"radius\":10}");
            int received = 0;
            for (int i = 0; i < 100; i++) {
                WebSocketFrame.Message m = ws.readMessage();
                assertTrue(m.isBinary(), "Expected FM3D binary frame #" + i);
                assertEquals('F', m.payload()[0]);
                assertEquals('M', m.payload()[1]);
                assertEquals('3', m.payload()[2]);
                assertEquals('D', m.payload()[3]);
                received++;
            }
            assertEquals(100, received);

            ws.sendText("{\"type\":\"ping\",\"t\":100}");
            JsonNode pong = MAPPER.readTree(ws.readText());
            assertEquals("pong", pong.get("type").asText());
            assertEquals(100, pong.get("t").asInt());
        }

        // Unit-level deterministic queue-full + delta-nonblocking + world-switch stale-mesh discard
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        CountDownLatch firstWriteEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstWrite = new CountDownLatch(1);
        CountDownLatch secondWriteDone = new CountDownLatch(1);
        AtomicInteger writeCount = new AtomicInteger(0);
        OutputStream blockingOut = new FilterOutputStream(sink) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                int n = writeCount.incrementAndGet();
                if (n == 1) {
                    firstWriteEntered.countDown();
                    try {
                        releaseFirstWrite.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                out.write(b, off, len);
                if (n == 2) {
                    secondWriteDone.countDown();
                }
            }
        };
        try (Socket dummySocket = new Socket()) {
            WebSocketConnection conn = new WebSocketConnection(
                    "sid-q", USER_1_UUID, "User1", "d1", 1000L, dummySocket, blockingOut);
            long gen1 = conn.setSubscription("world_a", 0, 0, 5);
            assertTrue(conn.sendText("{\"type\":\"hello\"}"));
            assertTrue(firstWriteEntered.await(2, TimeUnit.SECONDS));

            for (int i = 0; i < WebSocketConnection.MAX_MESH_QUEUE_SIZE; i++) {
                assertTrue(conn.sendBinaryMeshBackfill(new byte[]{'F', 'M', '3', 'D', 1, (byte) i}, gen1, 1000L));
            }
            // Real-time delta when meshQueue is full must return false WITHOUT closing socket
            assertEquals(gen1, conn.subscriptionGenIfSubscribed("world_a", 0, 0));
            assertEquals(-1L, conn.subscriptionGenIfSubscribed("world_b", 0, 0));
            assertFalse(conn.sendBinaryMeshDelta(new byte[]{'F', 'M', '3', 'D', 2, 0}, gen1));
            assertFalse(conn.isClosed());

            // 33rd backfill blocks waiting for space, then aborts cleanly on world switch
            CountDownLatch backfillEntered = new CountDownLatch(1);
            CompletableFuture<Boolean> blockedBackfill = CompletableFuture.supplyAsync(() -> {
                backfillEntered.countDown();
                return conn.sendBinaryMeshBackfill(new byte[]{'F', 'M', '3', 'D', 1, 99}, gen1, 10_000L);
            });
            assertTrue(backfillEntered.await(2, TimeUnit.SECONDS));
            Thread.sleep(20);

            long gen2 = conn.setSubscription("world_b", 0, 0, 2);
            assertFalse(blockedBackfill.get(2, TimeUnit.SECONDS));
            assertFalse(conn.isClosed());
            // Stale generation passed to sendBinaryMeshDelta after world switch must be rejected
            assertFalse(conn.sendBinaryMeshDelta(new byte[]{'F', 'M', '3', 'D', 88, 88}, gen1));
            assertEquals(gen2, conn.subscriptionGenIfSubscribed("world_b", 0, 0));
            assertEquals(-1L, conn.subscriptionGenIfSubscribed("world_a", 0, 0));

            byte[] newWorldMesh = new byte[]{'F', 'M', '3', 'D', 77, 77};
            assertTrue(conn.sendBinaryMeshBackfill(newWorldMesh, gen2, 1000L));
            releaseFirstWrite.countDown();
            assertTrue(secondWriteDone.await(2, TimeUnit.SECONDS));
            conn.close(WebSocketFrame.CLOSE_NORMAL, "done");

            ByteArrayInputStream written = new ByteArrayInputStream(sink.toByteArray());
            WebSocketFrame.Message m1 = WebSocketFrame.readMessage(written, false, WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES, null);
            WebSocketFrame.Message m2 = WebSocketFrame.readMessage(written, false, WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES, null);
            WebSocketFrame.Message m3 = WebSocketFrame.readMessage(written, false, WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES, null);
            assertTrue(m1.isText());
            assertTrue(m2.isBinary());
            assertArrayEquals(newWorldMesh, m2.payload());
            assertTrue(m3.isClose());
            assertEquals(WebSocketFrame.CLOSE_NORMAL, m3.closeCode());
        }
    }

    @Test
    void externalInitiateClose4401AndCloseQuietlyRaceDoesNotDropCloseFrame() throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        CountDownLatch firstWriteEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstWrite = new CountDownLatch(1);
        AtomicBoolean firstWrite = new AtomicBoolean(true);
        OutputStream blockingOut = new FilterOutputStream(sink) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                if (firstWrite.compareAndSet(true, false)) {
                    firstWriteEntered.countDown();
                    try {
                        releaseFirstWrite.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                out.write(b, off, len);
            }
        };
        try (Socket dummySocket = new Socket()) {
            WebSocketConnection conn = new WebSocketConnection(
                    "sid-race", USER_1_UUID, "User1", "d1", 1000L, dummySocket, blockingOut);
            assertTrue(conn.sendText("{\"type\":\"ping\"}"));
            assertTrue(firstWriteEntered.await(2, TimeUnit.SECONDS));

            assertTrue(conn.initiateClose(WebSocketFrame.CLOSE_AUTH_REVOKED, "revoked"));
            CountDownLatch closeQuietlyEntered = new CountDownLatch(1);
            CompletableFuture<Void> closeQuietlyFuture = CompletableFuture.runAsync(() -> {
                closeQuietlyEntered.countDown();
                conn.closeQuietly();
            });
            assertTrue(closeQuietlyEntered.await(2, TimeUnit.SECONDS));
            Thread.sleep(5);
            releaseFirstWrite.countDown();
            closeQuietlyFuture.get(2, TimeUnit.SECONDS);

            ByteArrayInputStream written = new ByteArrayInputStream(sink.toByteArray());
            WebSocketFrame.Message m1 = WebSocketFrame.readMessage(written, false, WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES, null);
            WebSocketFrame.Message m2 = WebSocketFrame.readMessage(written, false, WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES, null);
            assertTrue(m1.isText());
            assertTrue(m2.isClose());
            assertEquals(4401, m2.closeCode());
        }
    }

    @Test
    void multiTabViewerJoinAndLeaveNotificationsAreAccurateAndOrdered() throws Exception {
        String c1 = issueSession("sid-mt", USER_1_UUID, "User1", "d1");
        try (WsClient tab1 = connectWs(c1, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(tab1.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(tab1.readText()).get("type").asText());
            awaitCondition(() -> joinCalls.get() == 1);
            assertEquals(0, leaveCalls.get());

            try (WsClient tab2 = connectWs(c1, PUBLIC_ORIGIN)) {
                assertEquals("hello", MAPPER.readTree(tab2.readText()).get("type").asText());
                assertEquals("state", MAPPER.readTree(tab2.readText()).get("type").asText());
                assertEquals(1, joinCalls.get());
                assertEquals(0, leaveCalls.get());

                // Closing tab1 while tab2 remains open must NOT trigger leave
                tab1.close();
                awaitCondition(() -> wsHub.activeConnectionCount() == 1);
                tab2.sendText("{\"type\":\"ping\",\"t\":9}");
                assertEquals("pong", MAPPER.readTree(tab2.readText()).get("type").asText());
                assertEquals(0, leaveCalls.get());
            }
            // Closing last remaining tab (tab2) must trigger leave exactly once
            awaitCondition(() -> wsHub.activeConnectionCount() == 0 && leaveCalls.get() == 1);
            assertEquals(1, joinCalls.get());
            assertEquals(1, leaveCalls.get());
        }
    }

    @Test
    void unsubscribedConnectionDoesNotReceiveEmptyFma2OnBroadcastActorDeltas() throws Exception {
        String c1 = issueSession("sid-unsub", USER_1_UUID, "User1", "d1");
        try (WsClient ws = connectWs(c1, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(ws.readText()).get("type").asText());
            assertEquals("state", MAPPER.readTree(ws.readText()).get("type").asText());

            wsHub.broadcastActorDeltas();
            ws.sendText("{\"type\":\"ping\",\"t\":55}");
            JsonNode pong = MAPPER.readTree(ws.readText());
            assertEquals("pong", pong.get("type").asText());
            assertEquals(55, pong.get("t").asInt());

            ws.sendText("{\"type\":\"subscribe_chunks\",\"world\":\"world\",\"cx\":0,\"cz\":0,\"radius\":1}");
            WebSocketFrame.Message mesh = ws.readMessage();
            assertTrue(mesh.isBinary());

            wsHub.broadcastActorDeltas();
            WebSocketFrame.Message fma2 = ws.readMessage();
            assertTrue(fma2.isBinary());
            MapActorDeltaCodec.Frame decoded = MapActorDeltaCodec.decode(fma2.payload());
            assertEquals(1, decoded.actors().size());
        }
    }

    @Test
    void steadyFullSyncAppliedBroadcastsSingleStateSnapshotAndEstablishedOnlySyncsViewers() throws Exception {
        GatewayWorldState.JukeboxEntry activeJb = new GatewayWorldState.JukeboxEntry(
                "jb-ended", "BACKPACK", USER_2_UUID, "User2", "world", 10, 64, 10,
                32, "Track Old", "Artist", "h1", "c1", 0L, 60_000L, false);
        jukeboxByViewer.put(USER_1_UUID, List.of(activeJb));
        actorsByViewer.put(USER_1_UUID, List.of(
                Map.of("uuid", USER_1_UUID.toString(), "name", "User1")));

        String c1 = issueSession("sid-fs", USER_1_UUID, "User1", "d1");
        try (WsClient ws = connectWs(c1, PUBLIC_ORIGIN)) {
            assertEquals("hello", MAPPER.readTree(ws.readText()).get("type").asText());
            JsonNode initialState = MAPPER.readTree(ws.readText());
            assertEquals("state", initialState.get("type").asText());
            assertEquals(1, initialState.get("actors").size());
            assertEquals(1, initialState.get("jukebox").size());

            // Simulate steady FULL_SYNC: restricted-world actor & new joiner visible, party/event updated, jukebox ended
            actorsByViewer.put(USER_1_UUID, List.of(
                    Map.of("uuid", USER_1_UUID.toString(), "name", "User1"),
                    Map.of("uuid", USER_2_UUID.toString(), "name", "RecoveredPlayer"),
                    Map.of("uuid", USER_3_UUID.toString(), "name", "FreshJoinerFullName")));
            partiesSnapshot.set(List.of(Map.of("partyId", "p1", "name", "Alpha")));
            eventsSnapshot.set(List.of(Map.of("eventId", "e1", "title", "Boss")));
            jukeboxByViewer.remove(USER_1_UUID);

            wsHub.onPaperFullSyncApplied();
            wsHub.onPaperFullSyncEstablished();
            awaitCondition(() -> syncViewersCalls.get() == 1);

            ws.sendText("{\"type\":\"ping\",\"t\":777}");

            JsonNode steadyState = MAPPER.readTree(ws.readText());
            assertEquals("state", steadyState.get("type").asText());
            assertEquals(3, steadyState.get("actors").size());
            assertEquals("FreshJoinerFullName", steadyState.get("actors").get(2).get("name").asText());
            assertEquals(1, steadyState.get("parties").size());
            assertEquals(1, steadyState.get("events").size());
            assertEquals(0, steadyState.get("jukebox").size());

            // Next frame must be pong directly, proving onPaperFullSyncEstablished did NOT duplicate type=state
            JsonNode pong = MAPPER.readTree(ws.readText());
            assertEquals("pong", pong.get("type").asText());
            assertEquals(777, pong.get("t").asInt());
        }
    }

    private static void awaitCondition(java.util.function.BooleanSupplier cond) throws InterruptedException {
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Timed out waiting for condition");
            }
            Thread.sleep(10);
        }
    }

    @Test
    void realMapGatewayMainLifecycleDevLoginSkinWsAndLogout(@TempDir Path tmpDir) throws Exception {
        MapGatewayConfig cfg = MapGatewayConfig.builder()
                .publicHost("127.0.0.1")
                .publicPort(0)
                .paperHost("127.0.0.1")
                .paperPort(65_534)
                .mediaGatewayBaseUrl("http://127.0.0.1:8787")
                .publicOrigin("https://knt5.com/")
                .production(false)
                .allowDevMockAuth(true)
                .devMockToken("dev-mock-token-123456")
                .sessionsDbPath(tmpDir.resolve("sessions.db"))
                .cacheDir(tmpDir.resolve("cache"))
                .build();

        try (MapGatewayMain gateway = new MapGatewayMain(cfg)) {
            gateway.start();
            int port = gateway.localPort();
            assertTrue(port > 0);

            HttpReply health = httpRequest(port, "GET", "/map/health", Map.of("Host", "knt5.com"), null);
            assertEquals(200, health.status);
            assertTrue(MAPPER.readTree(health.body).get("ok").asBoolean());

            // Dev login requires CSRF 3 headers and registers known profile for /map/api/skins/*
            byte[] devBody = ("{\"discordUserId\":\"999\",\"mcUuid\":\"" + USER_1_UUID
                    + "\",\"mcName\":\"RealUser\"}").getBytes(StandardCharsets.UTF_8);
            HttpReply devOk = httpRequest(port, "POST", "/map/auth/dev-login", Map.of(
                    "Host", "knt5.com",
                    "Origin", "https://knt5.com",
                    "Sec-Fetch-Site", "same-origin",
                    "X-Fugu-CSRF", "1",
                    "X-Fugu-Dev-Mock-Token", "dev-mock-token-123456"), devBody);
            assertEquals(200, devOk.status);
            String setCookie = devOk.header("set-cookie");
            assertNotNull(setCookie);
            String cookiePair = setCookie.split(";", 2)[0];

            HttpReply me = httpRequest(port, "GET", "/map/api/me",
                    Map.of("Host", "knt5.com", "Cookie", cookiePair), null);
            assertEquals(200, me.status);
            assertEquals("RealUser", MAPPER.readTree(me.body).get("mcName").asText());

            HttpReply skin = httpRequest(port, "GET", "/map/api/skins/" + USER_1_UUID + ".png",
                    Map.of("Host", "knt5.com", "Cookie", cookiePair), null);
            assertEquals(200, skin.status);
            assertEquals("image/png", skin.header("content-type"));

            try (WsClient ws = connectWs(port, cookiePair, "https://knt5.com")) {
                JsonNode hello = MAPPER.readTree(ws.readText());
                assertEquals("hello", hello.get("type").asText());
                assertEquals("RealUser", hello.get("mcName").asText());

                HttpReply logout = httpRequest(port, "POST", "/map/auth/logout", Map.of(
                        "Host", "knt5.com",
                        "Cookie", cookiePair,
                        "Origin", "https://knt5.com",
                        "Sec-Fetch-Site", "same-origin",
                        "X-Fugu-CSRF", "1"), new byte[0]);
                assertEquals(200, logout.status);
                WebSocketFrame.Message closed = ws.readMessage();
                assertTrue(closed.isClose());
                assertEquals(4401, closed.closeCode());
            }
        }
    }

    private static void assertSecurityHeaders(HttpReply reply) {
        assertNotNull(reply.header("content-security-policy"));
        assertTrue(reply.header("content-security-policy").contains("default-src 'self'"));
        assertEquals("nosniff", reply.header("x-content-type-options"));
        assertEquals("no-referrer", reply.header("referrer-policy"));
        assertEquals("DENY", reply.header("x-frame-options"));
    }

    private HttpReply httpRequest(String method, String target, Map<String, String> headers, byte[] body)
            throws IOException {
        return httpRequest(server.localPort(), method, target, headers, body);
    }

    private HttpReply httpRequest(int port, String method, String target, Map<String, String> headers, byte[] body)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(target).append(" HTTP/1.1\r\n");
        headers.forEach((k, v) -> sb.append(k).append(": ").append(v).append("\r\n"));
        if (body != null) {
            sb.append("Content-Length: ").append(body.length).append("\r\n");
        }
        sb.append("\r\n");
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
            s.setSoTimeout(3000);
            OutputStream out = s.getOutputStream();
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (body != null && body.length > 0) {
                out.write(body);
            }
            out.flush();
            return readHttpReply(s.getInputStream(), "HEAD".equals(method));
        }
    }

    private HttpReply rawHttp(String raw) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", server.localPort()), 3000);
            s.setSoTimeout(3000);
            OutputStream out = s.getOutputStream();
            out.write(raw.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            return readHttpReply(s.getInputStream(), false);
        }
    }

    private HttpReply upgradeAttempt(String cookie, String origin) throws IOException {
        return httpRequest("GET", "/map/ws", Map.of(
                "Host", "knt5.com",
                "Cookie", cookie,
                "Origin", origin,
                "Upgrade", "websocket",
                "Connection", "Upgrade",
                "Sec-WebSocket-Key", Base64.getEncoder().encodeToString(new byte[16]),
                "Sec-WebSocket-Version", "13"), null);
    }

    private WsClient connectWs(String cookie, String origin) throws IOException {
        return connectWs(server.localPort(), cookie, origin);
    }

    private WsClient connectWs(int port, String cookie, String origin) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", port), 3000);
        s.setSoTimeout(3000);
        String key = "dGhlIHNhbXBsZSBub25jZQ==";
        String req = "GET /map/ws HTTP/1.1\r\n"
                + "Host: knt5.com\r\n"
                + "Cookie: " + cookie + "\r\n"
                + "Origin: " + origin + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
        OutputStream out = s.getOutputStream();
        out.write(req.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        BufferedInputStream in = new BufferedInputStream(s.getInputStream());
        HttpReply reply = readHttpHeadersOnly(in);
        assertEquals(101, reply.status);
        assertEquals("Upgrade", reply.header("connection"));
        assertEquals("websocket", reply.header("upgrade"));
        assertEquals(WebSocketFrame.computeAcceptKey(key), reply.header("sec-websocket-accept"));
        return new WsClient(s, in, out);
    }

    private static HttpReply readHttpReply(InputStream rawIn, boolean head) throws IOException {
        BufferedInputStream in = new BufferedInputStream(rawIn);
        HttpReply reply = readHttpHeadersOnly(in);
        String cl = reply.header("content-length");
        byte[] body = new byte[0];
        if (!head && cl != null) {
            int len = Integer.parseInt(cl);
            body = in.readNBytes(len);
        }
        return new HttpReply(reply.status, reply.headers, body);
    }

    private static HttpReply readHttpHeadersOnly(BufferedInputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0;
        while (true) {
            int b = in.read();
            if (b < 0) {
                break;
            }
            buf.write(b);
            if (b == '\r') {
                state = (state == 0 || state == 2) ? state + 1 : 1;
            } else if (b == '\n') {
                if (state == 1) {
                    state = 2;
                } else if (state == 3) {
                    break;
                }
            } else {
                state = 0;
            }
        }
        String text = buf.toString(StandardCharsets.ISO_8859_1);
        String[] lines = text.split("\r\n");
        String[] statusParts = lines[0].split(" ", 3);
        int status = Integer.parseInt(statusParts[1]);
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isEmpty()) {
                continue;
            }
            int colon = lines[i].indexOf(':');
            headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                    lines[i].substring(colon + 1).trim());
        }
        return new HttpReply(status, headers, new byte[0]);
    }

    private static Map<String, String> parseCookies(String cookieHeader) {
        Map<String, String> out = new LinkedHashMap<>();
        if (cookieHeader == null || cookieHeader.isBlank()) {
            return out;
        }
        for (String part : cookieHeader.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) {
                out.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
            }
        }
        return out;
    }

    private record HttpReply(int status, Map<String, String> headers, byte[] body) {
        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    private static final class WsClient implements AutoCloseable {
        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;

        WsClient(Socket socket, InputStream in, OutputStream out) {
            this.socket = socket;
            this.in = in;
            this.out = out;
        }

        void sendText(String text) throws IOException {
            out.write(WebSocketFrame.encodeClientText(text));
            out.flush();
        }

        String readText() throws IOException {
            WebSocketFrame.Message msg = readMessage();
            assertTrue(msg.isText(), "Expected text frame, got opcode " + msg.opcode());
            return msg.text();
        }

        WebSocketFrame.Message readMessage() throws IOException {
            return WebSocketFrame.readMessage(in, false, WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES, null);
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
