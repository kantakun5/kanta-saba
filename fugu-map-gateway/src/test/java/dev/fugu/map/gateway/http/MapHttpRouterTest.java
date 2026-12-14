package dev.fugu.map.gateway.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import dev.fugu.map.gateway.auth.CsrfGuard;
import dev.fugu.map.gateway.auth.DiscordOAuthService;
import dev.fugu.map.gateway.auth.SessionCookieSigner;
import dev.fugu.map.gateway.auth.SessionStore;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import dev.fugu.map.gateway.proxy.ProxyResponse;
import dev.fugu.map.gateway.proxy.VanillaTextureArrayPacker;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MapHttpRouterTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ORIGIN = "https://knt5.com";
    private static final UUID USER_1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ALICE = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID BOB = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final UUID CAROL = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

    private final AtomicLong clockMs = new AtomicLong(1_000_000L);
    private final AtomicBoolean paperEstablished = new AtomicBoolean(true);
    private final Map<String, SessionStore.WebSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, Map<String, String>> rpcByMethod = new ConcurrentHashMap<>();
    private final AtomicReference<String> lastRpcMethod = new AtomicReference<>();
    private final AtomicReference<Map<String, String>> lastRpcFields = new AtomicReference<>(Map.of());
    private final AtomicReference<List<GatewayWorldState.AuthoritativeActor>> onlineActors =
            new AtomicReference<>(List.of());
    private final AtomicReference<List<GatewayWorldState.ChatHistoryEntry>> chatHistory =
            new AtomicReference<>(List.of());
    private final AtomicReference<String> catalogVersion = new AtomicReference<>("");
    private final AtomicReference<List<GatewayWorldState.EmojiMetaEntry>> catalogEntries =
            new AtomicReference<>(List.of());

    private WebSocketHub wsHub;
    private MapHttpRouter router;

    @BeforeEach
    void setUp() {
        sessions.clear();
        rpcByMethod.clear();
        paperEstablished.set(true);
        onlineActors.set(List.of());
        chatHistory.set(List.of());
        catalogVersion.set("");
        catalogEntries.set(List.of());
        lastRpcMethod.set(null);
        lastRpcFields.set(Map.of());

        long now = clockMs.get();
        sessions.put("sid-1", new SessionStore.WebSession(
                "sid-1", "d1", USER_1, "User1", "User1#0", now, now + 86_400_000L, now, false));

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
                return findValidSession(sessionId, verifiedAtMs);
            }

            @Override
            public boolean revokeSession(String sessionId) {
                return sessions.remove(sessionId) != null;
            }

            @Override
            public List<SessionStore.WebSession> findSessionsNeedingReverify(long nowMs, long intervalMs) {
                return List.of();
            }
        };

        WebSocketHub.WorldStateBackend worldStateBackend = new WebSocketHub.WorldStateBackend() {
            @Override
            public byte[] encodeProjectedFma2ForViewer(UUID viewer, String world, long nowMs) {
                return MapActorDeltaCodec.encode(new MapActorDeltaCodec.Frame(nowMs, 0L, List.of()));
            }

            @Override
            public boolean canViewerUsePov(UUID viewer, UUID target) {
                return false;
            }

            @Override
            public boolean canViewerSeeMotion(UUID viewer, UUID actor) {
                return false;
            }

            @Override
            public List<?> projectActorsForViewer(UUID viewer, long nowMs) {
                return List.of();
            }

            @Override
            public List<?> snapshotParties() {
                return List.of();
            }

            @Override
            public List<?> snapshotEvents() {
                return List.of();
            }

            @Override
            public List<GatewayWorldState.JukeboxEntry> projectJukeboxForViewer(UUID viewer) {
                return List.of();
            }

            @Override
            public Map<String, Long> snapshotChunkRevisions() {
                return Map.of();
            }

            @Override
            public List<GatewayWorldState.ChatHistoryEntry> snapshotChatHistory() {
                return chatHistory.get();
            }
        };

        WebSocketHub.PaperBackend paperBackend = new WebSocketHub.PaperBackend() {
            @Override
            public boolean isEstablished() {
                return paperEstablished.get();
            }

            @Override
            public DiscordOAuthService.MemberCheckResult verifyByDiscordId(String discordUserId) {
                return new DiscordOAuthService.MemberCheckResult(
                        paperEstablished.get(), false, "OFFLINE", null, null, null, "");
            }

            @Override
            public void notifyWebViewerJoin(UUID mcUuid, String mcName) {
            }

            @Override
            public void notifyWebViewerLeave(UUID mcUuid) {
            }

            @Override
            public void syncWebViewers(Map<UUID, String> viewers) {
            }
        };

        wsHub = new WebSocketHub(
                new WebSocketHub.Settings(3, 5, 12, 4, 300_000L, 86_400_000L, 604_800_000L),
                sessionBackend,
                worldStateBackend,
                (world, cx, cz, radius) -> List.of(),
                paperBackend,
                clockMs::get);

        MapHttpRouter.AuthBackend authBackend = new MapHttpRouter.AuthBackend() {
            @Override
            public DiscordOAuthService.LoginStartResult startLogin(String clientIp, long nowMs) {
                return new DiscordOAuthService.LoginStartResult(false, 403, "disabled", null, null);
            }

            @Override
            public DiscordOAuthService.AuthCallbackResult handleCallback(String code, String stateParam,
                    String stateCookie, String clientIp, long nowMs) {
                return new DiscordOAuthService.AuthCallbackResult(false, 403, "disabled", null, null, null);
            }

            @Override
            public DiscordOAuthService.AuthCallbackResult handleDevMockLogin(Map<String, String> headers,
                    String discordUserId, UUID mcUuid, String mcName, String discordName, long nowMs) {
                return new DiscordOAuthService.AuthCallbackResult(false, 403, "disabled", null, null, null);
            }

            @Override
            public Optional<SessionStore.WebSession> authenticateCookie(String cookieHeader, long nowMs) {
                if (cookieHeader == null || !cookieHeader.contains("sid-1")) {
                    return Optional.empty();
                }
                return sessionBackend.findValidSession("sid-1", nowMs);
            }

            @Override
            public String buildClearCookieHeader(boolean secure) {
                return SessionCookieSigner.COOKIE_NAME + "=; Max-Age=0; Path=/map";
            }

            @Override
            public boolean revokeSession(String sessionId) {
                return sessionBackend.revokeSession(sessionId);
            }
        };

        MapHttpRouter.CsrfBackend csrfBackend = (method, headers) ->
                new CsrfGuard.CheckResult("1".equals(headers.get("x-fugu-csrf")), "csrf");

        MapHttpRouter.StateBackend stateBackend = new MapHttpRouter.StateBackend() {
            @Override
            public boolean isPaperEstablished() {
                return paperEstablished.get();
            }

            @Override
            public List<?> projectActorsForViewer(UUID viewer, long nowMs) {
                return List.of();
            }

            @Override
            public List<?> snapshotParties() {
                return List.of();
            }

            @Override
            public List<?> snapshotEvents() {
                return List.of();
            }

            @Override
            public List<?> projectJukeboxForViewer(UUID viewer) {
                return List.of();
            }

            @Override
            public Map<String, Long> snapshotChunkRevisions() {
                return Map.of();
            }

            @Override
            public CompletableFuture<Map<String, String>> callRpc(String method, Map<String, String> fields) {
                lastRpcMethod.set(method);
                lastRpcFields.set(fields == null ? Map.of() : new LinkedHashMap<>(fields));
                Map<String, String> resp = rpcByMethod.get(method);
                return CompletableFuture.completedFuture(resp == null ? Map.of("ok", "true") : resp);
            }

            @Override
            public List<GatewayWorldState.ChatHistoryEntry> snapshotChatHistory() {
                return chatHistory.get();
            }

            @Override
            public List<GatewayWorldState.AuthoritativeActor> snapshotOnlineActors() {
                return onlineActors.get();
            }

            @Override
            public void setEmojiCatalog(String version, List<GatewayWorldState.EmojiMetaEntry> entries) {
                catalogVersion.set(version == null ? "" : version);
                catalogEntries.set(entries == null ? List.of() : List.copyOf(entries));
            }

            @Override
            public boolean setEmojiCatalogIfEmpty(String version,
                    List<GatewayWorldState.EmojiMetaEntry> entries) {
                if (!(catalogVersion.get().isEmpty() && catalogEntries.get().isEmpty())) {
                    return false;
                }
                catalogVersion.set(version == null ? "" : version);
                catalogEntries.set(entries == null ? List.of() : List.copyOf(entries));
                return true;
            }

            @Override
            public String emojiCatalogVersion() {
                return catalogVersion.get();
            }

            @Override
            public List<GatewayWorldState.EmojiMetaEntry> snapshotEmojiCatalog() {
                return catalogEntries.get();
            }
        };

        MapHttpRouter.ProxyBackend proxyBackend = new MapHttpRouter.ProxyBackend() {
            @Override
            public ProxyResponse fetchBlockTexture(String sha256, String token) {
                return ProxyResponse.ok("image/png", new byte[]{1}, "private, no-store", null);
            }

            @Override
            public ProxyResponse fetchSkin(UUID uuid) {
                return ProxyResponse.ok("image/png", new byte[]{1}, "private, no-store", null);
            }

            @Override
            public ProxyResponse fetchEmoji(String emojiId) {
                return ProxyResponse.ok("image/png", new byte[]{1}, "private, no-store", null);
            }

            @Override
            public ProxyResponse fetchJukebox(UUID viewer, String sessionId, String kind, String range) {
                return ProxyResponse.ok("application/octet-stream", new byte[]{1}, "private, no-store", null);
            }
        };

        VanillaTextureArrayPacker.PackedTextureArray packed = new VanillaTextureArrayPacker.PackedTextureArray(
                16, 1, new byte[]{1, 2, 3, 4}, Map.of(0, 0), "{\"tileSize\":16,\"layerCount\":1}", false);

        router = new MapHttpRouter(
                new MapHttpRouter.Settings(ORIGIN, "www.knt5.com", true, 300_000L, List.of()),
                new StaticAssetRegistry(path -> {
                    if ("assets/fonts.css".equals(path) || path.startsWith("assets/fonts/")) {
                        try (InputStream in = MapHttpRouterTest.class.getClassLoader()
                                .getResourceAsStream("web/" + path)) {
                            if (in != null) {
                                return in.readAllBytes();
                            }
                        } catch (IOException ignored) {
                            // Missing classpath asset resolves to 404 below.
                        }
                    }
                    return null;
                }),
                authBackend,
                csrfBackend,
                stateBackend,
                (world, cx, sy, cz) -> Optional.empty(),
                packed,
                proxyBackend,
                wsHub,
                clockMs::get);
    }

    @AfterEach
    void tearDown() {
        if (wsHub != null) {
            wsHub.close();
        }
    }

    private MapHttpRouter.RouteResult request(String method, String path, boolean auth, boolean csrf, String body) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("host", "knt5.com");
        if (auth) {
            headers.put("cookie", SessionCookieSigner.COOKIE_NAME + "=sid-1");
        }
        if (csrf) {
            headers.put("origin", ORIGIN);
            headers.put("sec-fetch-site", "same-origin");
            headers.put("x-fugu-csrf", "1");
        }
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        HttpRequest req = new HttpRequest(
                method, path, path, path, "", Map.of(), "HTTP/1.1", headers, bytes, "127.0.0.1");
        return router.route(req);
    }

    private JsonNode json(MapHttpRouter.RouteResult result) throws Exception {
        return MAPPER.readTree(result.response().body());
    }

    private static GatewayWorldState.AuthoritativeActor actor(UUID uuid, String name) {
        return new GatewayWorldState.AuthoritativeActor(
                uuid, name, "world", true, 0, 64, 0, 0f, 0f,
                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false);
    }

    @Test
    void getEmojisReturnsUsableForViewerBackfillsCatalogAndFailsClosed() throws Exception {
        Map<String, String> resp = new LinkedHashMap<>();
        resp.put("ok", "true");
        resp.put("version", "v9");
        resp.put("all.chunkCount", "1");
        resp.put("all.chunk.0", "111111111111111111:all_emoji:all_emoji:0");
        resp.put("usable.chunkCount", "1");
        resp.put("usable.chunk.0",
                "222222222222222222:usable_one:usable_one:0;333333333333333333:usable_two:usable_two:1");
        rpcByMethod.put("chat.emojis", resp);

        MapHttpRouter.RouteResult ok = request("GET", "/map/api/emojis", true, false, null);
        assertEquals(200, ok.response().status());
        JsonNode body = json(ok);
        assertTrue(body.get("ok").asBoolean());
        assertEquals("v9", body.get("version").asText());
        assertEquals(2, body.get("emojis").size());
        assertEquals("222222222222222222", body.get("emojis").get(0).get("id").asText());
        assertEquals("usable_one", body.get("emojis").get(0).get("name").asText());
        assertFalse(body.get("emojis").get(0).get("animated").asBoolean());
        assertTrue(body.get("emojis").get(1).get("animated").asBoolean());
        assertEquals("chat.emojis", lastRpcMethod.get());
        assertEquals(USER_1.toString(), lastRpcFields.get().get("viewerUuid"));
        assertEquals("v9", catalogVersion.get());
        assertEquals(1, catalogEntries.get().size());
        assertEquals("111111111111111111", catalogEntries.get().get(0).id());

        // IfEmpty backfill only: an already-synced catalog must not be rolled back by HTTP.
        catalogVersion.set("existing");
        catalogEntries.set(List.of(new GatewayWorldState.EmojiMetaEntry(
                "999999999999999999", "existing_ok", "existing_ok", false)));
        JsonNode again = json(request("GET", "/map/api/emojis", true, false, null));
        assertEquals(2, again.get("emojis").size());
        assertEquals("existing", catalogVersion.get());
        assertEquals("999999999999999999", catalogEntries.get().get(0).id());

        // Invalid all.* (declared chunk.1 missing) must not backfill; usable still returns.
        catalogVersion.set("");
        catalogEntries.set(List.of());
        Map<String, String> invalidAll = new LinkedHashMap<>(resp);
        invalidAll.put("version", "v10");
        invalidAll.put("all.chunkCount", "2");
        rpcByMethod.put("chat.emojis", invalidAll);
        JsonNode invalidAllBody = json(request("GET", "/map/api/emojis", true, false, null));
        assertEquals(2, invalidAllBody.get("emojis").size());
        assertEquals("", catalogVersion.get());
        assertTrue(catalogEntries.get().isEmpty());

        // Invalid usable.* (missing chunk) yields an empty picker list, while all.* still backfills.
        Map<String, String> invalidUsable = new LinkedHashMap<>(resp);
        invalidUsable.put("version", "v11");
        invalidUsable.put("usable.chunkCount", "2");
        rpcByMethod.put("chat.emojis", invalidUsable);
        JsonNode invalidUsableBody = json(request("GET", "/map/api/emojis", true, false, null));
        assertEquals(0, invalidUsableBody.get("emojis").size());
        assertEquals("v11", catalogVersion.get());
        assertEquals("111111111111111111", catalogEntries.get().get(0).id());

        // The exact /map/api/emojis ({id}) proxy route stays distinct (falls through to proxy stub).
        MapHttpRouter.RouteResult proxy = request("GET", "/map/api/emojis/123456789012345678", true, false, null);
        assertEquals(200, proxy.response().status());

        MapHttpRouter.RouteResult unauth = request("GET", "/map/api/emojis", false, false, null);
        assertEquals(401, unauth.response().status());

        paperEstablished.set(false);
        MapHttpRouter.RouteResult down = request("GET", "/map/api/emojis", true, false, null);
        assertEquals(200, down.response().status());
        JsonNode downBody = json(down);
        assertTrue(downBody.get("ok").asBoolean());
        assertEquals("", downBody.get("version").asText());
        assertEquals(0, downBody.get("emojis").size());
    }

    @Test
    void getWhisperTargetsMergesOnlineAndPaperViewersExcludingSelf() throws Exception {
        onlineActors.set(List.of(actor(ALICE, "Alice"), actor(BOB, "Bob"), actor(USER_1, "User1")));
        Map<String, String> viewers = new LinkedHashMap<>();
        viewers.put("ok", "true");
        viewers.put("count", "2");
        viewers.put("viewer.0.uuid", CAROL.toString());
        viewers.put("viewer.0.name", "Carol");
        viewers.put("viewer.1.uuid", BOB.toString());
        viewers.put("viewer.1.name", "Bob");
        rpcByMethod.put("web.viewers", viewers);

        MapHttpRouter.RouteResult result = request("GET", "/map/api/whisper/targets", true, false, null);
        assertEquals(200, result.response().status());
        JsonNode targets = json(result).get("targets");
        List<String> names = new ArrayList<>();
        for (JsonNode t : targets) {
            names.add(t.get("name").asText());
        }
        assertEquals(List.of("Alice", "Bob", "Carol"), names);
        assertTrue(targets.get(0).get("onlineMc").asBoolean());
        assertFalse(targets.get(0).get("viewingWeb").asBoolean());
        assertTrue(targets.get(1).get("onlineMc").asBoolean());
        assertTrue(targets.get(1).get("viewingWeb").asBoolean());
        assertFalse(targets.get(2).get("onlineMc").asBoolean());
        assertTrue(targets.get(2).get("viewingWeb").asBoolean());

        // RPC failure falls back to online actors only.
        rpcByMethod.put("web.viewers", Map.of("ok", "false", "error", "rpc_failed"));
        JsonNode fallback = json(request("GET", "/map/api/whisper/targets", true, false, null)).get("targets");
        assertEquals(2, fallback.size());
        assertEquals("Alice", fallback.get(0).get("name").asText());
        assertFalse(fallback.get(0).get("viewingWeb").asBoolean());

        assertEquals(401, request("GET", "/map/api/whisper/targets", false, false, null).response().status());
    }

    @Test
    void getWhisperTargetsCapsMergedListAt256() throws Exception {
        List<GatewayWorldState.AuthoritativeActor> many = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            many.add(actor(UUID.randomUUID(), String.format(Locale.ROOT, "Player%03d", i)));
        }
        onlineActors.set(many);
        rpcByMethod.put("web.viewers", Map.of("ok", "false", "error", "rpc_failed"));

        JsonNode targets = json(request("GET", "/map/api/whisper/targets", true, false, null)).get("targets");
        assertEquals(MapHttpRouter.MAX_WHISPER_TARGETS, targets.size());
        assertEquals("Player000", targets.get(0).get("name").asText());
        assertEquals("Player255", targets.get(MapHttpRouter.MAX_WHISPER_TARGETS - 1).get("name").asText());
    }

    @Test
    void postChatMapsRpcErrorsToHttpStatus() throws Exception {
        Object[][] cases = {
                {Map.of("ok", "true", "error", ""), 200},
                {Map.of("ok", "false", "error", "rate_limited"), 429},
                {Map.of("ok", "false", "error", "sender_muted"), 403},
                {Map.of("ok", "false", "error", "sender_banned"), 403},
                {Map.of("ok", "false", "error", "chat_unavailable"), 503},
                {Map.of("ok", "false", "error", "main_thread_unavailable"), 503},
                {Map.of("ok", "false", "error", "empty_message"), 400},
        };
        for (Object[] c : cases) {
            @SuppressWarnings("unchecked")
            Map<String, String> resp = (Map<String, String>) c[0];
            rpcByMethod.put("chat.fromWeb", resp);
            MapHttpRouter.RouteResult result =
                    request("POST", "/map/api/chat", true, true, "{\"message\":\"hi\"}");
            assertEquals(c[1], result.response().status(), "resp=" + resp);
            assertEquals("chat.fromWeb", lastRpcMethod.get());
            JsonNode body = json(result);
            assertEquals(((Integer) c[1]) == 200, body.get("ok").asBoolean());
            if (resp.containsKey("error")) {
                assertEquals(resp.get("error"), body.get("error").asText());
            }
        }
    }

    @Test
    void postWhisperNormalReplyAndStatusMapping() throws Exception {
        rpcByMethod.put("whisper.fromWeb", Map.of(
                "ok", "true", "status", "DELIVERED", "deliveredMc", "true",
                "deliveredWeb", "false", "webOnlyNotice", "true", "targetName", "Alice", "error", ""));
        MapHttpRouter.RouteResult normal = request("POST", "/map/api/whisper", true, true,
                "{\"targetName\":\"Alice\",\"message\":\"hi\"}");
        assertEquals(200, normal.response().status());
        assertEquals("whisper.fromWeb", lastRpcMethod.get());
        assertEquals("Alice", lastRpcFields.get().get("targetName"));
        assertEquals("true", json(normal).get("webOnlyNotice").asText());

        rpcByMethod.put("whisper.replyFromWeb", Map.of(
                "ok", "true", "status", "DELIVERED", "deliveredMc", "true", "error", ""));
        MapHttpRouter.RouteResult reply = request("POST", "/map/api/whisper", true, true,
                "{\"reply\":true,\"message\":\"back hi\"}");
        assertEquals(200, reply.response().status());
        assertEquals("whisper.replyFromWeb", lastRpcMethod.get());
        assertEquals("back hi", lastRpcFields.get().get("message"));
        assertNull(lastRpcFields.get().get("targetName"));

        Object[][] cases = {
                {"RATE_LIMITED", 429},
                {"SENDER_BANNED", 403},
                {"SENDER_MUTED", 403},
                {"TARGET_NOT_FOUND", 404},
                {"INVALID_TARGET", 400},
                {"SELECTOR_REJECTED", 400},
                {"EMPTY_MESSAGE", 400},
                {"NO_RECENT_CONVERSATION", 400},
                {"WHISPER_UNAVAILABLE", 503},
                {"MAIN_THREAD_UNAVAILABLE", 503},
        };
        for (Object[] c : cases) {
            rpcByMethod.put("whisper.fromWeb", Map.of(
                    "ok", "false", "status", (String) c[0], "error", ((String) c[0]).toLowerCase(Locale.ROOT)));
            MapHttpRouter.RouteResult result = request("POST", "/map/api/whisper", true, true,
                    "{\"targetName\":\"Alice\",\"message\":\"hi\"}");
            assertEquals(c[1], result.response().status(), "status=" + c[0]);
            assertEquals((String) c[0], json(result).get("status").asText());
        }

        // Error-only responses (no status field, as Paper's error() helper emits) map too.
        rpcByMethod.put("whisper.fromWeb", Map.of("ok", "false", "error", "whisper_unavailable"));
        assertEquals(503, request("POST", "/map/api/whisper", true, true,
                "{\"targetName\":\"Alice\",\"message\":\"hi\"}").response().status());
        rpcByMethod.put("whisper.replyFromWeb",
                Map.of("ok", "false", "error", "main_thread_unavailable"));
        assertEquals(503, request("POST", "/map/api/whisper", true, true,
                "{\"reply\":true,\"message\":\"hi\"}").response().status());
    }

    @Test
    void uiTextureUnauthenticatedReturnsPngWithSecurityHeaders() {
        for (String path : new String[] {
                "/map/assets/ui/stone-panel.png", "/map/assets/ui/spruce-header.png"}) {
            MapHttpRouter.RouteResult result = request("GET", path, false, false, null);
            assertEquals(200, result.response().status(), path);
            assertEquals("image/png", result.response().firstHeader("Content-Type"), path);
            assertEquals("private, max-age=3600", result.response().firstHeader("Cache-Control"), path);
            assertEquals(MapHttpRouter.CSP_VALUE,
                    result.response().firstHeader("Content-Security-Policy"), path);
            assertEquals("nosniff", result.response().firstHeader("X-Content-Type-Options"), path);
            byte[] body = result.response().body();
            assertTrue(body.length > 8, path);
            assertEquals((byte) 0x89, body[0], path);
            assertEquals((byte) 0x50, body[1], path);
            assertEquals((byte) 0x4E, body[2], path);
            assertEquals((byte) 0x47, body[3], path);
        }

        // HEAD is on the same unauthenticated allowlist: 200 image/png with the
        // same cache and security headers as GET (body omission happens on the wire).
        MapHttpRouter.RouteResult head = request("HEAD", "/map/assets/ui/stone-panel.png", false, false, null);
        assertEquals(200, head.response().status());
        assertEquals("image/png", head.response().firstHeader("Content-Type"));
        assertEquals("private, max-age=3600", head.response().firstHeader("Cache-Control"));
        assertEquals(MapHttpRouter.CSP_VALUE,
                head.response().firstHeader("Content-Security-Policy"));
        assertEquals("nosniff", head.response().firstHeader("X-Content-Type-Options"));
        assertEquals("no-referrer", head.response().firstHeader("Referrer-Policy"));
        assertEquals("DENY", head.response().firstHeader("X-Frame-Options"));
    }

    @Test
    void uiTextureUnknownAndTraversalReturn404Unauthenticated() {
        assertEquals(404, request("GET", "/map/assets/ui/nope.png", false, false, null)
                .response().status());
        assertEquals(404, request("GET", "/map/assets/ui/../login.html", false, false, null)
                .response().status());
        assertEquals(404, request("GET", "/map/assets/ui/%2e%2e%2flogin.html", false, false, null)
                .response().status());
        assertEquals(404, request("GET", "/map/assets/ui/..%5clogin.html", false, false, null)
                .response().status());
        // Only GET/HEAD are on the unauthenticated allowlist.
        assertEquals(401, request("POST", "/map/assets/ui/stone-panel.png", false, false, null)
                .response().status());
    }

    @Test
    void fontsCssUnauthenticatedReturnsCssWithSecurityHeaders() {
        MapHttpRouter.RouteResult result = request("GET", "/map/assets/fonts.css", false, false, null);
        assertEquals(200, result.response().status());
        assertEquals("text/css; charset=utf-8", result.response().firstHeader("Content-Type"));
        assertEquals("private, max-age=3600", result.response().firstHeader("Cache-Control"));
        assertEquals(MapHttpRouter.CSP_VALUE,
                result.response().firstHeader("Content-Security-Policy"));
        assertEquals("nosniff", result.response().firstHeader("X-Content-Type-Options"));
    }

    @Test
    void fontFilesUnauthenticatedReturnWoff2WithSecurityHeaders() {
        for (String path : new String[] {
                "/map/assets/fonts/ibm-plex-sans-jp-japanese-400-normal.woff2",
                "/map/assets/fonts/ibm-plex-mono-latin-400-normal.woff2"}) {
            MapHttpRouter.RouteResult result = request("GET", path, false, false, null);
            assertEquals(200, result.response().status(), path);
            assertEquals("font/woff2", result.response().firstHeader("Content-Type"), path);
            assertEquals("private, max-age=86400", result.response().firstHeader("Cache-Control"), path);
            assertEquals(MapHttpRouter.CSP_VALUE,
                    result.response().firstHeader("Content-Security-Policy"), path);
            assertEquals("nosniff", result.response().firstHeader("X-Content-Type-Options"), path);
            byte[] body = result.response().body();
            assertTrue(body.length > 4, path);
            assertEquals((byte) 0x77, body[0], path);
            assertEquals((byte) 0x4F, body[1], path);
            assertEquals((byte) 0x46, body[2], path);
            assertEquals((byte) 0x32, body[3], path);
        }

        // HEAD is on the same unauthenticated allowlist with the same headers as GET.
        MapHttpRouter.RouteResult head = request(
                "HEAD", "/map/assets/fonts/ibm-plex-sans-jp-japanese-400-normal.woff2", false, false, null);
        assertEquals(200, head.response().status());
        assertEquals("font/woff2", head.response().firstHeader("Content-Type"));
        assertEquals("private, max-age=86400", head.response().firstHeader("Cache-Control"));
        assertEquals(MapHttpRouter.CSP_VALUE,
                head.response().firstHeader("Content-Security-Policy"));
        assertEquals("nosniff", head.response().firstHeader("X-Content-Type-Options"));
    }

    @Test
    void fontUnknownAndTraversalReturn404NoStoreUnauthenticated() {
        for (String path : new String[] {
                "/map/assets/fonts/OFL-IBM-PLEX.txt",
                "/map/assets/fonts/unknown.woff2",
                "/map/assets/fonts/../login.css",
                "/map/assets/fonts/%2e%2e/login.css"}) {
            MapHttpRouter.RouteResult result = request("GET", path, false, false, null);
            assertEquals(404, result.response().status(), path);
            assertEquals("no-store", result.response().firstHeader("Cache-Control"), path);
        }
    }

    @Test
    void fontPostUnauthenticatedReturns401() {
        assertEquals(401, request(
                "POST", "/map/assets/fonts/ibm-plex-sans-jp-latin-400-normal.woff2", false, false, null)
                .response().status());
    }
}
